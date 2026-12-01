package com.granify.app.util

import android.util.Log
import com.granify.app.BuildConfig
import retrofit2.HttpException

/**
 * Debug-build-only diagnostic logging for failures the app deliberately swallows.
 *
 * This app has several places where an exception is caught and turned into a calm, user-facing
 * fallback rather than an error screen — a failed AI scam check, a failed summary, a single Gmail
 * message that could not be fetched. Those are deliberate product decisions (see
 * `docs/DECISIONS.md`) and must not start throwing. But discarding the cause entirely made them
 * undiagnosable: if the first real Gmail run returns an empty inbox, or the scam check always
 * reports "we could not check this message", there was previously nothing anywhere to say why.
 *
 * Two deliberate constraints:
 *
 * 1. **Debug builds only.** Guarded on [BuildConfig.DEBUG], so release builds carry no logging at
 *    all. Nothing an end user runs writes any of this to logcat.
 * 2. **No message content, ever.** Callers pass a short static description of *what* failed, never
 *    subject lines, sender addresses, or body text. Oumatjie's privacy rules
 *    (`docs/PRODUCT_PRINCIPLES.md`) keep email processing on the device; this keeps the failure
 *    trail on the device too, and content out of it entirely. Note that a `Throwable` from Retrofit
 *    or OkHttp can still carry the request URL, which for Gmail includes a message id — that is an
 *    identifier, not content, and it stays in debug builds only.
 */
internal fun logSwallowed(tag: String, what: String, cause: Throwable) {
    if (BuildConfig.DEBUG) {
        Log.w(tag, "Swallowed a failure: $what", cause)
    }
}

/**
 * Builds the log line for a swallowed failure from values that cannot carry private data:
 * the exception's class name and, when the failure carries one, its numeric HTTP status
 * code. Deliberately excludes the message, cause chain and stack trace — a Throwable's own
 * text can carry Gmail request URLs, local file paths, response excerpts, attachment file
 * names or account identifiers, none of which may reach the log.
 *
 * Returns null when [coroutineStillActive] is false: the operation's coroutine was
 * cancelled, so any late failure is the cancellation surfacing (often as an unrelated
 * IOException from the interrupted call) and must not be reported as a real failure.
 *
 * Kept free of Android and BuildConfig dependencies so unit tests can assert exactly what
 * would be logged.
 */
internal fun swallowedFailureLogLine(
    what: String,
    failure: Throwable,
    coroutineStillActive: Boolean,
): String? {
    if (!coroutineStillActive) return null
    val httpStatus = (failure as? HttpException)?.code()
    return buildString {
        append("Swallowed a failure: ")
        append(what)
        append(" [exception=")
        append(failure::class.java.name)
        if (httpStatus != null) {
            append(" http=")
            append(httpStatus)
        }
        append(']')
    }
}

/**
 * Debug-build-only sibling of [logSwallowed] for callers that cannot safely pass a raw
 * Throwable — e.g. attachment failures whose exception text may carry Gmail identifiers,
 * local paths or response excerpts. Logs exactly what [swallowedFailureLogLine] returns:
 * a classification, never the exception itself.
 */
internal fun logSwallowedClassified(
    tag: String,
    what: String,
    failure: Throwable,
    coroutineStillActive: Boolean,
) {
    if (!BuildConfig.DEBUG) return
    swallowedFailureLogLine(what, failure, coroutineStillActive)?.let { Log.w(tag, it) }
}
