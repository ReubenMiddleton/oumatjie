package com.granify.app.session

import android.app.PendingIntent
import android.content.Intent
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.auth.SIGN_IN_UNFINISHED_MESSAGE
import com.granify.app.auth.authorizeWithTimeout
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.sharing.FailureReason
import com.granify.app.sharing.NoRecorder
import com.granify.app.sharing.Outcome
import com.granify.app.sharing.Recorder
import com.granify.app.sharing.TaskCode
import com.granify.app.sharing.Trouble

/**
 * Runs one authorization attempt from Google's answer to a verified session. Every step that
 * suspends is followed by an ownership check, so an attempt that was superseded, signed out of or
 * replaced by the demo stops without publishing anything.
 *
 * A grant is never enough on its own: the account behind it is looked up and, for a restore or
 * reconnect, must be the account the session already belonged to.
 */
internal class AuthorizationFlow(
    private val authManager: AuthManager,
    gmailMailRepository: GmailMailRepository,
    private val sessionRepository: SessionRepository,
    private val ledger: SessionLedger,
    private val recorder: Recorder = NoRecorder,
) {
    val consent = PendingConsent(ledger::owns)

    private val accounts = AccountLookup(authManager, gmailMailRepository)

    suspend fun restore(attempt: AuthAttempt) {
        val hasSignedIn = sessionRepository.hasSignedInBefore()
        val email = sessionRepository.rememberedAccountEmail()
        when {
            !ledger.owns(attempt) -> Unit
            // A flag without an address (older installs) cannot be verified: start again.
            !hasSignedIn || email.isNullOrBlank() -> {
                ledger.end(SessionState.SignedOut)
                ledger.forget()
            }
            else -> authorize(attempt.copy(expectedEmail = email))
        }
    }

    /** Always names the expected account, so Google can never fall back to the device default. */
    suspend fun authorize(attempt: AuthAttempt) {
        recorder.began(attempt.purpose.task)
        val outcome = authManager.authorizeWithTimeout(GmailMailRepository.REQUIRED_SCOPES, attempt.expectedEmail)
        settle(outcome, attempt)
    }

    suspend fun finishConsent(attempt: AuthAttempt, data: Intent?) {
        val outcome = authManager.resolveAuthorizationResult(data)
        if (outcome is AuthorizeOutcome.ResolutionRequired) {
            // One tap opens at most one Google screen; asking again needs a new tap.
            abandon(attempt)
        } else {
            settle(outcome, attempt)
        }
    }

    /** The reader closed Google's screen, or it could not be opened. The session is untouched. */
    fun abandon(attempt: AuthAttempt) {
        recorder.ended(attempt.purpose.task, Outcome.CANCELLED)
        showFailure(attempt, SIGN_IN_UNFINISHED_MESSAGE)
    }

    private suspend fun settle(outcome: AuthorizeOutcome, attempt: AuthAttempt) {
        if (!ledger.owns(attempt)) return
        when (outcome) {
            is AuthorizeOutcome.Granted -> verify(outcome.accessToken, attempt)
            is AuthorizeOutcome.ResolutionRequired -> askReader(outcome.pendingIntent, attempt)
            is AuthorizeOutcome.Failed -> {
                recorder.ended(attempt.purpose.task, Outcome.FAILED, outcome.trouble)
                when {
                    attempt.purpose != AuthPurpose.Restore -> showFailure(attempt, outcome.message)
                    outcome.isTemporary -> ledger.end(SessionState.Unavailable)
                    else -> {
                        // Silent: the reader has not asked for anything yet.
                        ledger.end(SessionState.SignedOut)
                        ledger.forget()
                    }
                }
            }
        }
    }

    private fun askReader(pendingIntent: PendingIntent, attempt: AuthAttempt) {
        if (attempt.purpose == AuthPurpose.Restore) {
            // Nothing opens on its own at startup. The account stays remembered.
            recorder.ended(TaskCode.RESTORE, Outcome.NEEDS_GOOGLE)
            ledger.end(SessionState.SignedOut)
            return
        }
        val key = consent.open(attempt)
        ledger.update { it.copy(auth = SignInUiState(pendingResolution = pendingIntent, pendingConsentKey = key)) }
    }

    private suspend fun verify(accessToken: String, attempt: AuthAttempt) {
        val account = accounts.check(accessToken)
        when {
            !ledger.owns(attempt) -> Unit
            account is AccountCheck.Unreachable -> onUnreachable(attempt, account.trouble)
            account == AccountCheck.TokenRejected -> onTokenRejected(attempt)
            account is AccountCheck.Known && attempt.expectedEmail in listOf(null, account.email) -> {
                recorder.ended(attempt.purpose.task, Outcome.OK)
                if (attempt.purpose == AuthPurpose.Reconnect) {
                    // Same account: the session, its ticket and the open message are untouched.
                    ledger.update { it.copy(auth = SignInUiState(), reconnect = ReconnectUiState()) }
                } else {
                    ledger.establish(attempt, account.email)
                }
            }
            else -> {
                recorder.ended(attempt.purpose.task, Outcome.FAILED)
                val message = when {
                    account !is AccountCheck.Known -> UNVERIFIED_SIGN_IN_MESSAGE
                    attempt.purpose == AuthPurpose.Reconnect -> DIFFERENT_ACCOUNT_MESSAGE
                    else -> ACCOUNT_CHANGED_MESSAGE
                }
                ledger.end(SessionState.SignedOut, message)
                ledger.forget()
            }
        }
    }

    /**
     * The account could not be confirmed, so no mail may be shown under this grant. That says
     * nothing against the remembered account, which is kept for the next try.
     */
    private fun onUnreachable(attempt: AuthAttempt, trouble: Trouble) {
        recorder.ended(attempt.purpose.task, Outcome.FAILED, trouble)
        if (attempt.purpose == AuthPurpose.SignIn) {
            showFailure(attempt, UNREACHABLE_SIGN_IN_MESSAGE)
        } else {
            ledger.end(SessionState.Unavailable)
        }
    }

    /** Says nothing about the account itself, so nothing is forgotten and an open session stays. */
    private suspend fun onTokenRejected(attempt: AuthAttempt) {
        val isRestore = attempt.purpose == AuthPurpose.Restore
        if (isRestore && !attempt.isRetry) {
            // The remembered token had gone stale. Ask once more; a second refusal needs the reader.
            authorize(attempt.copy(isRetry = true))
            return
        }
        recorder.ended(attempt.purpose.task, Outcome.FAILED, Trouble(FailureReason.GOOGLE, HTTP_UNAUTHORIZED))
        if (isRestore) {
            ledger.end(SessionState.SignedOut, UNVERIFIED_SIGN_IN_MESSAGE)
        } else {
            showFailure(attempt, UNVERIFIED_SIGN_IN_MESSAGE)
        }
    }

    private fun showFailure(attempt: AuthAttempt, signInMessage: String) = ledger.update {
        if (attempt.purpose == AuthPurpose.Reconnect) {
            it.copy(
                auth = SignInUiState(),
                reconnect = ReconnectUiState(isNeeded = true, message = RECONNECT_FAILED_MESSAGE),
            )
        } else {
            it.copy(auth = SignInUiState(errorMessage = signInMessage))
        }
    }

    private val AuthPurpose.task: TaskCode
        get() = when (this) {
            AuthPurpose.Restore -> TaskCode.RESTORE
            AuthPurpose.SignIn -> TaskCode.SIGN_IN
            AuthPurpose.Reconnect -> TaskCode.RECONNECT
        }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val RECONNECT_FAILED_MESSAGE =
            "We could not reconnect to Google. Check your internet connection, then tap Connect again."
        const val UNVERIFIED_SIGN_IN_MESSAGE =
            "Oumatjie could not confirm which Google account signed in, so it did not finish " +
                "signing you in. Please try again."
        const val UNREACHABLE_SIGN_IN_MESSAGE =
            "Oumatjie could not reach Gmail, so it did not finish signing you in. " +
                "Check your internet connection, then tap Continue with Google to try again."
        const val ACCOUNT_CHANGED_MESSAGE =
            "Google would connect a different account than last time, so Oumatjie did not sign you in. " +
                "Tap Continue with Google to choose your account."
        const val DIFFERENT_ACCOUNT_MESSAGE =
            "Google reconnected with a different account, so Oumatjie signed you out to stay safe. " +
                "Tap Continue with Google to sign in with the account you want."
    }
}
