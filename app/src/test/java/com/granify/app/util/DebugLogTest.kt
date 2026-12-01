package com.granify.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import okhttp3.ResponseBody

/**
 * Contract for the attachment-failure diagnostics: the log line may carry only values that
 * cannot hold private data (an exception class name and a numeric HTTP status), and a
 * cancelled operation's late failure must produce no warning at all.
 */
class DebugLogTest {

    @Test
    fun classification_containsOnlyTheExceptionClassName() {
        // A message that looks like everything that must never reach the log.
        val failure = RuntimeException(
            "Bearer ya29.secret http://gmail.googleapis.com/... cache/attachments/ANGjdJ_secret oumatjie-test.pdf",
        )
        val line = swallowedFailureLogLine("could not open an attachment", failure, coroutineStillActive = true)
        assertEquals("Swallowed a failure: could not open an attachment [exception=java.lang.RuntimeException]", line)
    }

    @Test
    fun classification_includesNumericHttpStatusCodeForHttpExceptions() {
        val failure = HttpException(Response.error<Any>(403, ResponseBody.create(null, "")))
        val line = swallowedFailureLogLine("could not open an attachment", failure, coroutineStillActive = true)
        assertTrue(line!!.contains("exception=retrofit2.HttpException"))
        assertTrue(line.contains("http=403"))
    }

    @Test
    fun classification_excludesTheCauseChain() {
        val cause = RuntimeException("cache/attachments/ANGjdJ_secret.pdf")
        val failure = RuntimeException("connection reset mid-response", cause)
        val line = swallowedFailureLogLine("could not open an attachment", failure, coroutineStillActive = true)
        assertFalse(line!!.contains("cache"))
        assertFalse(line.contains("reset"))
        assertFalse(line.contains("secret"))
    }

    @Test
    fun cancelledOperations_produceNoLogLineAtAll() {
        val failure = RuntimeException("Bearer ya29.secret — would look like a real failure")
        assertNull(
            swallowedFailureLogLine("could not open an attachment", failure, coroutineStillActive = false),
        )
    }
}
