package com.granify.app.ui.mail

import com.granify.app.ai.AiProvider
import com.granify.app.ai.ScamAssessment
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
import com.granify.app.util.logSwallowedClassified
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
    val selectedMessage: MailMessage? = null,
    val errorMessage: String? = null,
    /** Shown on the inbox when a refresh fails. Distinct from [errorMessage], which replaces the inbox. */
    val refreshErrorMessage: String? = null,
    val downloadingAttachmentId: String? = null,
    /** Message ids whose sender had never been seen before this inbox load — see
     * docs/AI_ASSISTANT.md, "First-contact sender flagging". */
    val firstContactMessageIds: Set<String> = emptySet(),
    /** Tier 1 (no AI) category, by message id, for messages a local rule confidently matched —
     * see docs/AI_ASSISTANT.md, "Categorization design" and `data/categories/CategoryAssigner`.
     * A message with no entry here is simply uncategorized, not an error. */
    val categoryByMessageId: Map<String, MailCategory> = emptyMap(),
    val scamCheck: ScamCheckUiState = ScamCheckUiState.Idle,
    val summary: SummaryUiState = SummaryUiState.Idle,
)

internal data class LoadedInbox(
    val messages: List<MailSummary>,
    val firstContactMessageIds: Set<String>,
    val categoryByMessageId: Map<String, MailCategory>,
)

/** Inbox fields shared by the initial load and a complete refresh. Does not touch navigation state. */
internal fun MailUiState.withLoadedInbox(loaded: LoadedInbox): MailUiState = copy(
    inbox = loaded.messages,
    firstContactMessageIds = loaded.firstContactMessageIds,
    categoryByMessageId = loaded.categoryByMessageId,
)

private fun errorMessageFor(failure: Throwable, fallback: String): String =
    (failure as? MailAuthException)?.message ?: fallback

/**
 * True when this failure means Google requires the user's own confirmation before access can
 * continue — the case that surfaces the in-place "Connect again" card rather than an error
 * message. Everything else (network trouble, Play services unavailable, revoked access, a
 * broken attachment) keeps its existing calm error copy and ordinary retry, so a temporary
 * failure never shows a reconnect prompt.
 */
private fun Throwable.requestsReconnect(): Boolean = this is MailAuthException &&
    authReason == MailAuthReason.RESOLUTION_REQUIRED

