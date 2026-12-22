package com.granify.app.session

import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Google answering badly, slowly or not at all, and what the demo may do to a remembered account. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleTroubleTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
    private val api = FakeGmailApiService()
    private val repository = FakeSessionRepository(initiallySignedIn = true)

    private fun start() = sessionViewModel(authManager = authManager, api = api, sessionRepository = repository)

    @Test
    fun restore_staleToken_isDiscardedAndAskedForAgain() = runTest {
        api.profileEmail = null
        api.profileFailure = httpFailure(401)
        authManager.onDiscard = { api.profileEmail = "demo@example.test" }

        val viewModel = start()
        advanceUntilIdle()

        assertEquals(SessionState.SignedIn("demo@example.test"), viewModel.snapshot.value.state)
        assertEquals(listOf("token"), authManager.discardedTokens)
    }

    @Test
    fun restore_tokenRefusedTwice_asksForSignInRatherThanBlamingTheConnection() = runTest {
        api.profileEmail = null
        api.profileFailure = httpFailure(401)

        val viewModel = start()
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertNotNull(viewModel.snapshot.value.auth.errorMessage)
        assertEquals(2, authManager.authorizeCallCount)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun restore_googleHavingTrouble_keepsTheAccountAndOffersTryAgain() = runTest {
        api.profileEmail = null
        api.profileFailure = httpFailure(503)

        val viewModel = start()
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun restore_googleNeverAnswers_stopsWaiting() = runTest {
        authManager.gate = CompletableDeferred()

        val viewModel = start()
        assertEquals(SessionState.Restoring, viewModel.snapshot.value.state)
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
    }

    @Test
    fun reconnect_tokenRefused_keepsTheSessionAndOffersConnectAgain() = runTest {
        val viewModel = start()
        advanceUntilIdle()
        val ticket = viewModel.snapshot.value.ticket

        api.profileEmail = null
        api.profileFailure = httpFailure(401)
        viewModel.connectAgain()
        advanceUntilIdle()

        assertTrue(viewModel.snapshot.value.ticket === ticket)
        assertTrue(viewModel.snapshot.value.reconnect.isNeeded)
        assertFalse(viewModel.snapshot.value.reconnect.isConnecting)
        assertEquals(listOf("token"), authManager.discardedTokens)
    }

    @Test
    fun leavingTheDemo_keepsTheRememberedAccount() = runTest {
        authManager.outcome = AuthorizeOutcome.Failed("offline", isTemporary = true)
        val viewModel = start()
        advanceUntilIdle()

        viewModel.enterDemo()
        viewModel.signOut()
        viewModel.signOut() // A second tap while Settings is still fading out.
        advanceUntilIdle()

        assertEquals(SessionState.SignedOut, viewModel.snapshot.value.state)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun lateDemoTap_afterSignIn_doesNotEndTheSession() = runTest {
        val viewModel = start()
        advanceUntilIdle()

        viewModel.enterDemo()

        assertEquals(SessionState.SignedIn("demo@example.test"), viewModel.snapshot.value.state)
        assertNull(viewModel.snapshot.value.auth.errorMessage)
    }

    @Test
    fun reconnect_gmailBusy_keepsTheRememberedAccount() = runTest {
        val viewModel = start()
        advanceUntilIdle()

        api.profileEmail = null
        api.profileFailure = httpFailure(403) // Gmail's rate limit, not only a refusal
        viewModel.connectAgain()
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
        assertEquals("demo@example.test", repository.rememberedAccountEmail())
    }

    @Test
    fun restore_anyAnswerButARefusedToken_keepsTheAccount() = runTest {
        val failures = listOf(httpFailure(403), httpFailure(408), httpFailure(429), IllegalStateException("unreadable"))
        api.profileEmail = null
        failures.forEach { failure ->
            api.profileFailure = failure

            val viewModel = start()
            advanceUntilIdle()

            assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
            assertNull(viewModel.snapshot.value.ticket)
            assertEquals("demo@example.test", repository.rememberedAccountEmail())
        }
    }

    @Test
    fun restore_profileNeverAnswers_stopsWaiting() = runTest {
        api.profileGate = CompletableDeferred()

        val viewModel = start()
        advanceUntilIdle()

        assertEquals(SessionState.Unavailable, viewModel.snapshot.value.state)
    }
}
