package com.granify.app.sharing

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class ReportSenderTest {
    private val server = OneAnswerServer()
    private val sender = ReportSender(server.url)
    private val key = "k".repeat(43)

    @After
    fun tearDown() = server.close()

    @Test
    fun send_understandsEveryAnswer() {
        val expected = mapOf(
            204 to SendResult.SENT,
            400 to SendResult.REFUSED,
            413 to SendResult.REFUSED,
            401 to SendResult.KEY_CANCELLED,
            429 to SendResult.TRY_LATER,
            500 to SendResult.TRY_LATER,
        )
        for ((status, result) in expected) {
            server.status = status
            assertEquals("for $status", result, sender.send("{}", key))
        }
        assertTrue(server.lastRequest.startsWith("PUT /reports HTTP/1.1"))
        assertTrue(server.lastRequest.contains("Authorization: Bearer $key"))
    }

    @Test
    fun aRedirect_isNotFollowed() {
        server.status = 302
        assertEquals(SendResult.TRY_LATER, sender.send("{}", key))
        assertEquals(1, server.requests)
    }

    @Test
    fun withoutAConnection_everythingWaits() {
        server.close()

        assertEquals(SendResult.TRY_LATER, sender.send("{}", key))
        assertFalse(sender.delete(key))
        assertTrue(sender.pair("ABCDE-FGHJK", 1, "2027-01-10").isFailure)
    }

    @Test
    fun delete_isOnlyDoneWhenConfirmed() {
        server.status = 500
        assertFalse(sender.delete(key))
        server.status = 204
        assertTrue(sender.delete(key))
    }

    @Test
    fun pair_returnsTheKey_orNothingForAWrongCode() {
        server.status = 200
        server.body = """{"install":"$INSTALL","key":"$key"}"""
        assertEquals(NewKey(INSTALL, key), sender.pair("ABCDE-FGHJK", 1, "2027-01-10").getOrThrow())

        server.status = 403
        assertNull(sender.pair("ABCDE-FGHJK", 1, "2027-01-10").getOrThrow())
    }

    @Test
    fun pair_anAnswerThatIsNotAKey_isNotAccepted() {
        server.status = 200
        server.body = "<html>Sign in to this Wi-Fi</html>"

        assertTrue(sender.pair("ABCDE-FGHJK", 1, "2027-01-10").isFailure)
    }
}

/** Gives every request the same answer. */
internal class OneAnswerServer : AutoCloseable {
    @Volatile var status = 204

    @Volatile var body = ""

    @Volatile var lastRequest = ""

    @Volatile var requests = 0

    private val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val url = "http://127.0.0.1:${socket.localPort}"

    private val worker = thread(isDaemon = true) {
        while (runCatching { answerOne() }.isSuccess) Unit
    }

    private fun answerOne() = socket.accept().use { client ->
        val input = client.getInputStream().bufferedReader()
        val head = generateSequence { input.readLine()?.ifEmpty { null } }.toList()
        val lengths = head.mapNotNull { it.lowercase().substringAfter("content-length: ", "").toIntOrNull() }
        repeat(lengths.sum()) { input.read() }
        requests++
        lastRequest = head.joinToString("\n")
        val size = if (status == 204) "" else "Content-Length: ${body.length}\r\n"
        val answer = "HTTP/1.1 $status Answer\r\n${size}Location: $url/elsewhere\r\nConnection: close\r\n\r\n$body"
        client.getOutputStream().write(answer.toByteArray())
    }

    override fun close() {
        socket.close()
        worker.join()
    }
}
