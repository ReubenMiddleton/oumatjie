package com.granify.app.data.gmail

import android.content.Intent
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.session.MailSessionInvalidatedException
import com.granify.app.session.MailSessionTicket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmailMailRepositoryTest {
    private val sampleMessage = GmailMessage(
        id = "msg-1",
        labelIds = listOf("INBOX", "UNREAD"),
        snippet = "See you Sunday",
        payload = GmailMessagePart(
            headers = listOf(
                GmailHeader("Subject", "Lunch on Sunday"),
                GmailHeader("From", "Sarah <sarah@example.test>"),
            ),
        ),
    )

    // The session state these tickets are live against: bumping it invalidates every ticket
    // issued for an earlier generation, exactly like SessionViewModel ending a session.
    private val sessionEpochFlow = MutableStateFlow(0)

    private fun ticket(accountEmail: String = "demo@example.test", sessionEpoch: Int = 0) = MailSessionTicket(
        accountEmail = accountEmail,
        sessionEpoch = sessionEpoch,
        isSessionEpochCurrent = { epoch -> sessionEpochFlow.value == epoch },
    )

    @Test
    fun loadInbox_mapsGmailMessagesToSummaries() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        val inbox = repository.loadInbox(session = ticket())

        assertTrue(inbox.isComplete)
        assertEquals(1, inbox.messages.size)
        val summary = inbox.messages.single()
        assertEquals("Sarah", summary.senderName)
        assertEquals("Lunch on Sunday", summary.subject)
        assertTrue(summary.isUnread)
    }

    @Test
    fun loadInbox_authorizesForTheSessionTicketAccountExplicitly() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("test-token"))
        val repository = GmailMailRepository(api, authManager)

        repository.loadInbox(session = ticket(accountEmail = "gran@example.test"))

        // The request named its own verified account: no default-account fallback.
        assertEquals(listOf<String?>("gran@example.test"), authManager.authorizedAccounts)
    }

    @Test
    fun markDone_removesTheUnreadLabel() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        repository.markDone("msg-1", session = ticket())

        assertEquals(listOf("UNREAD"), api.modifyRequests.single().second.removeLabelIds)
    }

    @Test
    fun moveToTrash_callsTheTrashEndpoint() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        repository.moveToTrash("msg-1", session = ticket())

        assertEquals(listOf("msg-1"), api.trashedIds)
    }

    @Test
    fun loadInbox_dropsAMessageThatFailsToFetchInsteadOfFailingTheWholeInbox() = runTest {
        val okMessage = sampleMessage.copy(id = "msg-ok")
        val api = FakeGmailApiService(
            messages = mutableMapOf("msg-ok" to okMessage, "msg-broken" to sampleMessage.copy(id = "msg-broken")),
            listedIds = listOf("msg-ok", "msg-broken"),
            failingIds = setOf("msg-broken"),
        )
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        val inbox = repository.loadInbox(session = ticket())

        assertEquals(listOf("msg-ok"), inbox.messages.map { it.id })
        assertFalse(inbox.isComplete)
    }

    @Test
    fun loadInbox_emptyIdListIsACompleteEmptyInbox() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf(), listedIds = emptyList())
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        val inbox = repository.loadInbox(session = ticket())

        assertTrue(inbox.messages.isEmpty())
        assertTrue(inbox.isComplete)
    }

    @Test
    fun loadInbox_allDetailFetchesFailingIsAnIncompleteEmptyPage() = runTest {
        val api = FakeGmailApiService(
            messages = mutableMapOf("msg-1" to sampleMessage),
            failingIds = setOf("msg-1"),
        )
        val repository = GmailMailRepository(api, FakeAuthManager(AuthorizeOutcome.Granted("test-token")))

        val inbox = repository.loadInbox(session = ticket())

        assertTrue(inbox.messages.isEmpty())
        assertFalse(inbox.isComplete)
    }

    @Test
    fun loadInbox_wrapsAuthFailuresAsMailAuthException() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Failed("Access was revoked."))
        val repository = GmailMailRepository(api, authManager)

        val failure = runCatching { repository.loadInbox(session = ticket()) }.exceptionOrNull()

        assertTrue(failure is MailAuthException)
        assertEquals("Access was revoked.", failure?.message)
        // AUTH_FAILED, not RESOLUTION_REQUIRED: a temporary or revoked-authorize failure must
        // keep the ordinary calm error copy, never raise the reconnect card.
        assertEquals(MailAuthReason.AUTH_FAILED, (failure as MailAuthException).authReason)
    }

    // --- Request isolation at the Gmail dispatch boundary (Codex HIGH 3) ---

    @Test
    fun loadInbox_whenSessionInvalidatedBeforeAuthorization_neverAuthorizesOrDispatches() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("test-token"))
        val repository = GmailMailRepository(api, authManager)

        // The session ended before the request even started.
        sessionEpochFlow.value = 1
        val failure = runCatching { repository.loadInbox(session = ticket()) }.exceptionOrNull()

        assertTrue(failure is MailSessionInvalidatedException)
        assertEquals(0, authManager.authorizeCallCount)
        assertEquals(0, api.listMessagesCalls)
    }

    @Test
    fun loadInbox_whenSessionInvalidatedAfterAuthorization_skipsTheGmailDispatch() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("test-token"))
        val repository = GmailMailRepository(api, authManager)

        // Authorization completes, then the session ends before anything is dispatched.
        authManager.authorizeGate = CompletableDeferred()
        val outcome = async { runCatching { repository.loadInbox(session = ticket()) } }
        advanceUntilIdle()
        assertEquals(1, authManager.authorizeCallCount)
        assertEquals(0, api.listMessagesCalls)
        sessionEpochFlow.value = 1
        authManager.authorizeGate?.complete(Unit)

        val failure = outcome.await().exceptionOrNull()
        assertTrue(failure is MailSessionInvalidatedException)
        assertEquals(0, api.listMessagesCalls)
    }

    @Test
    fun markDone_whenSessionInvalidatedAfterAuthorization_neverReachesGmail() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("test-token"))
        val repository = GmailMailRepository(api, authManager)

        // An invalidated Done reading must not dispatch a write that was never sent.
        authManager.authorizeGate = CompletableDeferred()
        val outcome = async { runCatching { repository.markDone("msg-1", session = ticket()) } }
        advanceUntilIdle()
        assertEquals(0, api.modifyRequests.size)
        sessionEpochFlow.value = 1
        authManager.authorizeGate?.complete(Unit)

        assertTrue(outcome.await().exceptionOrNull() is MailSessionInvalidatedException)
        assertEquals(0, api.modifyRequests.size)
    }

    @Test
    fun loadInbox_whenAnotherSessionReplacedThisOne_neverDispatchesForTheOldAccount() = runTest {
        val api = FakeGmailApiService(messages = mutableMapOf("msg-1" to sampleMessage))
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("test-token"))
        val repository = GmailMailRepository(api, authManager)

        // Account A's request is still pending when account B's session replaces it (the
        // ticket now names B's generation): A's request must not touch B's mailbox.
        val staleTicket = ticket(accountEmail = "a@example.test", sessionEpoch = 0)
        sessionEpochFlow.value = 1

        val failure = runCatching { repository.loadInbox(session = staleTicket) }.exceptionOrNull()

        assertTrue(failure is MailSessionInvalidatedException)
        assertEquals(0, authManager.authorizeCallCount)
        assertEquals(0, api.listMessagesCalls)
    }

    // Note: there is no test here for the ResolutionRequired branch of authHeader() tagging its
    // MailAuthException with RESOLUTION_REQUIRED — AuthorizeOutcome.ResolutionRequired carries a
    // real android.app.PendingIntent, which cannot be safely constructed in a plain JVM unit
    // test (the same documented constraint as SessionViewModelTest's silent-reauth note). The
    // branch is implemented and mirrors the AUTH_FAILED branch above; the MailViewModel layer,
    // which acts on the reason, is fully covered in MailViewModelTest via a directly
    // constructed MailAuthException, and the end-to-end path is a real-emulator acceptance
    // step.

    private class FakeGmailApiService(
        private val messages: MutableMap<String, GmailMessage>,
        private val listedIds: List<String> = messages.keys.toList(),
        private val failingIds: Set<String> = emptySet(),
    ) : GmailApiService {
        val modifyRequests = mutableListOf<Pair<String, GmailModifyRequest>>()
        val trashedIds = mutableListOf<String>()
        var listMessagesCalls = 0
            private set

        override suspend fun getProfile(token: String) = GmailProfile(emailAddress = "demo@example.test")

        override suspend fun listMessages(token: String, labelIds: String, maxResults: Int): GmailMessageListResponse {
            listMessagesCalls++
            return GmailMessageListResponse(messages = listedIds.map { GmailMessageRef(it) })
        }

        override suspend fun getMessage(token: String, id: String, format: String): GmailMessage {
            if (id in failingIds) error("Simulated fetch failure for $id")
            return messages.getValue(id)
        }

        override suspend fun getAttachment(token: String, messageId: String, attachmentId: String) =
            GmailAttachmentData(attachmentId = attachmentId, size = 0, data = null)

        override suspend fun modifyMessage(token: String, id: String, request: GmailModifyRequest): GmailMessage {
            modifyRequests += id to request
            return messages.getValue(id)
        }

        override suspend fun trashMessage(token: String, id: String): GmailMessage {
            trashedIds += id
            return messages.getValue(id)
        }
    }

    private class FakeAuthManager(val outcome: AuthorizeOutcome) : AuthManager {
        var authorizeCallCount = 0
            private set
        val authorizedAccounts = mutableListOf<String?>()

        /** When set, authorize suspends on it — completes when the test says. */
        var authorizeGate: CompletableDeferred<Unit>? = null

        override suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome {
            authorizeCallCount++
            authorizedAccounts += accountEmail
            authorizeGate?.await()
            return outcome
        }

        override fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome = outcome
    }
}
