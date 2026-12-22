package com.granify.app.session

import kotlinx.coroutines.CancellationException

/**
 * Thrown by [MailSessionTicket.ensureCurrent] when the session a Gmail request belongs to
 * was invalidated before the request could be dispatched. Deliberately a
 * [CancellationException]: stale work stops silently, exactly like a cancelled download —
 * it must never surface as an error, a snackbar or a reconnect prompt on a screen that is
 * being torn down anyway.
 */
class MailSessionInvalidatedException :
    CancellationException("The Gmail session this request belonged to has ended.")

/**
 * A verifiable ticket for one signed-in Gmail session: which verified account its mail
 * operations may talk to, which session epoch issued it, and how to re-check that the
 * epoch is still current at Gmail's request-dispatch boundaries.
 *
 * The ticket is issued ONCE, when the session's identity is verified, and is then passed
 * end to end as the original object: the same-account reconnection flow deliberately does
 * not re-issue or reconstruct it, so a reconnect can be recognized as a continuation of the
 * exact same session. Ticket liveness is ownership by session epoch — a replacement session
 * (even for the same account) issues a ticket for a different epoch, so tickets from an old
 * session fail their liveness check and can never dispatch or open a viewer there.
 *
 * Every session-scoped Gmail operation carries its ticket explicitly (Codex HIGH 3), so
 * authorization can never silently fall back to the device's default Google account, and a
 * request can never be dispatched after its session was invalidated. Demo mail runs without
 * a ticket and never touches Google.
 */
class MailSessionTicket(
    /** The verified Google account this session's Gmail requests are bound to. */
    val accountEmail: String,
    /** The session epoch that issued this ticket (see SessionViewModel). */
    val sessionEpoch: Int,
    private val isSessionEpochCurrent: (Int) -> Boolean,
) {
    /**
     * Fails fast, cancellation-style, when the owning session has been invalidated or
     * replaced since the request started — closing the authorize-to-dispatch window so a
     * request whose session died mid-flight never starts its Gmail HTTP operation.
     */
    fun ensureCurrent() {
        if (!isCurrent()) throw MailSessionInvalidatedException()
    }

    /**
     * Exact current ownership: true only while the session epoch that issued this ticket is
     * still the app's current one. Used both before dispatch and immediately before opening
     * a viewer for a queued event.
     */
    fun isCurrent(): Boolean = isSessionEpochCurrent(sessionEpoch)

    override fun equals(other: Any?): Boolean =
        other is MailSessionTicket &&
            other.accountEmail == accountEmail &&
            other.sessionEpoch == sessionEpoch

    override fun hashCode(): Int = 31 * accountEmail.hashCode() + sessionEpoch

    override fun toString(): String = "MailSessionTicket"
}
