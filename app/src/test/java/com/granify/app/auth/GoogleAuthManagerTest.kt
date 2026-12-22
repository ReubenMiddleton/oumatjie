package com.granify.app.auth

import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** How waiting for Play services ends when it is silent or gives up by itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleAuthManagerTest {
    private val silent: Task<Any> = TaskCompletionSource<Any>().task

    /** Every Play services call answers with [task]. */
    private fun managerAnswering(task: Task<Any>): GoogleAuthManager {
        val type = AuthorizationClient::class.java
        val client = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> task }
        return GoogleAuthManager(client as AuthorizationClient)
    }

    @Test
    fun authorize_playServicesSilent_isATemporaryFailureAfterTheLimit() = runTest {
        val outcome = managerAnswering(silent).authorizeWithTimeout(listOf("scope"), null)

        assertTrue((outcome as AuthorizeOutcome.Failed).isTemporary)
        assertEquals(GOOGLE_TIMEOUT_MILLIS, currentTime)
    }

    @Test
    fun authorize_playServicesCancelsItself_isATemporaryFailure() = runTest {
        val outcome = managerAnswering(Tasks.forCanceled()).authorizeWithTimeout(listOf("scope"), null)

        assertTrue((outcome as AuthorizeOutcome.Failed).isTemporary)
    }

    @Test
    fun authorize_callerCancelled_doesNotCarryOn() = runTest {
        var carriedOn = false
        val job = launch {
            managerAnswering(silent).authorizeWithTimeout(listOf("scope"), null)
            carriedOn = true
        }
        runCurrent()
        job.cancel()
        job.join()

        assertFalse(carriedOn)
    }

    @Test
    fun discardToken_neverBlocksOrThrows() = runTest {
        managerAnswering(silent).discardToken("token")
        assertTrue(currentTime in 1 until GOOGLE_TIMEOUT_MILLIS)

        managerAnswering(Tasks.forCanceled()).discardToken("token")
        managerAnswering(Tasks.forException(IllegalStateException())).discardToken("token")
    }
}
