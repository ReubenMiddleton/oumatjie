package com.granify.app.session

import android.app.Activity
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.auth.playServicesTrouble
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.fakePendingIntent
import com.granify.app.sharing.FailureReason
import com.granify.app.sharing.ListRecorder
import com.granify.app.sharing.Trouble
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Each attempt at Google is recorded exactly once, by what came of it. */
@OptIn(ExperimentalCoroutinesApi::class)
class SignInRecordingTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val authManager = FakeAuthManager(AuthorizeOutcome.Granted("token"))
    private val api = FakeGmailApiService()
    private val recorder = ListRecorder()

    private fun TestScope.start(isRemembered: Boolean = true) = SessionViewModel(
        authManager,
        GmailMailRepository(api, authManager),
        FakeSessionRepository(isRemembered),
        recorder = recorder,
    ).also { advanceUntilIdle() }

    @Test
    fun restore_isRecordedByWhatCameOfIt() = runTest {
        start()
        authManager.outcome = AuthorizeOutcome.ResolutionRequired(fakePendingIntent())
        start()
        authManager.outcome = AuthorizeOutcome.Failed("No", isTemporary = true, Trouble(FailureReason.OFFLINE))
        start()
        authManager.gate = CompletableDeferred()
        start()

        assertEquals(
            listOf("restore ok", "restore needs_google", "restore failed offline", "restore failed timeout"),
            recorder.lines,
        )
    }

    @Test
    fun aTokenGoogleRefusesTwice_isOneFailure() = runTest {
        api.profileEmail = null
        api.profileFailure = httpFailure(401)

        start()

        assertEquals(listOf("restore failed google 401"), recorder.lines)
    }

    @Test
    fun reconnecting_closedByTheReader_thenDone() = runTest {
        val viewModel = start()
        recorder.lines.clear()
        viewModel.onConsentResult(openReconnect(viewModel, authManager), Activity.RESULT_CANCELED, null)
        advanceUntilIdle()
        authManager.outcome = AuthorizeOutcome.Granted("token")
        viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
        viewModel.connectAgain()
        advanceUntilIdle()

        assertEquals("reconnect ok", recorder.lines.last())
        assertEquals(2, recorder.lines.size)
    }

    @Test
    fun theDemo_isMarkedForAsLongAsItLasts() = runTest {
        val viewModel = start(isRemembered = false)
        viewModel.enterDemo()
        assertTrue(recorder.isDemo)
        viewModel.signOut()
        advanceUntilIdle()

        assertFalse(recorder.isDemo)
        assertEquals(emptyList<String>(), recorder.lines)
    }

    @Test
    fun playServicesNumbers_areKeptOnlyWhenTheyAreKnownOnes() {
        assertEquals(Trouble(FailureReason.OFFLINE), playServicesTrouble(7))
        assertEquals(Trouble(FailureReason.TIMEOUT), playServicesTrouble(15))
        assertEquals(Trouble(FailureReason.PLAY_SERVICES, 10), playServicesTrouble(10))
        assertEquals(Trouble(FailureReason.PLAY_SERVICES), playServicesTrouble(12_501))
        assertEquals(Trouble(FailureReason.PLAY_SERVICES), playServicesTrouble(null))
    }
}
