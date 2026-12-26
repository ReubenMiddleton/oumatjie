package com.granify.app.sharing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

internal enum class SendResult {
    SENT,

    /** The receiver will never accept this report, so there is no point in keeping it. */
    REFUSED,

    /** This phone's key was cancelled. */
    KEY_CANCELLED,
    TRY_LATER,
}

sealed interface PairResult {
    data object Connected : PairResult
    data object WrongCode : PairResult
    data object Unreachable : PairResult
}

internal data class NewKey(val install: String, val key: String)

/**
 * Talks to the receiver, and to nothing else. Java's own HTTP client rather than the app's OkHttp,
 * so that it works before the rest of the app has started and shares nothing with the Gmail calls.
 * Every function blocks and never throws.
 */
internal class ReportSender(private val baseUrl: String) {

    /** Exchanges the setup code for this phone's own key. Null key means the code was not accepted. */
    fun pair(code: String, wording: Int, agreedOn: String): Result<NewKey?> = runCatching {
        val body = buildJsonObject {
            put("code", code)
            put("wording", wording)
            put("agreed", agreedOn)
        }
        val (status, answer) = call("POST", "/pair", key = null, body = body.toString())
        check(status == HttpURLConnection.HTTP_OK || status in CLIENT_ERRORS) { "No usable answer" }
        if (status != HttpURLConnection.HTTP_OK) return@runCatching null
        val json = Json.parseToJsonElement(answer).jsonObject
        NewKey(
            install = json.getValue("install").jsonPrimitive.content.also { check(INSTALL.matches(it)) },
            key = json.getValue("key").jsonPrimitive.content.also { check(KEY.matches(it)) },
        )
    }

    fun send(report: String, key: String): SendResult {
        val status = runCatching { call("PUT", "/reports", key, report).first }.getOrNull()
        return when (status) {
            HttpURLConnection.HTTP_NO_CONTENT -> SendResult.SENT
            HttpURLConnection.HTTP_UNAUTHORIZED -> SendResult.KEY_CANCELLED
            HttpURLConnection.HTTP_BAD_REQUEST, HttpURLConnection.HTTP_ENTITY_TOO_LARGE -> SendResult.REFUSED
            else -> SendResult.TRY_LATER
        }
    }

    /** True once the receiver confirms that nothing from this phone is left. */
    fun delete(key: String): Boolean = statusOf("DELETE", "/phone", key) == HttpURLConnection.HTTP_NO_CONTENT

    /** Lets the receiver know that sharing ended. True once it knows, or no longer knows this phone. */
    fun stopped(key: String): Boolean {
        val status = statusOf("POST", "/stopped", key)
        return status == HttpURLConnection.HTTP_NO_CONTENT || status == HttpURLConnection.HTTP_UNAUTHORIZED
    }

    private fun statusOf(method: String, path: String, key: String): Int? {
        val answer = runCatching { call(method, path, key, body = null) }
        return answer.getOrNull()?.first
    }

    private fun call(method: String, path: String, key: String?, body: String?): Pair<Int, String> {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            // A redirect would carry the key somewhere else.
            connection.instanceFollowRedirects = false
            key?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val isOk = status == HttpURLConnection.HTTP_OK
            return status to if (isOk) connection.inputStream.bufferedReader().readText() else ""
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        val TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(10).toInt()

        // 429 is left out: too many requests means try later, not a wrong code.
        val CLIENT_ERRORS = listOf(HttpURLConnection.HTTP_BAD_REQUEST, HttpURLConnection.HTTP_FORBIDDEN)
        val INSTALL = Regex("[0-9a-f]{32}")
        val KEY = Regex("[A-Za-z0-9_-]{43}")
    }
}
