package com.granify.app.session

import android.app.Activity
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.granify.app.auth.AuthManager
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.sharing.NoRecorder
import com.granify.app.sharing.Recorder
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The session actions a reader can take. [SessionLedger] owns who may authorize and which session
 * is current; [AuthorizationFlow] turns Google's answers into a verified session. Google's consent
 * screen only ever opens because of [signInWithGoogle] or [connectAgain].
 */
class SessionViewModel(
    authManager: AuthManager,
    gmailMailRepository: GmailMailRepository,
    sessionRepository: SessionRepository,
    onMailSessionEnded: () -> Unit = {},
    private val recorder: Recorder = NoRecorder,
) : ViewModel() {
    private val ledger = SessionLedger(sessionRepository, onMailSessionEnded)
    private val flow = AuthorizationFlow(authManager, gmailMailRepository, sessionRepository, ledger, recorder)

    val snapshot: StateFlow<SessionSnapshot> = ledger.snapshot

    init {
        restoreRememberedSession()
    }

    /** Runs at startup, and again when the reader taps "Try again" while [SessionState.Unavailable]. */
    fun restoreRememberedSession() {
        // Claimed before the first suspension, so any explicit action supersedes it.
        val attempt = ledger.claim(AuthPurpose.Restore)
        ledger.update { SessionSnapshot(state = SessionState.Restoring) }
        viewModelScope.launch { flow.restore(attempt) }
    }

    /** Ignored once signed in: a late tap on the closing sign-in screen must not end the session. */
    fun enterDemo() {
        if (snapshot.value.state is SessionState.SignedIn) return
        recorder.demo(true)
        ledger.end(SessionState.Demo)
    }

    fun signInWithGoogle() {
        val current = snapshot.value
        val hasInbox = current.state is SessionState.SignedIn || current.state is SessionState.Demo
        if (hasInbox || current.auth.isLoading) return
        // No expected account: the reader is choosing one.
        val attempt = ledger.claim(AuthPurpose.SignIn)
        ledger.update { SessionSnapshot(state = SessionState.SignedOut, auth = SignInUiState(isLoading = true)) }
        viewModelScope.launch { flow.authorize(attempt) }
    }

    /** The "Connect again" tap. Repeated taps while an attempt is running are ignored. */
    fun connectAgain() {
        val current = snapshot.value
        val email = current.ticket?.accountEmail
        if (email == null || current.reconnect.isConnecting) return
        val attempt = ledger.claim(AuthPurpose.Reconnect, expectedEmail = email)
        ledger.update { it.copy(reconnect = ReconnectUiState(isNeeded = true, isConnecting = true)) }
        viewModelScope.launch { flow.authorize(attempt) }
    }

    /**
     * A Gmail call made for [session] found that Google needs the reader. Ignored when that
     * session is no longer the current one. Shows the card and opens nothing.
     */
    fun onReauthNeeded(session: MailSessionTicket?) {
        val current = snapshot.value
        if (session == null || current.ticket !== session || current.reconnect.isConnecting) return
        ledger.update { it.copy(reconnect = it.reconnect.copy(isNeeded = true)) }
    }

    fun nextConsentStep(key: String): ConsentStep = flow.consent.step(key)

    fun onConsentResult(key: String, resultCode: Int, data: Intent?) {
        val attempt = flow.consent.take(key) ?: return
        if (resultCode != Activity.RESULT_OK) {
            flow.abandon(attempt)
            return
        }
        // The key is spent. Sign-in shows progress again while the account is checked.
        ledger.update { it.copy(auth = SignInUiState(isLoading = attempt.purpose == AuthPurpose.SignIn)) }
        viewModelScope.launch { flow.finishConsent(attempt, data) }
    }

    fun onConsentLaunchFailed(key: String) {
        flow.consent.take(key)?.let(flow::abandon)
    }

    /**
     * Forgets the account only when there was one to sign out of. This also leaves the demo, and a
     * repeated tap finds nobody signed in: neither may erase an account that is still remembered.
     */
    fun signOut() {
        val state = snapshot.value.state
        val hadAccount = state != SessionState.Demo && state != SessionState.SignedOut
        ledger.end(SessionState.SignedOut)
        recorder.demo(false)
        if (hadAccount) viewModelScope.launch { ledger.forget() }
    }

    /** The activity is gone for good: tickets held by anything still running must stop working. */
    override fun onCleared() {
        ledger.end(SessionState.SignedOut)
        recorder.demo(false)
    }

    companion object {
        fun factory(
            authManager: AuthManager,
            gmailMailRepository: GmailMailRepository,
            sessionRepository: SessionRepository,
            onMailSessionEnded: () -> Unit,
            recorder: Recorder,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SessionViewModel(authManager, gmailMailRepository, sessionRepository, onMailSessionEnded, recorder) as T
        }
    }
}