private suspend fun deriveLoadedInbox(messages: List<MailSummary>, senders: KnownSendersRepository): LoadedInbox {
    val firstContactMessageIds = messages
        .filter { senders.isFirstContact(it.senderAddress) }
        .map { it.id }
        .toSet()
    senders.recordSeen(messages.map { it.senderAddress })
    return LoadedInbox(
        messages = messages,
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
     * SessionViewModel and passed end to end as the original object (Codex HIGH 3) — never
     * reconstructed. Null for demo mail, which never touches Google.
     */
    private val session: MailSessionTicket? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(MailUiState())
    val state: StateFlow<MailUiState> = _state.asStateFlow()

    /**
     * Emitted when an attachment download succeeded and the PDF viewer should open. Carries
     * the ORIGINAL session ticket: the consumer re-checks its exact ownership when the event
     * is consumed, so an event queued before a session invalidation cannot open a viewer
     * afterwards — including under a replacement session for the same account (Codex
     * HIGH 3). Null for demo mail, which always opens.
     */
    data class OpenDocumentEvent(val uriString: String, val session: MailSessionTicket?)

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

    /**
     * Exact current ownership: the ticket's own liveness check reads the authoritative
     * session epoch, so this is true only while the session that issued the ticket is still
     * the current one — not signed out, not ended by an identity failure, not replaced (even
     * by a same-account replacement session). Demo mail passes null and is always current.
     */
    private fun mailSessionIsCurrent(): Boolean = session?.isCurrent() ?: true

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

    /**
     * Called by the navigation layer the moment the mail session's identity changes (the
     * authoritative snapshot's ticket is no longer this ViewModel's ticket): stop every
     * in-flight Gmail operation at its next suspension point. Publication is separately
     * gated by [mailSessionIsCurrent], so nothing stale reaches the UI either way.
     */
    fun onSessionInvalidated() {
        inboxJob?.cancel()
        refreshJob?.cancel()
        messageJob?.cancel()
        finishMessageJob?.cancel()
        trashJob?.cancel()
        attachmentDownloadJob?.cancel()
    }

    fun loadInbox() {
        inboxJob = viewModelScope.launch {
            if (!mailSessionIsCurrent()) return@launch
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.loadInbox(session) }
                .onSuccess { load ->
                    if (!mailSessionIsCurrent()) return@onSuccess
                    // Initial load still shows whatever was mapped, including a partial page.
                    // Closing an open message stays on this path only.
                    val loaded = deriveLoadedInbox(load.messages, knownSendersRepository)
                    if (!mailSessionIsCurrent()) return@onSuccess
                    _state.update {
                        it.withLoadedInbox(loaded).copy(
                            isLoading = false,
                            selectedMessage = null,
                        )
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
                    if (failure.requestsReconnect()) {
                        // Google needs the reader, not a retry: no error replaces the screen,
                        // and the reconnect card explains what to do.
                        _state.update { it.copy(isLoading = false) }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update { state ->
                            state.copy(isLoading = false, errorMessage = errorMessageFor(failure, "We could not load your mail."))
                        }
                    }
                }
        }
    }

    fun refreshInbox() {
        val current = _state.value
        if (current.isRefreshing || current.isLoading || current.selectedMessage != null) return
        if (!mailSessionIsCurrent()) return
        _state.update { it.copy(isRefreshing = true, refreshErrorMessage = null) }
        refreshJob = viewModelScope.launch {
            runCatching { repository.loadInbox(session) }
                .onSuccess { load ->
                    if (!mailSessionIsCurrent()) return@onSuccess
                    if (!load.isComplete) {
                        _state.update {
                            it.copy(
                                isRefreshing = false,
                                refreshErrorMessage = CHECK_FAILED_MESSAGE,
                            )
                        }
                    } else {
                        val loaded = deriveLoadedInbox(load.messages, knownSendersRepository)
                        if (!mailSessionIsCurrent()) return@onSuccess
                        _state.update {
                            it.withLoadedInbox(loaded).copy(
                                isRefreshing = false,
                                refreshErrorMessage = null,
                            )
                        }
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
                    if (failure.requestsReconnect()) {
                        _state.update { it.copy(isRefreshing = false, refreshErrorMessage = null) }
                        _reconnectEvents.send(Unit)
                    } else {
                        _state.update {
                            it.copy(
                                isRefreshing = false,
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
        if (!mailSessionIsCurrent()) return
        messageJob = viewModelScope.launch {
            // Loading state only, not the full-screen errorMessage: a failure here should
            // leave the user on the inbox they already have, not blow it away (that field
            // is reserved for "there is nothing else to show").
            _state.update { it.copy(isLoading = true) }
            runCatching { repository.loadMessage(id, session) }
                .onSuccess { message ->
                    if (!mailSessionIsCurrent()) return@onSuccess
                    _state.update {
                        it.copy(
                            isLoading = false,
                            selectedMessage = message,
                            scamCheck = ScamCheckUiState.Idle,
                            summary = SummaryUiState.Idle,
                        )
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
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
        if (!mailSessionIsCurrent()) return
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        finishMessageJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.markDone(message.summary.id, session) }
                .onSuccess {
                    if (!mailSessionIsCurrent()) return@onSuccess
                    _state.update { state ->
                        state.copy(
                            isLoading = false,
                            inbox = state.inbox.map { summary ->
                                if (summary.id == message.summary.id) summary.copy(isUnread = false) else summary
                            },
                            selectedMessage = null,
                            scamCheck = ScamCheckUiState.Idle,
                            summary = SummaryUiState.Idle,
                        )
                    }
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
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
        if (!mailSessionIsCurrent()) return
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        trashJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.moveToTrash(message.summary.id, session) }
                .onSuccess {
                    if (!mailSessionIsCurrent()) return@onSuccess
                    _state.update { state ->
                        state.copy(
                            isLoading = false,
                            inbox = state.inbox.filterNot { it.id == message.summary.id },
                            selectedMessage = null,
                            scamCheck = ScamCheckUiState.Idle,
                            summary = SummaryUiState.Idle,
                        )
                    }
                    _snackbarMessages.send("Moved to Trash. You can get it back from Trash for 30 days.")
                }
                .onFailureIgnoringCancellation { failure ->
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
                    if (failure.requestsReconnect()) {
                        // Nothing was moved to Trash (the call never reached Gmail) and the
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
        if (!mailSessionIsCurrent()) return
        attachmentDownloadJob = viewModelScope.launch {
            if (!mailSessionIsCurrent()) return@launch
            _state.update { it.copy(downloadingAttachmentId = attachment.id, errorMessage = null) }
            runCatching { attachmentDownloader.download(messageId, attachment, session) }
                .onSuccess { uriString ->
                    if (!mailSessionIsCurrent()) return@onSuccess
                    _state.update { it.copy(downloadingAttachmentId = null) }
                    _openDocumentEvents.send(OpenDocumentEvent(uriString, session))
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
                    if (!mailSessionIsCurrent()) return@onFailureIgnoringCancellation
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
        attachmentDownloadJob?.cancel()
        scamCheckJob?.cancel()
        summarizeJob?.cancel()
        _state.update {
            it.copy(
                selectedMessage = null,
                errorMessage = null,
                downloadingAttachmentId = null,
                scamCheck = ScamCheckUiState.Idle,
                summary = SummaryUiState.Idle,
            )
        }
    }

    /**
     * Like [Result.onFailure], but re-throws [CancellationException] instead of treating it as
     * a reportable error. Without this, cancelling [attachmentDownloadJob] (or any other
     * in-flight call) after the user has already navigated away would still run the failure
     * branch and could write a stale error message onto whatever screen they're on now.
     */
    private inline fun <T> Result<T>.onFailureIgnoringCancellation(action: (Throwable) -> Unit): Result<T> =
        onFailure { failure ->
            if (failure is CancellationException) throw failure
            action(failure)
        }

    companion object {
        private const val LOG_TAG = "MailViewModel"
        private const val CHECK_FAILED_MESSAGE = "We could not check for new mail. Please try again."

        fun factory(
            repository: MailRepository,
            attachmentDownloader: AttachmentDownloader,
            knownSendersRepository: KnownSendersRepository,
            session: MailSessionTicket?,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MailViewModel(repository, attachmentDownloader, knownSendersRepository, session) as T
        }
    }
}
