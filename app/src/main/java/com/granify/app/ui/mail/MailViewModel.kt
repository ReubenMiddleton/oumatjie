package com.granify.app.ui.mail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.granify.app.ai.AiProvider
import com.granify.app.ai.ScamAssessment
import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAttachment
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.data.MailSummary
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.data.categories.CategoryAssigner
import com.granify.app.data.categories.MailCategory
import com.granify.app.data.isOpenablePdf
import com.granify.app.data.senders.KnownSendersRepository
import com.granify.app.session.MailSessionTicket
import com.granify.app.sharing.NoRecorder
import com.granify.app.sharing.Outcome
import com.granify.app.sharing.Recorder
import com.granify.app.sharing.TaskCode
import com.granify.app.util.logSwallowedClassified
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

sealed interface ScamCheckUiState {
    data object Idle : ScamCheckUiState
    data object Checking : ScamCheckUiState
    data class Result(val assessment: ScamAssessment) : ScamCheckUiState
}

sealed interface SummaryUiState {
    data object Idle : SummaryUiState
    data object Summarizing : SummaryUiState
    data class Result(val text: String, val isDemo: Boolean) : SummaryUiState
}

data class MailUiState(
    val isLoading: Boolean = false,
    /** True only while a manual inbox refresh is in flight. Unlike [isLoading], this keeps the inbox on screen. */
    val isRefreshing: Boolean = false,
    val inbox: List<MailSummary> = emptyList(),
    /** False until an inbox has really been loaded, so an unloaded one is never called empty. */
    val hasLoadedInbox: Boolean = false,
    /** True only when [inbox] is everything there is; otherwise an empty list proves nothing. */
    val isWholeInbox: Boolean = false,
    val selectedMessage: MailMessage? = null,
    val errorMessage: String? = null,
    /** Shown on the inbox when a refresh fails. Distinct from [errorMessage], which replaces the inbox. */
    val refreshErrorMessage: String? = null,
    val downloadingAttachmentId: String? = null,
    /** Message ids from senders whose mail has never been opened — see
     * docs/AI_ASSISTANT.md, "First-contact sender flagging". */
    val firstContactMessageIds: Set<String> = emptySet(),
    /** Tier 1 (no AI) category, by message id, for messages a local rule confidently matched —
     * see docs/AI_ASSISTANT.md, "Categorization design" and `data/categories/CategoryAssigner`.
     * A message with no entry here is simply uncategorized, not an error. */
    val categoryByMessageId: Map<String, MailCategory> = emptyMap(),
    val scamCheck: ScamCheckUiState = ScamCheckUiState.Idle,
    val summary: SummaryUiState = SummaryUiState.Idle,
) {
    /** True when nothing has been loaded, is loading or has failed: the screen's very first load. */
    val needsFirstLoad: Boolean get() = !hasLoadedInbox && !isLoading && errorMessage == null
}

/**
 * A downloaded document that is ready to open. Carries the original session ticket, or null for
 * demo mail.
 */
data class OpenDocumentEvent(val uriString: String, val messageId: String, val session: MailSessionTicket?) {
    /**
     * Whether it should still open: its session is current and the reader is still on the message
     * it came from. Asked when the event is consumed, because it may have waited in the queue.
     */
    fun isStillWanted(state: MailUiState): Boolean = session.isLive() && state.selectedMessage?.summary?.id == messageId
}

internal data class LoadedInbox(
    val messages: List<MailSummary>,
    val isWholeInbox: Boolean,
    val firstContactMessageIds: Set<String>,
    val categoryByMessageId: Map<String, MailCategory>,
)

/** Inbox fields shared by the initial load and a refresh. Does not touch navigation state. */
internal fun MailUiState.withLoadedInbox(loaded: LoadedInbox): MailUiState = copy(
    inbox = loaded.messages,
    hasLoadedInbox = true,
    isWholeInbox = loaded.isWholeInbox,
    firstContactMessageIds = loaded.firstContactMessageIds,
    categoryByMessageId = loaded.categoryByMessageId,
)

/** Back to the inbox. The open message has been read now, so its sender is no longer new. */
private fun MailUiState.withoutOpenMessage(): MailUiState {
    val sender = selectedMessage?.summary?.senderAddress
    val fromSender = inbox.filter { it.senderAddress.equals(sender, ignoreCase = true) }.map { it.id }
    return copy(
        selectedMessage = null,
        firstContactMessageIds = firstContactMessageIds - fromSender.toSet(),
        scamCheck = ScamCheckUiState.Idle,
        summary = SummaryUiState.Idle,
    )
}

