package com.granify.app.sharing

import android.system.ErrnoException
import com.granify.app.data.MailAuthException
import retrofit2.HttpException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException

/*
 * Every word that can appear in a report, apart from a crash's type and code locations. A report
 * is built only from these, so nothing from a message, a sender or a document can get into one.
 * The receiver (receiver/src/schema.js) refuses anything that is not listed there as well.
 */

private fun Enum<*>.code() = name.lowercase()

enum class TaskCode {
    SIGN_IN,
    RESTORE,
    RECONNECT,

    /** Opening the inbox, and checking for new mail. */
    LOAD_INBOX,
    OPEN_MESSAGE,
    OPEN_DOCUMENT,
    ;

    val wire = code()
}

enum class Outcome {
    OK,

    /** Some of the inbox could not be read. */
    INCOMPLETE,
    FAILED,
    CANCELLED,

    /** Google wants the reader to approve access again. */
    NEEDS_GOOGLE,

    /** The reader left before it finished. */
    ABANDONED,
    ;

    val wire = code()
}

enum class FailureReason {
    OFFLINE,
    TIMEOUT,
    GOOGLE,
    PLAY_SERVICES,
    STORAGE,
    UNKNOWN,
    ;

    val wire = code()
}

/** Problems that are sent straight away instead of waiting for the daily report. */
enum class ProblemCode {
    CRASH,
    FREEZE,
    START_FAILED,
    SIGNED_OUT,
    SIGN_IN_FAILING,
    INBOX_FAILING,
    MESSAGE_FAILING,
    DOCUMENT_FAILING,
    RECORDER_OFF,
    ;

    val wire = code()
}

enum class ScreenCode {
    SIGN_IN,
    CHECKING,
    UNAVAILABLE,
    INBOX,
    SETTINGS,
    ;

    val wire = code()
}

/** Why something failed. [status] is Google's own number for it, when it gave one. */
data class Trouble(val reason: FailureReason, val status: Int? = null) {
    companion object {
        val Unknown = Trouble(FailureReason.UNKNOWN)
    }
}

/** Looks only at the kind of failure. Its text may hold addresses or file names and is never read. */
fun troubleOf(failure: Throwable): Trouble = when (failure) {
    is MailAuthException -> failure.trouble
    is HttpException -> Trouble(FailureReason.GOOGLE, failure.code())
    is FileNotFoundException -> Trouble(FailureReason.STORAGE)
    is InterruptedIOException -> Trouble(FailureReason.TIMEOUT)
    // Android's own fault for a file it could not write, such as on a full phone. Network faults have subclasses.
    is IOException if failure.javaClass == IOException::class.java && failure.cause is ErrnoException ->
        Trouble(FailureReason.STORAGE)
    is IOException -> Trouble(FailureReason.OFFLINE)
    else -> Trouble.Unknown
}
