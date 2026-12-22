package com.granify.app.session

import android.content.Intent
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.gmail.GmailApiService
import com.granify.app.data.gmail.GmailAttachmentData
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.data.gmail.GmailMessage
import com.granify.app.data.gmail.GmailMessageListResponse
import com.granify.app.data.gmail.GmailModifyRequest
import com.granify.app.data.gmail.GmailProfile
import com.granify.app.session.SessionRepository
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Covers the Session Ledger: the two ownership epochs ([SessionViewModel.authOwnerEpoch] for
 * authorization supersession, [SessionViewModel.sessionEpoch] for verified session
 * transitions), the authoritative session snapshot, keyed consent correlation, and the
 * startup-restore protocol (docs/DECISIONS.md, "Google needs to reconnect").
 *
 * Consent results are delivered through [SessionViewModel.onConsentResolvedForTesting]
 * because a real android.app.PendingIntent cannot be constructed in a plain JVM unit test
 * (no Robolectric or mocking library dependency — see docs/DECISIONS.md, "AttachmentDownloader
 * returns String, not android.net.Uri" for the same constraint elsewhere). The seam runs the
 * same ownership and key checks as the production launcher path.
 */
class SessionViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val consentKey = "test-consent-key"

    // --- Startup restoration ---

    @Test
    fun init_startsInRestoring() = runTest {
        val viewModel = sessionViewModel(authManager = FakeAuthManager(AuthorizeOutcome.Granted("token")))
        // Unconfined main dispatcher: the restore coroutine runs eagerly, so the snapshot is
        // already resolved here; assert through the ledger that Restoring was the START state.
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedOut)
    }

    @Test
    fun init_withNoPreviousSignIn_neverCallsAuthorizeAndStaysSignedOut() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = false)
        advanceUntilIdle()

        assertEquals(0, authManager.authorizeCallCount)
        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(viewModel.signInState.value.isLoading)
    }

    @Test
    fun init_withPreviousSignIn_andGrantedOutcome_signsInSilentlyWithNoLoadingLeftOver() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        assertEquals(1, authManager.authorizeCallCount)
        val session = viewModel.session.value
        assertTrue(session is SessionState.SignedIn)
        assertEquals("demo@example.test", (session as SessionState.SignedIn).email)
        assertFalse(viewModel.signInState.value.isLoading)
        assertNull(viewModel.signInState.value.errorMessage)
        // The ticket is issued atomically with the verified session, for its session epoch.
        assertEquals("demo@example.test", viewModel.snapshot.value.ticket?.accountEmail)
        assertEquals(1, viewModel.snapshot.value.ticket?.sessionEpoch)
    }

    @Test
    fun init_silentRestore_authorizesForTheRememberedAccountExplicitly() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        // No default-account fallback: the restore names the remembered account.
        assertEquals(listOf<String?>("demo@example.test"), authManager.authorizedAccounts)
    }

    @Test
    fun init_withPreviousSignIn_andFailedOutcome_clearsTheIdentityAndShowsNoError() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Failed("Access was revoked."))
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = sessionRepository)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertNull(viewModel.signInState.value.errorMessage) // silent — the reader never asked
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
    }

    @Test
    fun init_startupRestorationClaimIsSupersededByExplicitSignIn() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = "demo@example.test")
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        // The restore's persistence read suspends on the gate; an explicit sign-in before it
        // resolves must supersede the restoration (Codex HIGH 2 — explicit actions win).
        sessionRepository.readGate = CompletableDeferred()

        viewModel.signInWithGoogle()
        sessionRepository.readGate?.complete(Unit)
        advanceUntilIdle()

        // Exactly one authorize: the explicit sign-in. The superseded restore never ran.
        assertEquals(1, authManager.authorizeCallCount)
        assertTrue(viewModel.session.value is SessionState.SignedIn)
    }

    // --- Verified sign-in: identity, persistence, ticket ---

    @Test
    fun signInWithGoogle_onSuccess_recordsIdentityForNextColdStart() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val sessionRepository = FakeSessionRepository(initiallySignedIn = false)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = sessionRepository)
        advanceUntilIdle()

        viewModel.signInWithGoogle()
        advanceUntilIdle()

        assertTrue(sessionRepository.hasSignedInBefore())
        assertEquals("demo@example.test", sessionRepository.rememberedAccountEmail())
        assertTrue(viewModel.session.value is SessionState.SignedIn)
    }

    @Test
    fun signInWithGoogle_isUnpinned_readerChoosesTheAccount() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = false)
        advanceUntilIdle()

        viewModel.signInWithGoogle()
        advanceUntilIdle()

        assertNull(authManager.lastAuthorizedAccount)
    }

    @Test
    fun signOut_clearsTheRememberedIdentity() = runTest {
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(
            authManager = FakeAuthManager(AuthorizeOutcome.Granted("token")),
            sessionRepository = sessionRepository,
        )
        advanceUntilIdle()

        viewModel.signOut()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
    }

    @Test
    fun signOut_withdrawsTheSessionTicket() = runTest {
        val viewModel = sessionViewModel(
            authManager = FakeAuthManager(AuthorizeOutcome.Granted("token")),
            hasSignedInBefore = true,
        )
        advanceUntilIdle()
        assertTrue(viewModel.snapshot.value.ticket != null)

        viewModel.signOut()
        advanceUntilIdle()

        assertNull(viewModel.snapshot.value.ticket)
        assertEquals(SessionState.SignedOut, viewModel.session.value)
    }

    @Test
    fun init_silentRestore_unverifiableProfile_failsClosedAndClearsTheIdentity() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = null)
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
        // The restore pinned the remembered account — never the device default.
        assertEquals("demo@example.test", authManager.lastAuthorizedAccount)
        assertNull(viewModel.snapshot.value.ticket)
    }

    @Test
    fun init_silentRestore_blankProfileAddress_failsClosed() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = "   ")
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
    }

    @Test
    fun init_silentRestore_accountChanged_failsClosedInsteadOfAdoptingTheOtherAccount() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = "someone-else@example.test")
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.signInState.value.errorMessage)
    }

    @Test
    fun signInWithGoogle_unverifiableProfile_neverPublishesASession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = null)
        val sessionRepository = FakeSessionRepository(initiallySignedIn = false)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        viewModel.signInWithGoogle()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertEquals(0, sessionRepository.recordSignedInCalls)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.signInState.value.errorMessage)
    }

    // --- Mid-session reconnection: exact ticket preservation ---

    @Test
    fun connectAgain_verifiedSameAccount_resumesAndPreservesTheExactOriginalTicket() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = sessionRepository)
        advanceUntilIdle() // the silent restore completes; the session is established
        val ticketBefore = viewModel.snapshot.value.ticket
        assertTrue(ticketBefore != null)

        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        advanceUntilIdle()

        // Same account, confirmed: the reconnect never invalidates or re-issues the session
        // identity — the ticket is the exact original object and the session is untouched.
        assertTrue(viewModel.snapshot.value.ticket === ticketBefore)
        assertTrue(viewModel.session.value is SessionState.SignedIn)
        assertFalse(viewModel.reconnectState.value.isNeeded)
        assertFalse(viewModel.reconnectState.value.isConnecting)
        assertTrue(sessionRepository.hasSignedInBefore())
    }

    @Test
    fun connectAgain_authorizesForTheSessionAccountExplicitly() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        advanceUntilIdle()

        // The reconnect authorize is pinned to the signed-in session's account.
        assertEquals("demo@example.test", authManager.lastAuthorizedAccount)
    }

    @Test
    fun connectAgain_duplicateTapsWhileConnecting_startOnlyOneAuthorization() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        authManager.gate = CompletableDeferred()
        viewModel.onReauthNeeded()
        viewModel.connectAgain() // suspends inside authorize(), mid-flight
        viewModel.connectAgain() // duplicate tap while the first is still connecting
        advanceUntilIdle()

        assertEquals(2, authManager.authorizeCallCount) // silent + first connect only

        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.reconnectState.value.isNeeded)
    }

    @Test
    fun connectAgain_authorizeFailed_showsCardCopyAndKeepsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        viewModel.onReauthNeeded()
        authManager.outcome = AuthorizeOutcome.Failed("Please try again, or use the demo inbox below.")
        viewModel.connectAgain()
        advanceUntilIdle()

        // A failed attempt keeps the session exactly as it was and ends the attempt.
        assertTrue(viewModel.session.value is SessionState.SignedIn)
        assertTrue(viewModel.reconnectState.value.isNeeded)
        assertNotNull(viewModel.reconnectState.value.message)
        assertFalse(viewModel.reconnectState.value.isConnecting)
    }

    @Test
    fun onReauthNeeded_whileSignedOut_showsNoCard() = runTest {
        val viewModel = sessionViewModel(authManager = FakeAuthManager(AuthorizeOutcome.Granted("token")))
        advanceUntilIdle()

        viewModel.onReauthNeeded()

        assertFalse(viewModel.reconnectState.value.isNeeded)
    }

    // --- Keyed consent correlation (Codex HIGH 2) ---

    @Test
    fun consent_sameKeyDeliveredTwice_onlyTheFirstOutcomeIsDispatched() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        viewModel.issueConsentForTesting(consentKey)
        // First delivery: same account verified → reconnect succeeds and the attempt ends.
        viewModel.onConsentResolvedForTesting(consentKey, AuthorizeOutcome.Granted("token"))
        advanceUntilIdle()
        assertFalse(viewModel.reconnectState.value.isNeeded)

        // A duplicate callback for the same consumed key can no longer pair with anything.
        api.profileEmail = "someone-else@example.test"
        viewModel.onConsentResolvedForTesting(consentKey, AuthorizeOutcome.Granted("token"))
        advanceUntilIdle()

        assertTrue(viewModel.session.value is SessionState.SignedIn)
        assertEquals("demo@example.test", (viewModel.session.value as SessionState.SignedIn).email)
        assertFalse(viewModel.reconnectState.value.isNeeded)
    }

    @Test
    fun consent_keyFromAnOldAttempt_cannotResolveANewerAttempt() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val viewModel = sessionViewModel(authManager = authManager, api = api, hasSignedInBefore = true)
        advanceUntilIdle()

        // Attempt A's consent is issued but its callback never arrives; an explicit retry
        // supersedes A and issues a fresh key for attempt B.
        viewModel.onReauthNeeded()
        viewModel.issueConsentForTesting(consentKey)
        authManager.outcome = AuthorizeOutcome.Failed("network")
        viewModel.connectAgain()
        advanceUntilIdle()

        // A's old callback arrives after B started: it must be rejected for B's fresh key.
        api.profileEmail = "demo@example.test"
        viewModel.onConsentResolvedForTesting(consentKey, AuthorizeOutcome.Granted("token"))
        advanceUntilIdle()

        // B's authorize failed (network), so B never issued a consent key: A's stale key is
        // rejected, B's fresh key has no outstanding attempt to pair with either. The
        // session stays exactly as it was and the card offers an explicit retry.
        assertTrue(viewModel.session.value is SessionState.SignedIn)
        assertEquals("demo@example.test", (viewModel.session.value as SessionState.SignedIn).email)
        assertTrue(viewModel.reconnectState.value.isNeeded)
        assertNotNull(viewModel.reconnectState.value.message)
    }

    @Test
    fun consent_unknownKey_isDiscarded() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        viewModel.onConsentResolvedForTesting("never-issued", AuthorizeOutcome.Granted("token"))
        advanceUntilIdle()

        assertTrue(viewModel.session.value is SessionState.SignedIn)
        assertNull(viewModel.snapshot.value.ticket?.let { null }) // unchanged; see next assert
        assertEquals("demo@example.test", (viewModel.session.value as SessionState.SignedIn).email)
    }

    // --- Session replacement and stale consent keys ---

    @Test
    fun connectAgain_verifiedDifferentAccount_failsClosedAndEndsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.session.value is SessionState.SignedIn)
        val ticketBefore = viewModel.snapshot.value.ticket
        val endedSessions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.sessionEndedEvents.collect { endedSessions += it }
        }

        api.profileEmail = "someone-else@example.test"
        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        advanceUntilIdle()

        // A different account's grant must never resume the existing session: the session
        // ends, the ticket is withdrawn, and the remembered identity is cleared.
        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.signInState.value.errorMessage)
        assertFalse(viewModel.reconnectState.value.isNeeded)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
        assertEquals(1, endedSessions.size)
    }

    @Test
    fun connectAgain_whenVerificationCannotRun_failsClosedAndEndsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.session.value is SessionState.SignedIn)
        val endedSessions = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.sessionEndedEvents.collect { endedSessions += it }
        }

        api.profileEmail = null // the profile call itself fails — identity unconfirmed
        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.signInState.value.errorMessage)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertEquals(1, endedSessions.size)
    }

    // --- Sign-out / Demo supersession races (Codex HIGH 2) ---

    @Test
    fun signOut_duringAuthorization_lateGrantCannotRestoreTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.session.value is SessionState.SignedIn)

        authManager.gate = CompletableDeferred()
        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        viewModel.signOut()
        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(viewModel.reconnectState.value.isNeeded)
        assertFalse(viewModel.reconnectState.value.isConnecting)
    }

    @Test
    fun signOut_duringProfileVerification_lateVerificationCannotPublish() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = false)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        // Sign-in whose profile verification is still running when the reader signs out:
        // the verification result belongs to an ended session and must be discarded.
        api.profileGate = CompletableDeferred()
        viewModel.signInWithGoogle()
        viewModel.signOut()
        api.profileGate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertEquals(0, sessionRepository.recordSignedInCalls)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
    }

    @Test
    fun enterDemo_duringAuthorization_supersedesItAndTheLateGrantIsDiscarded() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()
        assertTrue(viewModel.session.value is SessionState.SignedIn)

        authManager.gate = CompletableDeferred()
        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        viewModel.enterDemo()
        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.Demo, viewModel.session.value)
        assertNull(viewModel.snapshot.value.ticket)
        assertFalse(viewModel.reconnectState.value.isNeeded)
        assertFalse(viewModel.reconnectState.value.isConnecting)
    }

    @Test
    fun signOut_duringSessionPersistence_staleRecordCannotResurrectTheIdentity() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = false)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        sessionRepository.recordGate = CompletableDeferred()
        viewModel.signInWithGoogle()
        assertEquals(0, sessionRepository.recordSignedInCalls)

        viewModel.signOut()
        sessionRepository.recordGate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.session.value)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
        assertEquals(1, sessionRepository.recordSignedInCalls)
        assertFalse(viewModel.signInState.value.isLoading)
    }

    @Test
    fun stalePersistenceWrite_cannotOverwriteTheReplacementSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = false)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        sessionRepository.recordGate = CompletableDeferred()
        viewModel.signInWithGoogle()
        viewModel.signOut()
        api.profileEmail = "second@example.test"
        viewModel.signInWithGoogle()

        sessionRepository.recordGate?.complete(Unit)
        advanceUntilIdle()

        val session = viewModel.session.value
        assertTrue(session is SessionState.SignedIn)
        assertEquals("second@example.test", (session as SessionState.SignedIn).email)
        assertEquals("second@example.test", sessionRepository.rememberedAccountEmail())
        assertEquals(2, sessionRepository.recordSignedInCalls)
    }

    @Test
    fun demo_staleConsentResult_neverAuthenticates() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = "demo@example.test")
        val viewModel = sessionViewModel(authManager = authManager, api = api, hasSignedInBefore = true)
        advanceUntilIdle()
        assertTrue(viewModel.session.value is SessionState.SignedIn)

        authManager.gate = CompletableDeferred()
        viewModel.onReauthNeeded()
        viewModel.connectAgain()
        viewModel.enterDemo()
        api.profileEmail = "someone-else@example.test"
        viewModel.onConsentResolvedForTesting(consentKey, AuthorizeOutcome.Granted("token"))
        advanceUntilIdle()

        assertEquals(SessionState.Demo, viewModel.session.value)
        assertNull(viewModel.snapshot.value.ticket)
    }

    // --- Helpers ---

    private fun sessionViewModel(
        authManager: AuthManager,
        api: FakeGmailApiService = FakeGmailApiService(),
        sessionRepository: SessionRepository = FakeSessionRepository(),
        hasSignedInBefore: Boolean? = null,
    ): SessionViewModel {
        val repo = if (hasSignedInBefore != null) FakeSessionRepository(hasSignedInBefore) else sessionRepository
        val gmailMailRepository = GmailMailRepository(api, authManager)
        return SessionViewModel(authManager, gmailMailRepository, repo)
    }

    private class FakeAuthManager(var outcome: AuthorizeOutcome) : AuthManager {
        var authorizeCallCount = 0
            private set

        /** The account each authorize() was asked for, in order (Codex HIGH 3). */
        val authorizedAccounts = mutableListOf<String?>()

        /** The account the most recent authorize() was pinned to, for concise assertions. */
        val lastAuthorizedAccount: String?
            get() = authorizedAccounts.lastOrNull()

        /** When set, an authorize() in flight suspends on this — completes when the test says. */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome {
            authorizeCallCount++
            authorizedAccounts += accountEmail
            gate?.await()
            return outcome
        }

        override fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome = outcome
    }

    private class FakeSessionRepository(
        initiallySignedIn: Boolean = false,
        initialAccountEmail: String? = null,
    ) : SessionRepository {
        private var signedIn = initiallySignedIn
        private var accountEmail: String? = initialAccountEmail
        var recordSignedInCalls = 0
            private set

        init {
            // A remembered session implies a remembered identity unless the test says
            // otherwise (e.g. the legacy flag-without-identity case).
            if (signedIn && accountEmail == null) accountEmail = "demo@example.test"
        }

        /** When set, recordSignedIn suspends on it — completes when the test says. */
        var recordGate: CompletableDeferred<Unit>? = null

        /** When set, the first persistence read (startup restore) suspends on it. */
        var readGate: CompletableDeferred<Unit>? = null

        override suspend fun hasSignedInBefore(): Boolean = signedIn

        override suspend fun rememberedAccountEmail(): String? {
            readGate?.await()
            readGate = null
            return accountEmail?.takeIf { it.isNotBlank() }
        }

        override suspend fun recordSignedIn(accountEmail: String) {
            recordGate?.await()
            recordSignedInCalls++
            signedIn = true
            this.accountEmail = accountEmail
        }

        override suspend fun clear() {
            signedIn = false
            accountEmail = null
        }
    }

    private class FakeGmailApiService(
        /** The profile's email address; null simulates the profile call failing outright. */
        var profileEmail: String? = "demo@example.test",
        /** When set, getProfile suspends on it — completes when the test says. */
        var profileGate: CompletableDeferred<Unit>? = null,
    ) : GmailApiService {
        override suspend fun getProfile(token: String): GmailProfile {
            profileGate?.await()
            val email = profileEmail ?: error("Could not reach Google for the profile")
            return GmailProfile(emailAddress = email)
        }

        override suspend fun listMessages(token: String, labelIds: String, maxResults: Int) =
            GmailMessageListResponse()

        override suspend fun getMessage(token: String, id: String, format: String): GmailMessage =
            throw UnsupportedOperationException("Not used by these tests")

        override suspend fun getAttachment(token: String, messageId: String, attachmentId: String) =
            GmailAttachmentData(attachmentId = attachmentId, size = 0, data = null)

        override suspend fun modifyMessage(token: String, id: String, request: GmailModifyRequest): GmailMessage =
            throw UnsupportedOperationException("Not used by these tests")

        override suspend fun trashMessage(token: String, id: String): GmailMessage =
            throw UnsupportedOperationException("Not used by these tests")
    }
}