/** Demo mail has no ticket and is always live. */
private fun MailSessionTicket?.isLive(): Boolean = this?.isCurrent() ?: true

/**
 * Like [Result.onFailure], but re-throws [CancellationException]. Without this, work cancelled
 * after the reader moved on would still write its error onto whatever screen they are on now.
 */
private inline fun <T> Result<T>.onFailureIgnoringCancellation(action: (Throwable) -> Unit) {
    val failure = exceptionOrNull() ?: return
    if (failure is CancellationException) throw failure
    action(failure)
}

private fun errorMessageFor(failure: Throwable, fallback: String): String {
    val safeToShow = (failure as? MailAuthException)?.message
    return safeToShow ?: fallback
}

/**
 * True when this failure means Google requires the user's own confirmation before access can
 * continue — the case that surfaces the in-place "Connect again" card rather than an error
 * message. Everything else (network trouble, Play services unavailable, revoked access, a
 * broken attachment) keeps its existing calm error copy and ordinary retry, so a temporary
 * failure never shows a reconnect prompt.
 */
internal fun Throwable.requestsReconnect(): Boolean = this is MailAuthException &&
    authReason == MailAuthReason.RESOLUTION_REQUIRED

private suspend fun KnownSendersRepository.loadedInbox(load: InboxLoad, shown: List<MailSummary>): LoadedInbox {
    val messages = load.messagesKeeping(shown)
    val firstContactMessageIds = messages
        .filter { isFirstContact(it.senderAddress) }
        .map { it.id }
        .toSet()
    return LoadedInbox(
        messages = messages,
        isWholeInbox = load.isComplete && !load.hasMore,
        firstContactMessageIds = firstContactMessageIds,
        categoryByMessageId = CategoryAssigner.assignAll(messages),
    )
}

