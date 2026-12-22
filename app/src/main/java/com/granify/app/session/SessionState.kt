package com.granify.app.session

sealed interface SessionState {
    /**
     * Startup state: a remembered session may still be silently restored, and no Gmail
     * operation or navigation may proceed until authentication resolves. The navigation
     * layer shows neutral "Checking your mail…" copy and gates restored destinations.
     */
    data object Restoring : SessionState
    data object SignedOut : SessionState
    data object Demo : SessionState
    data class SignedIn(val email: String?) : SessionState
}