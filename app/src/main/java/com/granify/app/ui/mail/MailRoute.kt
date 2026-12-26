package com.granify.app.ui.mail

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.granify.app.ai.AiProvider
import com.granify.app.data.MailRepository
import com.granify.app.data.attachments.AttachmentCache
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.data.senders.KnownSendersRepository
import com.granify.app.data.settings.SettingsRepository
import com.granify.app.pdf.DocumentViewerGate
import com.granify.app.pdf.PdfViewerActivity
import com.granify.app.session.MailSessionTicket
import com.granify.app.session.ReconnectUiState
import com.granify.app.session.SessionViewModel
import com.granify.app.sharing.Recorder
import com.granify.app.ui.components.ErrorScreen
import com.granify.app.ui.components.InfoCardTone
import com.granify.app.ui.components.LoadingScreen
import com.granify.app.ui.components.OumatjieHeroButton
import com.granify.app.ui.components.OumatjieInfoCard
import kotlinx.coroutines.flow.collectLatest

@Composable
fun MailRoute(
    /** The ORIGINAL session ticket, passed end to end — never reconstructed. */
    session: MailSessionTicket?,
    sessionViewModel: SessionViewModel,
    repository: MailRepository,
    attachmentDownloader: AttachmentDownloader,
    knownSendersRepository: KnownSendersRepository,
    settingsRepository: SettingsRepository,
    documentViewerGate: DocumentViewerGate,
    demoAiProvider: AiProvider,
    realAiProviderFor: (apiKey: String) -> AiProvider,
    recorder: Recorder,
    onOpenSettings: () -> Unit,
) {
    val viewModel: MailViewModel = viewModel(
        factory = MailViewModel.factory(
            repository,
            attachmentDownloader,
            knownSendersRepository,
            session,
            recorder,
        ),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snapshot by sessionViewModel.snapshot.collectAsStateWithLifecycle()
    val reconnectState = snapshot.reconnect
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    // Kept here so that coming back from a message returns to the same place in the list.
    val inboxListState = rememberLazyListState()

    val aiFeaturesEnabled by settingsRepository.aiFeaturesEnabled.collectAsStateWithLifecycle(initialValue = false)
    val anthropicApiKey by settingsRepository.anthropicApiKey.collectAsStateWithLifecycle(initialValue = null)
    val realProvider = anthropicApiKey?.let { key -> realAiProviderFor(key) }

    MailRouteEffects(session, sessionViewModel, viewModel, documentViewerGate, snackbarHostState)
    // Scam checking is triggered by opening a message, not by a separate button — but only
    // when a real provider is configured (never the demo heuristic; see ai/DemoAiProvider.kt)
    // and only when the user has explicitly turned AI features on (docs/AI_ASSISTANT.md,
    // "Trigger model").
    LaunchedEffect(state.selectedMessage?.summary?.id, aiFeaturesEnabled, anthropicApiKey) {
        val provider = realProvider
        if (aiFeaturesEnabled && provider != null && state.selectedMessage != null) {
            viewModel.checkForScamSignals(provider)
        }
    }

    Scaffold(snackbarHost = { ReadableSnackbarHost(snackbarHostState) }) { padding ->
        Surface(
            modifier = Modifier.fillMaxSize().padding(padding),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (reconnectState.isNeeded) {
                    ReconnectCard(reconnectState, onConnectAgain = sessionViewModel::connectAgain)
                }
                when {
                    state.isLoading -> LoadingScreen()
                    state.selectedMessage != null -> MessageScreen(
                        message = state.selectedMessage!!,
                        errorMessage = state.errorMessage,
                        downloadingAttachmentId = state.downloadingAttachmentId,
                        isFirstContact = state.selectedMessage!!.summary.id in state.firstContactMessageIds,
                        scamCheck = state.scamCheck,
                        aiFeaturesEnabled = aiFeaturesEnabled,
                        hasRealAiProvider = realProvider != null,
                        summary = state.summary,
                        onBack = viewModel::closeMessage,
                        onDone = viewModel::finishMessage,
                        onMoveToTrash = viewModel::moveSelectedMessageToTrash,
                        onOpenAttachment = viewModel::openAttachment,
                        startExternalActivity = { intent -> context.startActivity(intent) },
                        onSummarize = {
                            viewModel.summarizeSelectedMessage(
                                provider = realProvider ?: demoAiProvider,
                                isDemo = realProvider == null,
                            )
                        },
                    )
                    state.errorMessage != null -> ErrorScreen(
                        message = state.errorMessage.orEmpty(),
                        onTryAgain = viewModel::loadInbox,
                    )
                    else -> InboxScreen(
                        listState = inboxListState,
                        messages = state.inbox,
                        isWholeInbox = state.isWholeInbox,
                        categoryByMessageId = state.categoryByMessageId,
                        isRefreshing = state.isRefreshing,
                        refreshErrorMessage = state.refreshErrorMessage,
                        onRefresh = viewModel::refreshInbox,
                        onOpen = viewModel::openMessage,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
    }
}

/** Material's own snackbar text is small and gone in four seconds, which is easy to miss. */
@Composable
private fun ReadableSnackbarHost(hostState: SnackbarHostState) {
    SnackbarHost(hostState) { data ->
        Snackbar(
            modifier = Modifier.padding(12.dp),
            actionOnNewLine = true,
            action = {
                TextButton(
                    onClick = data::performAction,
                    modifier = Modifier.heightIn(min = 56.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor),
                ) {
                    Text(data.visuals.actionLabel.orEmpty(), style = MaterialTheme.typography.titleLarge)
                }
            },
        ) {
            Text(data.visuals.message, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Replaces the message on screen instead of waiting behind it. */
private suspend fun SnackbarHostState.showNow(message: String) {
    currentSnackbarData?.dismiss()
    showSnackbar(message, actionLabel = "OK", duration = SnackbarDuration.Long)
}

/** Connects this screen's one-off events to the session, the PDF viewer and the snackbar. */
@Composable
private fun MailRouteEffects(
    session: MailSessionTicket?,
    sessionViewModel: SessionViewModel,
    viewModel: MailViewModel,
    documentViewerGate: DocumentViewerGate,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel) {
        // The moment the current ticket is no longer this screen's own ticket, stop all its work.
        sessionViewModel.snapshot.collect { if (it.ticket !== session) viewModel.onSessionInvalidated() }
    }
    LaunchedEffect(viewModel) {
        // Not after a rotation or a visit to Settings: those keep the open message and the list.
        if (viewModel.state.value.needsFirstLoad) viewModel.loadInbox()
    }
    LaunchedEffect(viewModel, lifecycle) {
        // Only while Oumatjie is on screen: a document must not open over another app, and Android
        // would silently block it on newer phones. The event waits for the reader to come back.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.openDocumentEvents.collect { event ->
                val uri = Uri.parse(event.uriString)
                if (event.isStillWanted(viewModel.state.value)) {
                    context.startActivity(PdfViewerActivity.createIntent(context, uri, documentViewerGate.key.value))
                } else {
                    AttachmentCache.delete(context, uri)
                }
            }
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.snackbarMessages.collectLatest { message ->
            snackbarHostState.showNow(message)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.reconnectEvents.collectLatest {
            val card = sessionViewModel.snapshot.value.reconnect
            sessionViewModel.onReauthNeeded(session)
            // With the card already up, nothing else on screen would answer this tap.
            if (card.isNeeded && !card.isConnecting) {
                snackbarHostState.showNow("Tap Connect again at the top, then try this once more.")
            }
        }
    }
}

/**
 * The in-place "Connect again" card (docs/DECISIONS.md, "Google needs to reconnect"), shown
 * wherever the reader is. Google's screen opens only from its button.
 */
@Composable
private fun ReconnectCard(state: ReconnectUiState, onConnectAgain: () -> Unit) {
    val scrollState = rememberScrollState()
    // A new answer starts at its first line, wherever the reader had scrolled to.
    LaunchedEffect(state) { scrollState.scrollTo(0) }
    OumatjieInfoCard(
        tone = InfoCardTone.Highlight,
        contentSpacing = 12.dp,
        // At the largest text the card can be taller than the screen, so its button must scroll into reach.
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = 12.dp)
            .verticalScroll(scrollState),
    ) {
        Text(
            text = state.message ?: "Google needs to reconnect so you can continue reading your emails.",
            style = MaterialTheme.typography.bodyLarge,
        )
        if (state.isConnecting) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text("Connecting to Google…", style = MaterialTheme.typography.titleLarge)
            }
        } else {
            OumatjieHeroButton(label = "Connect again", onClick = onConnectAgain)
        }
    }
}