class MailViewModel(
    private val repository: MailRepository,
    private val attachmentDownloader: AttachmentDownloader,
    private val knownSendersRepository: KnownSendersRepository,
    /**
     * The ticket of the Gmail session this ViewModel belongs to, issued once by
     * SessionViewModel and passed end to end as the original object — never
     * reconstructed. Null for demo mail, which never touches Google.
     */
    private val session: MailSessionTicket? = null,
    private val recorder: Recorder = NoRecorder,
) : ViewModel() {
    private val _state = MutableStateFlow(MailUiState())
    val state: StateFlow<MailUiState> = _state.asStateFlow()

    /** Emitted when an attachment was downloaded. Check [OpenDocumentEvent.isStillWanted] before opening it. */
    private val _openDocumentEvents = Channel<OpenDocumentEvent>(Channel.BUFFERED)
    val openDocumentEvents: Flow<OpenDocumentEvent> = _openDocumentEvents.receiveAsFlow()

    private val _snackbarMessages = Channel<String>(Channel.BUFFERED)
    val snackbarMessages: Flow<String> = _snackbarMessages.receiveAsFlow()

    /**
     * Emits when a Gmail call found that Google requires the user's own confirmation before
     * access can continue ([MailAuthReason.RESOLUTION_REQUIRED]). Collected by the mail screen
     * and handed to `SessionViewModel.onReauthNeeded`, which owns what happens next — this
     * ViewModel only reports, it never drives reconnection itself.
     */
    private val _reconnectEvents = Channel<Unit>(Channel.BUFFERED)
    val reconnectEvents: Flow<Unit> = _reconnectEvents.receiveAsFlow()

    // Tracked so leaving the message screen (back, Done reading, Move to Trash) cancels an
    // in-flight download rather than letting the PDF viewer pop open after the user has
    // already navigated away — and so a session invalidation can cancel every in-flight
    // Gmail operation (see onSessionInvalidated below).
    private var attachmentDownloadJob: Job? = null
    private var inboxJob: Job? = null
    private var refreshJob: Job? = null
    private var messageJob: Job? = null
    private var finishMessageJob: Job? = null
    private var trashJob: Job? = null
    private var scamCheckJob: Job? = null
    private var summarizeJob: Job? = null

    init {
        // Runs when this screen's session is gone for good.
        addCloseable { recorder.mailOpen(false) }
    }

    /**
     * Called by the navigation layer the moment the mail session's identity changes (the
     * authoritative snapshot's ticket is no longer this ViewModel's ticket): stop every
     * in-flight Gmail operation at its next suspension point. Publication is separately
     * gated by [isLive], so nothing stale reaches the UI either way.
     */
    fun onSessionInvalidated() {
        inboxJob?.cancel()
        refreshJob?.cancel()
        messageJob?.cancel()
        finishMessageJob?.cancel()
        trashJob?.cancel()
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        // The ended session's mail must not outlive it, even in memory.
        _state.value = MailUiState()
        recorder.mailOpen(false)
    }

    fun loadInbox() {
        inboxJob = viewModelScope.launch {
            if (!session.isLive()) return@launch
            recorder.began(TaskCode.LOAD_INBOX)
            _state.update { it.copy(isLoading = true, isWholeInbox = false, errorMessage = null) }
            runCatching { repository.loadInbox(session) }
                .onSuccess { load ->
                    if (!session.isLive()) return@onSuccess
                    recorder.inboxLoaded(load)
                    if (load.isUnreadable) {
                        // Gmail listed messages but none could be read: a failure, not an empty inbox.
                        _state.update { it.copy(isLoading = false, errorMessage = LOAD_FAILED_MESSAGE) }
                        return@onSuccess
                    }
                    // Initial load still shows whatever was mapped, including a partial page.
                    // Closing an open message stays on this path only.
                    val loaded = knownSendersRepository.loadedInbox(load, _state.value.inbox)
                    if (!session.isLive()) return@onSuccess
                    _state.update {
                        it.withLoadedInbox(loaded).copy(
                            isLoading = false,
                            selectedMessage = null,
                            refreshErrorMessage = if (load.isComplete) null else PARTLY_LOADED_MESSAGE,
                        )
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    recorder.failed(TaskCode.LOAD_INBOX, failure)
                    if (failure.requestsReconnect()) {
                        // Google needs the reader, not a retry: no error replaces the screen,
                        // and the reconnect card explains what to do.
                        _state.update { it.copy(isLoading = false) }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { state ->
                            state.copy(isLoading = false, errorMessage = errorMessageFor(failure, LOAD_FAILED_MESSAGE))
                        }
                    }
                }
        }
    }

    fun refreshInbox() {
        val current = _state.value
        val isBusy = current.isRefreshing || current.isLoading || current.selectedMessage != null
        if (isBusy || !session.isLive()) return
        if (!current.hasLoadedInbox) return loadInbox()
        _state.update { it.copy(isRefreshing = true, refreshErrorMessage = null) }
        refreshJob = viewModelScope.launch {
            recorder.began(TaskCode.LOAD_INBOX)
            runCatching { repository.loadInbox(session) }
                .onSuccess { load ->
                    if (!session.isLive()) return@onSuccess
                    recorder.inboxLoaded(load)
                    if (load.isUnreadable) {
                        _state.update {
                            it.copy(
                                isRefreshing = false,
                                isWholeInbox = false,
                                refreshErrorMessage = CHECK_FAILED_MESSAGE,
                            )
                        }
                    } else {
                        val loaded = knownSendersRepository.loadedInbox(load, _state.value.inbox)
                        if (!session.isLive()) return@onSuccess
                        _state.update {
                            it.withLoadedInbox(loaded).copy(
                                isRefreshing = false,
                                refreshErrorMessage = if (load.isComplete) null else PARTLY_LOADED_MESSAGE,
                            )
                        }
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    recorder.failed(TaskCode.LOAD_INBOX, failure)
                    if (failure.requestsReconnect()) {
                        _state.update {
                            it.copy(isRefreshing = false, isWholeInbox = false, refreshErrorMessage = null)
                        }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update {
                            it.copy(
                                isRefreshing = false,
                                isWholeInbox = false,
                                refreshErrorMessage = errorMessageFor(failure, CHECK_FAILED_MESSAGE),
                            )
                        }
                    }
                }
        }
    }

    fun openMessage(id: String) {
        // A refresh keeps the inbox on screen. Opening here would set isLoading and hide it,
        // and would let Done reading or Trash rewrite the list under the in-flight result.
        if (_state.value.isRefreshing) return
        if (!session.isLive()) return
        messageJob?.cancel()
        recorder.mailOpen(true)
        recorder.began(TaskCode.OPEN_MESSAGE)
        messageJob = viewModelScope.launch {
            // Loading state only, not the full-screen errorMessage: a failure here should
            // leave the user on the inbox they already have, not blow it away (that field
            // is reserved for "there is nothing else to show").
            _state.update { it.copy(isLoading = true) }
            runCatching { repository.loadMessage(id, session) }
                .onSuccess { message ->
                    if (!session.isLive()) return@onSuccess
                    recorder.ended(TaskCode.OPEN_MESSAGE, Outcome.OK)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            selectedMessage = message,
                            scamCheck = ScamCheckUiState.Idle,
                            summary = SummaryUiState.Idle,
                        )
                    }
                    // No longer new from here on, which does not mean trusted. The note stays while this is open.
                    knownSendersRepository.recordSeen(listOf(message.summary.senderAddress))
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    recorder.failed(TaskCode.OPEN_MESSAGE, failure)
                    recorder.mailOpen(false)
                    if (failure.requestsReconnect()) {
                        _state.update { it.copy(isLoading = false) }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { it.copy(isLoading = false) }
                        _snackbarMessages.send(errorMessageFor(failure, "We could not open this message. Please try again."))
                    }
                }
        }
    }

    fun finishMessage() {
        val message = _state.value.selectedMessage ?: return
        if (!session.isLive()) return
        recorder.downloadLeft(_state.value)
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        finishMessageJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null, downloadingAttachmentId = null) }
            runCatching { repository.markDone(message.summary.id, session) }
                .onSuccess {
                    if (!session.isLive()) return@onSuccess
                    _state.update { state ->
                        state.copy(
                            isLoading = false,
                            inbox = state.inbox.map { summary ->
                                if (summary.id == message.summary.id) summary.copy(isUnread = false) else summary
                            },
                        ).withoutOpenMessage()
                    }
                    recorder.mailOpen(false)
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    if (failure.requestsReconnect()) {
                        // The message stays open and unread — the interrupted action is never
                        // replayed, so "Done reading" happens again only on a new tap.
                        _state.update { state ->
                            state.copy(isLoading = false, errorMessage = null)
                        }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { state ->
                            state.copy(
                                isLoading = false,
                                errorMessage = errorMessageFor(failure, "We could not finish this message. Please try again."),
                            )
                        }
                    }
                }
        }
    }

    fun moveSelectedMessageToTrash() {
        val message = _state.value.selectedMessage ?: return
        if (!session.isLive()) return
        recorder.downloadLeft(_state.value)
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        trashJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null, downloadingAttachmentId = null) }
            runCatching { repository.moveToTrash(message.summary.id, session) }
                .onSuccess {
                    if (!session.isLive()) return@onSuccess
                    _state.update { state ->
                        state.copy(
                            isLoading = false,
                            inbox = state.inbox.filterNot { it.id == message.summary.id },
                        ).withoutOpenMessage()
                    }
                    recorder.mailOpen(false)
                    _snackbarMessages.send("Moved to Trash. You can get it back from Trash for 30 days.")
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    if (failure.requestsReconnect()) {
                        // Nothing was moved to Trash (Gmail did not accept the call) and the
                        // move is never replayed — it happens again only on a new tap.
                        _state.update { state ->
                            state.copy(isLoading = false, errorMessage = null)
                        }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { state ->
                            state.copy(
                                isLoading = false,
                                errorMessage = errorMessageFor(failure, "We could not move this message to Trash. Please try again."),
                            )
                        }
                    }
                }
        }
    }

    fun openAttachment(attachment: MailAttachment) {
        val messageId = _state.value.selectedMessage?.summary?.id ?: return
        if (!isOpenablePdf(attachment.mimeType)) {
            _state.update { it.copy(errorMessage = "Oumatjie can only open PDF documents.") }
            return
        }
        // One document at a time: a second tap replaces the first download, so leaving the
        // message always cancels the only one there is.
        recorder.downloadLeft(_state.value)
        attachmentDownloadJob?.cancel()
        attachmentDownloadJob = viewModelScope.launch {
            if (!session.isLive()) return@launch
            recorder.began(TaskCode.OPEN_DOCUMENT)
            _state.update { it.copy(downloadingAttachmentId = attachment.id, errorMessage = null) }
            runCatching { attachmentDownloader.download(messageId, attachment, session) }
                .onSuccess { uriString ->
                    if (!session.isLive()) return@onSuccess
                    _state.update { it.copy(downloadingAttachmentId = null) }
                    _openDocumentEvents.send(OpenDocumentEvent(uriString, messageId, session))
                }
                .onFailureIgnoringCancellation { failure ->
                    // Logged as a classification only, never the raw Throwable: an
                    // exception's own text can carry Gmail request URLs, local paths,
                    // response excerpts or attachment file names (see DebugLog). And logged
                    // only while this coroutine is still active — once closeMessage
                    // cancels an in-flight download, any late failure is the cancellation
                    // surfacing, not a real attachment failure.
                    logSwallowedClassified(
                        LOG_TAG,
                        "could not open an attachment",
                        failure,
                        coroutineContext.isActive,
                    )
                    if (!session.isLive()) return@onFailureIgnoringCancellation
                    recorder.failed(TaskCode.OPEN_DOCUMENT, failure)
                    if (failure.requestsReconnect()) {
                        _state.update { state ->
                            state.copy(downloadingAttachmentId = null, errorMessage = null)
                        }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { state ->
                            state.copy(
                                downloadingAttachmentId = null,
                                errorMessage = errorMessageFor(failure, "We could not open this document. Please try again."),
                            )
                        }
                    }
                }
        }
    }

    /**
     * Checks the currently open message for scam/phishing signals (docs/AI_ASSISTANT.md,
     * feature 2). [provider] is passed in by the caller rather than stored, since it depends
     * on Settings state (whether AI features are on, and which key) that can change while the
     * app is running — see ui/mail/MailScreens.kt for how it's chosen. Never called with a
     * [com.granify.app.ai.DemoAiProvider] in production code — see that class for why.
     */
    fun checkForScamSignals(provider: AiProvider) {
        val message = _state.value.selectedMessage ?: return
        if (_state.value.scamCheck !is ScamCheckUiState.Idle) return
        scamCheckJob = viewModelScope.launch {
            _state.update { it.copy(scamCheck = ScamCheckUiState.Checking) }
            val assessment = provider.checkForScamSignals(
                subject = message.summary.subject,
                senderAddress = message.summary.senderAddress,
                bodyText = message.bodyParagraphs.joinToString("\n\n"),
            )
            _state.update { it.copy(scamCheck = ScamCheckUiState.Result(assessment)) }
        }
    }

    /** Summarizes the currently open message on an explicit tap (docs/AI_ASSISTANT.md,
     * feature 4 — "e.g. a 'Summarize this' button", unlike the scam check above which fires
     * automatically on open). [isDemo] only affects how the result is labelled in the UI. */
    fun summarizeSelectedMessage(provider: AiProvider, isDemo: Boolean) {
        val message = _state.value.selectedMessage ?: return
        summarizeJob?.cancel()
        summarizeJob = viewModelScope.launch {
            _state.update { it.copy(summary = SummaryUiState.Summarizing) }
            val text = provider.summarize(
                subject = message.summary.subject,
                bodyText = message.bodyParagraphs.joinToString("\n\n"),
            )
            _state.update { it.copy(summary = SummaryUiState.Result(text, isDemo)) }
        }
    }

    fun closeMessage() {
        recorder.downloadLeft(_state.value)
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        _state.update {
            it.copy(
                errorMessage = null,
                downloadingAttachmentId = null,
            ).withoutOpenMessage()
        }
        recorder.mailOpen(false)
    }

    companion object {
        private const val LOG_TAG = "MailViewModel"
        private const val LOAD_FAILED_MESSAGE = "We could not load your mail."
        private const val PARTLY_LOADED_MESSAGE =
            "Some of your mail could not be loaded. The rest is below."
        private const val CHECK_FAILED_MESSAGE = "We could not check for new mail. Please try again."

        fun factory(
            repository: MailRepository,
            attachmentDownloader: AttachmentDownloader,
            knownSendersRepository: KnownSendersRepository,
            session: MailSessionTicket?,
            recorder: Recorder,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MailViewModel(repository, attachmentDownloader, knownSendersRepository, session, recorder) as T
        }
    }
}
