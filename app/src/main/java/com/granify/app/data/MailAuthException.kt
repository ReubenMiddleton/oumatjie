package com.granify.app.data

import com.granify.app.sharing.Trouble

/**
 * Why a mail call could not proceed against the user's Gmail account. Lets the UI layer tell
 * the two cases apart without knowing anything about the authorization layer's internals.
 */
enum class MailAuthReason {
    /**
     * Google requires the user's own confirmation before access can continue — the
     * authorization outcome carried a resolution the user must complete. The right response
     * is the in-place "Connect again" card, not an error message.
     */
    RESOLUTION_REQUIRED,

    /**
     * The authorization attempt itself failed — anything from a transient network problem to
     * Play services being unavailable to a definitive "access was revoked". The right response
     * is the existing calm error copy with an ordinary retry, which re-runs the mail action.
     */
    AUTH_FAILED,
}

/** Thrown when Gmail access could not be confirmed; the message is safe to show as-is. */
class MailAuthException(
    message: String,
    val authReason: MailAuthReason,
    /** The same failure as a code, for problem reports. */
    val trouble: Trouble = Trouble.Unknown,
) : Exception(message)
