package com.granify.app.ui.navigation

import com.granify.app.session.SessionSnapshot
import com.granify.app.session.SessionState

object Destinations {
    const val SIGN_IN = "signin"
    const val SETTINGS = "settings"
    const val SHARING = "sharing"
    const val INBOX_EPOCH_ARG = "sessionEpoch"

    /**
     * The inbox destination is keyed by the session epoch it belongs to:
     * every verified session navigates to a fresh entry, so a replacement session can never
     * reuse a stale mail ViewModel or its already-fetched mail. Demo uses [DEMO_SESSION_EPOCH].
     */
    const val DEMO_SESSION_EPOCH = -1
    fun inbox(sessionEpoch: Int): String = "inbox/$sessionEpoch"
    val inboxPattern: String = "inbox/{$INBOX_EPOCH_ARG}"
}

/**
 * Where [snapshot] belongs, or null while that is still being worked out. Pure, because Android can
 * restore any old back stack after closing the app in the background: the session decides the
 * screen, never the restored stack.
 */
internal fun sessionHome(snapshot: SessionSnapshot): String? = when (snapshot.state) {
    SessionState.Restoring -> null
    SessionState.SignedOut, SessionState.Unavailable -> Destinations.SIGN_IN
    SessionState.Demo -> Destinations.inbox(Destinations.DEMO_SESSION_EPOCH)
    is SessionState.SignedIn -> snapshot.ticket?.let { Destinations.inbox(it.sessionEpoch) }
}
