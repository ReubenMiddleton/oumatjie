package com.granify.app.ui.mail

import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAttachment
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.data.MailSummary
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.data.senders.KnownSendersRepository
import com.granify.app.session.MailSessionTicket
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Covers how the mail screens react when Google requires the reader's own confirmation
 * mid-session (docs/DECISIONS.md, "Google needs to reconnect") — and, just as deliberately,
 * how every *other* kind of failure must not trigger reconnection.
 *
 * These drive the classification directly with a MailAuthException whose authReason is
 * RESOLUTION_REQUIRED — exactly what GmailMailRepository throws when Google's outcome carries
 * a resolution (covered in GmailMailRepositoryTest).
 */
class MailViewModelReconnectTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadInbox_whenGoogleNeedsReconnect_showsNoErrorAndAsksForReconnection() = runTest {
        val repository = FakeMailRepository(loadInboxException = reconnectNeeded())
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()

        assertFalse(viewModel.state.value.isLoading)
        assertNull(viewModel.state.value.errorMessage)
        assertEquals(1, reconnects.size)
    }

    @Test
    fun refreshInbox_whenGoogleNeedsReconnect_keepsTheInboxWithoutAnError() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        repository.loadInboxException = reconnectNeeded()
        viewModel.refreshInbox()

        assertFalse(viewModel.state.value.isRefreshing)
        assertFalse(viewModel.state.value.isLoading)
        assertNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.refreshErrorMessage)
        assertEquals(listOf(repository.message.summary.id), viewModel.state.value.inbox.map { it.id })
        assertEquals(1, reconnects.size)
    }

    @Test
    fun openMessage_whenGoogleNeedsReconnect_staysOnTheInboxWithoutASnackbar() = runTest {
        val repository = FakeMailRepository(loadMessageException = reconnectNeeded())
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)

        assertFalse(viewModel.state.value.isLoading)
        assertNull(viewModel.state.value.selectedMessage)
        assertNull(viewModel.state.value.errorMessage)
        assertNull(withTimeoutOrNull(50) { viewModel.snackbarMessages.first() })
        assertEquals(1, reconnects.size)
    }

    @Test
    fun finishMessage_whenGoogleNeedsReconnect_keepsTheMessageOpenAndNeverReplaysIt() = runTest {
        val repository = FakeMailRepository(markDoneException = reconnectNeeded())
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.finishMessage()

        // The interrupted action is never replayed: one user tap, one repository call.
        assertEquals(1, repository.markDoneCalls)
        assertNotNull(viewModel.state.value.selectedMessage)
        assertTrue(viewModel.state.value.inbox.single().isUnread)
        assertNull(viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.isLoading)
        assertEquals(1, reconnects.size)
    }

    @Test
    fun moveSelectedMessageToTrash_whenGoogleNeedsReconnect_keepsTheMessageAndNeverReplaysIt() = runTest {
        val repository = FakeMailRepository(moveToTrashException = reconnectNeeded())
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.moveSelectedMessageToTrash()

        assertEquals(1, repository.moveToTrashCalls)
        assertNotNull(viewModel.state.value.selectedMessage)
        assertEquals(1, viewModel.state.value.inbox.size)
        assertNull(viewModel.state.value.errorMessage)
        assertEquals(1, reconnects.size)
    }

    @Test
    fun openAttachment_whenGoogleNeedsReconnect_staysOnTheMessageWithoutAnError() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader(failure = reconnectNeeded())
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)

        assertNull(viewModel.state.value.downloadingAttachmentId)
        assertNull(viewModel.state.value.errorMessage)
        assertEquals(1, reconnects.size)
    }

    @Test
    fun loadInbox_whenAuthorizeFailedInstead_showsTheOrdinaryErrorCopy() = runTest {
        val repository = FakeMailRepository(
            loadInboxException = MailAuthException("Access was revoked.", MailAuthReason.AUTH_FAILED),
        )
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()

        // A failed authorize (network blip, Play services, revocation) is an ordinary error
        // with an ordinary retry — never a reconnect prompt.
        assertEquals("Access was revoked.", viewModel.state.value.errorMessage)
        assertTrue(reconnects.isEmpty())
    }

    @Test
    fun openAttachment_processingFailure_showsTheGenericCopyWithoutReconnecting() = runTest {
        val repository = FakeMailRepository()
        // Not a MailAuthException at all: a download that returned no bytes must not be
        // mistaken for a reason to reconnect (see GmailAttachmentDownloader).
        val downloader = FakeAttachmentDownloader(
            failure = IllegalStateException("This document could not be downloaded."),
        )
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)

        assertEquals("We could not open this document. Please try again.", viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.downloadingAttachmentId)
        assertTrue(reconnects.isEmpty())
    }

    // --- Session invalidation: stale Gmail work must neither authorize again nor publish ---

    /**
     * A controllable real-session ticket: the flow starts holding the ticket and the test
     * invalidates the session by setting it to null (exactly what SessionViewModel does).
     */
    private fun ticketFlow(): Pair<MutableStateFlow<MailSessionTicket?>, MailSessionTicket> {
        val flow = MutableStateFlow<MailSessionTicket?>(null)
        val ticket = MailSessionTicket("demo@example.test", 0) { epoch -> flow.value?.sessionEpoch == epoch }
        flow.value = ticket
        return flow to ticket
    }

    @Test
    fun sessionInvalidated_duringPendingInboxLoad_staleResultNeverPublished() = runTest {
        val repository = FakeMailRepository()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository(), ticket)
        val reconnects = collectReconnects(viewModel)

        repository.loadInboxGate = CompletableDeferred()
        viewModel.loadInbox()
        assertEquals(1, repository.loadInboxCalls)

        // The owning session ends while the load is still in flight: the in-flight job is
        // cancelled, and releasing the gate must not publish anything afterwards.
        ticketFlow.value = null
        repository.loadInboxGate?.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.inbox.isEmpty())
        assertNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.refreshErrorMessage)
        assertTrue(reconnects.isEmpty())
    }

    @Test
    fun sessionInvalidated_duringPendingWrite_staleResultNeverPublished() = runTest {
        val repository = FakeMailRepository()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository(), ticket)
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        repository.markDoneGate = CompletableDeferred()
        viewModel.finishMessage()
        assertEquals(1, repository.markDoneCalls)

        ticketFlow.value = null
        repository.markDoneGate?.complete(Unit)

        // The write result belongs to an ended session: the read state must not change and
        // the message must stay exactly as it was (never silently finished).
        assertNotNull(viewModel.state.value.selectedMessage)
        assertTrue(viewModel.state.value.inbox.single().isUnread)
        assertNull(viewModel.state.value.errorMessage)
        assertTrue(reconnects.isEmpty())
    }

    @Test
    fun sessionInvalidated_duringPendingAttachment_viewerEventNeverSent() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository(), ticket)
        val reconnects = collectReconnects(viewModel)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        downloader.gate = CompletableDeferred()
        viewModel.openAttachment(repository.attachment)

        ticketFlow.value = null
        downloader.gate?.complete(Unit)

        // The downloaded document belongs to the ended session: the PDF-open event must
        // never reach the UI, and no error or reconnect prompt may appear either.
        assertNull(withTimeoutOrNull(50) { viewModel.openDocumentEvents.first() })
        assertTrue(reconnects.isEmpty())
        assertNull(viewModel.state.value.errorMessage)
    }

    @Test
    fun queuedViewerEvent_fromAnInvalidatedSession_carriesTheOldGeneration() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository(), ticket)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)

        // The event was queued while the session was still valid, and the session ended
        // before the UI consumed it: the event itself still carries the ORIGINAL ticket,
        // whose liveness check now reports stale — so the consumer (MailScreens) drops it
        // instead of opening a viewer for a session that no longer exists.
        ticketFlow.value = null
        val event = viewModel.openDocumentEvents.first()
        assertTrue(event.session === ticket) // the exact original ticket object
        assertFalse(event.session?.isCurrent() ?: true)
    }

    @Test
    fun sessionInvalidated_newOperationsDoNotRunAtAll() = runTest {
        val repository = FakeMailRepository()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository(), ticket)

        viewModel.loadInbox()
        // The owning session ends; nothing further may start Gmail work — including the
        // authorization a repository call would perform against the (now unpinned) account.
        ticketFlow.value = null

        viewModel.loadInbox()
        viewModel.refreshInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.finishMessage()
        viewModel.moveSelectedMessageToTrash()

        assertEquals(1, repository.loadInboxCalls) // only the pre-invalidation load
        assertEquals(0, repository.markDoneCalls)
        assertEquals(0, repository.moveToTrashCalls)
        assertNull(viewModel.state.value.selectedMessage)
    }

    @Test
    fun onSessionInvalidated_forgetsTheEndedSessionsMail() = runTest {
        val repository = FakeMailRepository()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository(), ticket)
        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)

        ticketFlow.value = null
        viewModel.onSessionInvalidated()

        assertEquals(MailUiState(), viewModel.state.value)
    }

    @Test
    fun documentEvent_opensOnlyForTheCurrentSessionAndTheMessageStillOnScreen() = runTest {
        val repository = FakeMailRepository()
        val (ticketFlow, ticket) = ticketFlow()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository(), ticket)
        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)
        val event = viewModel.openDocumentEvents.first()

        assertTrue(event.isStillWanted(viewModel.state.value))
        viewModel.closeMessage()
        assertFalse(event.isStillWanted(viewModel.state.value))
        viewModel.openMessage(repository.message.summary.id)
        assertTrue(event.isStillWanted(viewModel.state.value))
        ticketFlow.value = null
        assertFalse(event.isStillWanted(viewModel.state.value))
    }

    @Test
    fun openAttachment_secondTapReplacesTheFirst_soLeavingCancelsEverything() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader()
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())
        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        downloader.gate = CompletableDeferred()

        viewModel.openAttachment(repository.attachment)
        viewModel.openAttachment(repository.attachment.copy(id = "attachment-2"))
        viewModel.closeMessage()
        downloader.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, downloader.startedCalls)
        assertEquals(0, downloader.finishedCalls)
        assertNull(withTimeoutOrNull(50) { viewModel.openDocumentEvents.first() })
    }

    @Test
    fun finishMessage_failingDuringADownload_doesNotLeaveItLookingBusy() = runTest {
        val repository = FakeMailRepository(markDoneException = IllegalStateException("no connection"))
        val downloader = FakeAttachmentDownloader()
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())
        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        downloader.gate = CompletableDeferred()
        viewModel.openAttachment(repository.attachment)

        viewModel.finishMessage()

        assertNotNull(viewModel.state.value.selectedMessage)
        assertNull(viewModel.state.value.downloadingAttachmentId)
    }

    // --- An inbox that failed to load is never called empty ---

    @Test
    fun loadInbox_whenNoListedMessageCouldBeRead_isAnErrorNotAnEmptyInbox() = runTest {
        val repository = FakeMailRepository().apply { inboxLoad = InboxLoad(emptyList(), isComplete = false) }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()

        assertEquals("We could not load your mail.", viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.hasLoadedInbox)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun firstLoadInterruptedByReconnect_isNotLoadedAndCheckForNewMailLoadsIt() = runTest {
        val repository = FakeMailRepository(loadInboxException = reconnectNeeded())
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        assertFalse(viewModel.state.value.hasLoadedInbox)

        repository.loadInboxException = null
        viewModel.refreshInbox()

        assertTrue(viewModel.state.value.hasLoadedInbox)
        assertEquals(1, viewModel.state.value.inbox.size)
    }

    @Test
    fun needsFirstLoad_onlyBeforeAnythingHappened() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        assertTrue(viewModel.state.value.needsFirstLoad)

        // After this, a rotation finds an open message and a list, and must keep both.
        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        assertFalse(viewModel.state.value.needsFirstLoad)

        assertFalse(MailUiState(isLoading = true).needsFirstLoad)
        assertFalse(MailUiState(errorMessage = "failed").needsFirstLoad)
    }

    /** The auth-shaped failure the repository layer reports when Google needs the user. */
    private fun reconnectNeeded(): MailAuthException = MailAuthException(
        "Please sign in again to continue.",
        MailAuthReason.RESOLUTION_REQUIRED,
    )

    /** Collects reconnect events in the background for the whole test. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.collectReconnects(viewModel: MailViewModel): MutableList<Unit> {
        val reconnects = mutableListOf<Unit>()
        // Unconfined so the collector is already waiting when the eagerly-run action
        // coroutine sends — otherwise the event sits buffered until something advances the
        // scheduler, which the assertions below never do.
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.reconnectEvents.collect { reconnects += it }
        }
        return reconnects
    }

    @Test
    fun refreshNeedingReconnect_ofAnEmptyInbox_stopsCallingItEmpty() = runTest {
        val repository = FakeMailRepository().apply { inboxLoad = InboxLoad(emptyList(), isComplete = true) }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        assertTrue(viewModel.state.value.isWholeInbox)

        repository.loadInboxException = reconnectNeeded()
        viewModel.refreshInbox()

        assertFalse(viewModel.state.value.isWholeInbox)
    }

    @Test
    fun reloadNeedingReconnect_ofAnEmptyInbox_stopsCallingItEmpty() = runTest {
        val repository = FakeMailRepository().apply { inboxLoad = InboxLoad(emptyList(), isComplete = true) }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        assertTrue(viewModel.state.value.isWholeInbox)

        repository.loadInboxException = reconnectNeeded()
        viewModel.loadInbox()

        assertFalse(viewModel.state.value.isWholeInbox)
        assertNull(viewModel.state.value.errorMessage)
    }

    /** A trimmed twin of MailViewModelTest's fake, with injectable per-call exceptions. */
    private class FakeMailRepository(
        var loadInboxException: Exception? = null,
        var loadMessageException: Exception? = null,
        var markDoneException: Exception? = null,
        var moveToTrashException: Exception? = null,
    ) : MailRepository {
        val attachment = MailAttachment(
            id = "attachment-1",
            name = "Sample.pdf",
            mimeType = "application/pdf",
            sizeLabel = "10 KB",
        )
        val message = MailMessage(
            summary = MailSummary(
                id = "message-1",
                senderName = "Sender",
                senderAddress = "sender@example.test",
                subject = "Subject",
                preview = "Preview",
                receivedLabel = "Today",
                isUnread = true,
                attachmentCount = 1,
            ),
            bodyParagraphs = listOf("Body"),
            attachments = listOf(attachment),
        )
        var inboxLoad = InboxLoad(messages = listOf(message.summary), isComplete = true)
        var markDoneCalls = 0
            private set
        var moveToTrashCalls = 0
            private set
        var loadInboxCalls = 0
            private set

        /** When set, the corresponding call suspends on it — completes when the test says. */
        var loadInboxGate: CompletableDeferred<Unit>? = null
        var markDoneGate: CompletableDeferred<Unit>? = null

        override suspend fun loadInbox(session: MailSessionTicket?): InboxLoad {
            loadInboxCalls++
            loadInboxGate?.await()
            loadInboxException?.let { throw it }
            return inboxLoad
        }

        override suspend fun loadMessage(id: String, session: MailSessionTicket?): MailMessage {
            loadMessageException?.let { throw it }
            return message
        }

        override suspend fun markDone(id: String, session: MailSessionTicket?) {
            markDoneCalls++
            markDoneGate?.await()
            markDoneException?.let { throw it }
        }

        override suspend fun moveToTrash(id: String, session: MailSessionTicket?) {
            moveToTrashCalls++
            moveToTrashException?.let { throw it }
        }
    }

    private class FakeAttachmentDownloader(private val failure: Exception? = null) : AttachmentDownloader {
        /** When set, download suspends on it — completes when the test says. */
        var gate: CompletableDeferred<Unit>? = null
        var startedCalls = 0
            private set
        var finishedCalls = 0
            private set

        override suspend fun download(
            messageId: String,
            attachment: MailAttachment,
            /** Not checked here: the view model does. */
            session: MailSessionTicket?,
        ): String {
            startedCalls++
            gate?.await()
            failure?.let { throw it }
            finishedCalls++
            return "content://oumatjie/attachment"
        }
    }

    private class FakeKnownSendersRepository : KnownSendersRepository {
        override suspend fun isFirstContact(address: String): Boolean = false

        override suspend fun recordSeen(addresses: Collection<String>) = Unit
    }
}
