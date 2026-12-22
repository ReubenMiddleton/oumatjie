package com.granify.app.session

import android.app.PendingIntent

sealed interface SessionState {
    /**
     * A remembered session is being silently restored. No Gmail operation or navigation may
     * proceed until this resolves; the navigation layer shows neutral "Checking your mail…" copy.
     */
    data object Restoring : SessionState

    /**
     * The remembered account could not be checked just now — usually because there is no internet
     * connection. The account is still remembered, but nothing has been verified, so no mail may
     * be shown and no mail ticket exists.
     */
    data object Unavailable : SessionState
    data object SignedOut : SessionState
    data object Demo : SessionState
    data class SignedIn(val email: String?) : SessionState
}

data class SignInUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    /** The intent to launch, when Google asked for the reader's own confirmation. */
    val pendingResolution: PendingIntent? = null,
    /** The key of the consent launch that [pendingResolution] belongs to. */
    val pendingConsentKey: String? = null,
)

/**
 * State of the mid-session "Connect again" card (docs/DECISIONS.md, "Google needs to
 * reconnect"). Never visible unless a signed-in session's Gmail call reported that Google
 * requires the reader's own confirmation.
 */
data class ReconnectUiState(
    /** The card is visible, inviting the reader to reconnect. */
    val isNeeded: Boolean = false,
    /** True from the "Connect again" tap until the attempt succeeds, fails or is cancelled. */
    val isConnecting: Boolean = false,
    /** Replaces the standard card copy after a failed attempt or a cancelled consent screen. */
    val message: String? = null,
)

/**
 * The one authoritative session snapshot. Session state, mail ticket, sign-in state and the
 * reconnect card always change together, so no consumer can see a state and ticket that belong
 * to different sessions.
 */
data class SessionSnapshot(
    val state: SessionState = SessionState.Restoring,
    /** Issued only for a verified session; withdrawn the moment the session ends. */
    val ticket: MailSessionTicket? = null,
    val auth: SignInUiState = SignInUiState(),
    val reconnect: ReconnectUiState = ReconnectUiState(),
)
