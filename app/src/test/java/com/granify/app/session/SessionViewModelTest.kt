package com.granify.app.session

import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Covers session identity and authorization ownership end to end through the public actions:
 * startup restore, sign-in, consent results, reconnection and sign-out, including every point
 * where an answer can arrive after it stopped being wanted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    // --- Startup restoration ---

    @Test
    fun init_showsRestoringUntilTheRememberedAccountIsRead() = runTest {
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val gate = CompletableDeferred<Unit>()
        repository.readGate = gate
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = repository)
        assertEquals(SessionState.Restoring, viewModel.snapshot.value.state)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
    }

    @Test
    fun init_withNoPreviousSignIn_neverCallsAuthorizeAndStaysSignedOut() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = false)
        advanceUntilIdle()

        assertEquals(0, authManager.authorizeCallCount)
        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(viewModel.snapshot.value.auth.isLoading)
    }

    @Test
    fun init_withPreviousSignIn_andGrantedOutcome_signsInSilentlyWithNoLoadingLeftOver() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        assertEquals(1, authManager.authorizeCallCount)
        val session = viewModel.snapshot.value.state
        assertTrue(session is SessionState.SignedIn)
        assertEquals("demo@example.test", (session as SessionState.SignedIn).email)
        assertFalse(viewModel.snapshot.value.auth.isLoading)
        assertNull(viewModel.snapshot.value.auth.errorMessage)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.auth.errorMessage) // silent — the reader never asked
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
    }

    @Test
    fun init_startupRestorationClaimIsSupersededByExplicitSignIn() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = "demo@example.test")
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        // The restore's persistence read suspends on the gate; an explicit sign-in before it
        // resolves must supersede the restoration.
        val gate = CompletableDeferred<Unit>()
        sessionRepository.readGate = gate
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        assertEquals(0, authManager.authorizeCallCount)

        // The sign-in waits at Google while the superseded restore gets its answer.
        val signInGate = CompletableDeferred<Unit>()
        authManager.gate = signInGate
        viewModel.signInWithGoogle()
        gate.complete(Unit)
        runCurrent()
        signInGate.complete(Unit)
        advanceUntilIdle()

        // Only the reader's own sign-in asked Google, and it named no account.
        assertEquals(listOf<String?>(null), authManager.authorizedAccounts)
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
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
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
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
        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
    }

    @Test
    fun init_silentRestore_whenTheProfileCannotBeRead_showsNoMailAndKeepsTheIdentity() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService(profileEmail = null)
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
        assertTrue(sessionRepository.hasSignedInBefore())
        assertEquals("demo@example.test", sessionRepository.rememberedAccountEmail())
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.snapshot.value.auth.errorMessage)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertEquals(0, sessionRepository.recordSignedInCalls)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.snapshot.value.auth.errorMessage)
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

        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        advanceUntilIdle()

        // Same account, confirmed: the reconnect never invalidates or re-issues the session
        // identity — the ticket is the exact original object and the session is untouched.
        assertTrue(viewModel.snapshot.value.ticket === ticketBefore)
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
        assertTrue(sessionRepository.hasSignedInBefore())
    }

    @Test
    fun connectAgain_authorizesForTheSessionAccountExplicitly() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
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
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain() // suspends inside authorize(), mid-flight
        viewModel.connectAgain() // duplicate tap while the first is still connecting
        runCurrent()

        assertEquals(2, authManager.authorizeCallCount) // silent + first connect only

        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
    }

    @Test
    fun connectAgain_authorizeFailed_showsCardCopyAndKeepsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        authManager.outcome = AuthorizeOutcome.Failed("Please try again, or use the demo inbox below.")
        viewModel.connectAgain()
        advanceUntilIdle()

        // A failed attempt keeps the session exactly as it was and ends the attempt.
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
        assertTrue(viewModel.snapshot.value.reconnect.isNeeded)
        assertNotNull(viewModel.snapshot.value.reconnect.message)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
    }

    @Test
    fun onReauthNeeded_whileSignedOut_showsNoCard() = runTest {
        val viewModel = sessionViewModel(authManager = FakeAuthManager(AuthorizeOutcome.Granted("token")))
        advanceUntilIdle()

        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)

        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
    }

    // --- Session replacement and stale consent keys ---

    @Test
    fun connectAgain_verifiedDifferentAccount_failsClosedAndEndsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)
        val ticketBefore = viewModel.snapshot.value.ticket

        api.profileEmail = "someone-else@example.test"
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        advanceUntilIdle()

        // A different account's grant must never resume the existing session: the session
        // ends, the ticket is withdrawn, and the remembered identity is cleared.
        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.ticket)
        assertNotNull(viewModel.snapshot.value.auth.errorMessage)
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
    }

    @Test
    fun connectAgain_whenVerificationCannotRun_endsTheSessionButKeepsTheIdentity() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)

        api.profileEmail = null // the profile call itself fails — identity unconfirmed
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.ticket)
        assertEquals("demo@example.test", sessionRepository.rememberedAccountEmail())
    }

    // --- Sign-out / Demo supersession races ---

    @Test
    fun signOut_duringAuthorization_lateGrantCannotRestoreTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val sessionRepository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = sessionRepository)
        advanceUntilIdle()
        assertTrue(viewModel.snapshot.value.state is SessionState.SignedIn)

        authManager.gate = CompletableDeferred()
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        viewModel.signOut()
        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertEquals(0, sessionRepository.recordSignedInCalls)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(viewModel.snapshot.value.ticket)
    }

    @Test
    fun enterDemo_duringAuthorization_supersedesItAndTheLateGrantIsDiscarded() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = false)
        advanceUntilIdle()

        authManager.gate = CompletableDeferred()
        viewModel.signInWithGoogle()
        viewModel.enterDemo()
        authManager.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.Demo, viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.ticket)
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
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

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(sessionRepository.hasSignedInBefore())
        assertNull(sessionRepository.rememberedAccountEmail())
        assertEquals(1, sessionRepository.recordSignedInCalls)
        assertFalse(viewModel.snapshot.value.auth.isLoading)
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

        val session = viewModel.snapshot.value.state
        assertTrue(session is SessionState.SignedIn)
        assertEquals("second@example.test", (session as SessionState.SignedIn).email)
        assertEquals("second@example.test", sessionRepository.rememberedAccountEmail())
        assertEquals(2, sessionRepository.recordSignedInCalls)
    }
}
