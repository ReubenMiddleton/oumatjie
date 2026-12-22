package com.granify.app.ui.navigation

object Destinations {
    const val SIGN_IN = "signin"
    const val SETTINGS = "settings"
    const val INBOX_EPOCH_ARG = "sessionEpoch"

    /**
     * The inbox destination is keyed by the session epoch it belongs to (Codex HIGH 2/3):
     * every verified session navigates to a fresh entry, so a replacement session can never
     * reuse a stale mail ViewModel or its already-fetched mail. Demo uses [DEMO_SESSION_EPOCH].
     */
    const val DEMO_SESSION_EPOCH = -1
    fun inbox(sessionEpoch: Int): String = "inbox/$sessionEpoch"
    val inboxPattern: String = "inbox/{$INBOX_EPOCH_ARG}"
}
