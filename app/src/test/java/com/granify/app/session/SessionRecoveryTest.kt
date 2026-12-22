package com.granify.app.session

import android.app.Activity
import androidx.lifecycle.ViewModelStore
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.fakePendingIntent
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Covers what can go wrong around Google's own screen and at startup: cancelling, rotating, being
 * closed by Android, late or repeated answers, and starting without a connection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRecoveryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    // --- Consent: one result per launch, always for the attempt that opened it ---

    @Test
    fun consent_cancelledDuringReconnect_offersConnectAgainAndKeepsTheSession() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()
        val ticketBefore = viewModel.snapshot.value.ticket

        val key = openReconnect(viewModel, authManager)
        viewModel.onConsentResult(key, Activity.RESULT_CANCELED, null)
        advanceUntilIdle()

        val reconnect = viewModel.snapshot.value.reconnect
        assertTrue(reconnect.isNeeded)
        assertFalse(reconnect.isConnecting)
        assertNotNull(reconnect.message)
        assertTrue(viewModel.snapshot.value.ticket === ticketBefore)

        // The button works again: a second tap can still reconnect.
        authManager.outcome = AuthorizeOutcome.Granted("token")
        viewModel.connectAgain()
        advanceUntilIdle()
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertTrue(viewModel.snapshot.value.ticket === ticketBefore)
    }

    @Test
    fun consent_couldNotBeOpenedDuringReconnect_offersConnectAgain() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()

        val key = openReconnect(viewModel, authManager)
        viewModel.onConsentLaunchFailed(key)

        assertTrue(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
        assertNull(viewModel.snapshot.value.auth.pendingConsentKey)
    }

    @Test
    fun consent_cancelledDuringSignIn_explainsAndAllowsAnotherTry() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.ResolutionRequired(fakePendingIntent()))
        val viewModel = sessionViewModel(authManager = authManager)
        advanceUntilIdle()

        viewModel.signInWithGoogle()
        advanceUntilIdle()
        viewModel.onConsentResult(viewModel.consentKey(), Activity.RESULT_CANCELED, null)

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(viewModel.snapshot.value.auth.isLoading)
        assertNotNull(viewModel.snapshot.value.auth.errorMessage)
        assertNull(viewModel.snapshot.value.auth.pendingConsentKey)
    }

    @Test
    fun consent_approvedDuringSignIn_signsIn() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.ResolutionRequired(fakePendingIntent()))
        val viewModel = sessionViewModel(authManager = authManager)
        advanceUntilIdle()
        viewModel.signInWithGoogle()
        advanceUntilIdle()

        authManager.consentOutcome = AuthorizeOutcome.Granted("token")
        viewModel.onConsentResult(viewModel.consentKey(), Activity.RESULT_OK, null)
        assertTrue(viewModel.snapshot.value.auth.isLoading || viewModel.snapshot.value.ticket != null)
        advanceUntilIdle()

        assertEquals(SessionState.SignedIn("demo@example.test"), viewModel.snapshot.value.state)
    }

    @Test
    fun consent_rotationWhileGoogleIsOpen_reattachesInsteadOfLaunchingAgain() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()
        val ticketBefore = viewModel.snapshot.value.ticket
        val key = openReconnect(viewModel, authManager)

        // The recreated activity sees the same key, must not open Google twice, and must still
        // be able to deliver the answer.
        assertEquals(ConsentStep.Launch, viewModel.nextConsentStep(key))
        assertEquals(ConsentStep.Reattach, viewModel.nextConsentStep(key))
        assertEquals(ConsentStep.Reattach, viewModel.nextConsentStep(key))
        authManager.consentOutcome = AuthorizeOutcome.Granted("token")
        viewModel.onConsentResult(key, Activity.RESULT_OK, null)
        advanceUntilIdle()

        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertTrue(viewModel.snapshot.value.ticket === ticketBefore)
        assertEquals(ConsentStep.Ignore, viewModel.nextConsentStep(key))
    }

    @Test
    fun consent_afterProcessRecreation_theOldKeyMeansNothingToTheNewProcess() = runTest {
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val before = sessionViewModel(authManager = authManager, sessionRepository = repository)
        advanceUntilIdle()
        val oldKey = openReconnect(before, authManager)

        // Android killed the process behind Google's screen. The new one restores and verifies
        // for itself; a saved answer for the old key changes nothing.
        authManager.outcome = AuthorizeOutcome.Granted("token")
        val after = sessionViewModel(authManager = authManager, sessionRepository = repository)
        assertEquals(ConsentStep.Ignore, after.nextConsentStep(oldKey))
        after.onConsentResult(oldKey, Activity.RESULT_OK, null)
        advanceUntilIdle()

        assertEquals(SessionState.SignedIn("demo@example.test"), after.snapshot.value.state)
        assertFalse(after.snapshot.value.reconnect.isConnecting)
        assertEquals(0, authManager.resolveCallCount)
    }

    @Test
    fun consent_sameResultDeliveredTwice_countsOnce() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val api = FakeGmailApiService()
        val viewModel = sessionViewModel(authManager = authManager, api = api, hasSignedInBefore = true)
        advanceUntilIdle()
        val key = openReconnect(viewModel, authManager)

        authManager.consentOutcome = AuthorizeOutcome.Granted("token")
        api.profileGate = CompletableDeferred()
        viewModel.onConsentResult(key, Activity.RESULT_OK, null)
        viewModel.onConsentResult(key, Activity.RESULT_OK, null) // while the first is being verified
        viewModel.onConsentResult(key, Activity.RESULT_CANCELED, null)
        api.profileGate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, authManager.resolveCallCount)
        assertEquals(ReconnectUiState(), viewModel.snapshot.value.reconnect)
    }

    @Test
    fun consent_googleAsksAgainAfterApproval_opensNothingWithoutATap() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()
        val key = openReconnect(viewModel, authManager)

        authManager.consentOutcome = AuthorizeOutcome.ResolutionRequired(fakePendingIntent())
        viewModel.onConsentResult(key, Activity.RESULT_OK, null)
        advanceUntilIdle()

        assertNull(viewModel.snapshot.value.auth.pendingConsentKey)
        assertTrue(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
    }

    @Test
    fun consent_fromASupersededSignIn_cannotResolveTheNewerOne() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.ResolutionRequired(fakePendingIntent()))
        val viewModel = sessionViewModel(authManager = authManager)
        advanceUntilIdle()
        viewModel.signInWithGoogle()
        advanceUntilIdle()
        val firstKey = viewModel.consentKey()

        viewModel.signInWithGoogle()
        advanceUntilIdle()
        val secondKey = viewModel.consentKey()
        authManager.consentOutcome = AuthorizeOutcome.Granted("token")
        viewModel.onConsentResult(firstKey, Activity.RESULT_OK, null)
        advanceUntilIdle()

        assertNotEquals(firstKey, secondKey)
        assertEquals(0, authManager.resolveCallCount)
        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertEquals(secondKey, viewModel.snapshot.value.auth.pendingConsentKey)
    }

    @Test
    fun consent_afterSignOut_isDiscarded() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = sessionViewModel(authManager = authManager, hasSignedInBefore = true)
        advanceUntilIdle()
        val key = openReconnect(viewModel, authManager)

        viewModel.signOut()
        authManager.consentOutcome = AuthorizeOutcome.Granted("token")
        viewModel.onConsentResult(key, Activity.RESULT_OK, null)
        advanceUntilIdle()

        assertEquals(SessionSnapshot(state = SessionState.SignedOut), viewModel.snapshot.value)
        assertEquals(0, authManager.resolveCallCount)
    }

    // --- Starting without a connection ---

    @Test
    fun restore_whenGoogleCannotBeReached_keepsTheAccountAndShowsNoMail() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Failed("offline", isTemporary = true))
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = repository)
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.ticket)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())

        authManager.outcome = AuthorizeOutcome.Granted("token")
        viewModel.restoreRememberedSession()
        advanceUntilIdle()
        assertEquals(SessionState.SignedIn("demo@example.test"), viewModel.snapshot.value.state)
    }

    @Test
    fun unavailable_signInAgainThatFails_stillRemembersTheAccount() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Failed("offline", isTemporary = true))
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = repository)
        advanceUntilIdle()

        viewModel.signInWithGoogle()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertFalse(viewModel.snapshot.value.auth.isLoading)
        assertEquals("offline", viewModel.snapshot.value.auth.errorMessage)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun restore_whenGoogleNeedsTheReader_opensNothingAndKeepsTheAccount() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.ResolutionRequired(fakePendingIntent()))
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = repository)
        advanceUntilIdle()

        assertEquals(SessionSnapshot(state = SessionState.SignedOut), viewModel.snapshot.value)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    // --- Tickets and ownership ---

    @Test
    fun onReauthNeeded_fromAnEarlierSession_isIgnored() = runTest {
        val viewModel = sessionViewModel(FakeAuthManager(AuthorizeOutcome.Granted("token")), hasSignedInBefore = true)
        advanceUntilIdle()
        val oldTicket = viewModel.snapshot.value.ticket
        viewModel.signOut()
        viewModel.signInWithGoogle()
        advanceUntilIdle()

        viewModel.onReauthNeeded(oldTicket)

        // Same account, different session: the old ticket is dead and cannot raise the card.
        assertFalse(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(oldTicket!!.isCurrent())
        assertTrue(viewModel.snapshot.value.ticket!!.isCurrent())
    }

    @Test
    fun whenTheScreenIsGoneForGood_itsTicketStopsWorking() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val store = ViewModelStore()
        val viewModel = sessionViewModel(authManager = authManager, sessionRepository = repository)
        store.put("session", viewModel)
        advanceUntilIdle()
        val ticket = viewModel.snapshot.value.ticket!!

        store.clear()

        assertFalse(ticket.isCurrent())
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun endingASession_clearsItsDocumentsExactlyWhenItEnds() = runTest {
        var ended = 0
        val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
        val viewModel = SessionViewModel(
            authManager,
            GmailMailRepository(FakeGmailApiService(), authManager),
            FakeSessionRepository(initiallySignedIn = true),
            onMailSessionEnded = { ended++ },
        )
        advanceUntilIdle()
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        advanceUntilIdle()
        assertEquals(0, ended) // a restore and a same-account reconnect end nothing

        viewModel.signOut()
        assertEquals(1, ended)
    }

    @Test
    fun demoDuringAnotherAccountsSignIn_putsTheRememberedAccountBack() = runTest {
        val authManager = FakeAuthManager(AuthorizeOutcome.Failed("offline", isTemporary = true))
        val api = FakeGmailApiService(profileEmail = "second@example.test")
        val repository = FakeSessionRepository(initiallySignedIn = true)
        val viewModel = sessionViewModel(authManager = authManager, api = api, sessionRepository = repository)
        advanceUntilIdle()

        authManager.outcome = AuthorizeOutcome.Granted("token")
        repository.recordGate = CompletableDeferred()
        viewModel.signInWithGoogle()
        advanceUntilIdle()
        viewModel.enterDemo()
        repository.recordGate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(SessionState.Demo, viewModel.snapshot.value.state)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }
}
