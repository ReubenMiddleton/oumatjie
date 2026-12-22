package com.granify.app.session

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.gmail.GmailMailRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SignInUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    /** The intent to launch, when Google asked for the reader's own confirmation. */
    val pendingResolution: PendingIntent? = null,
    /** The fresh key of the consent launch that [pendingResolution] belongs to. */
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
    /** True from the "Connect again" tap through verification and persistence. */
    val isConnecting: Boolean = false,
    /** Replaces the standard card copy after a failed attempt or a cancelled consent screen. */
    val message: String? = null,
)

/**
 * The one authoritative session snapshot. Session state, the mail session ticket, the
 * sign-in screen state and the reconnect card are always updated together in a single
 * [MutableStateFlow.update], so no consumer can observe mismatched state and ticket
 * identity (Codex HIGH 2/3). Everything else is derived from it.
 */
data class SessionSnapshot(
    val state: SessionState = SessionState.Restoring,
    /** Issued only for a verified session; withdrawn the moment the session ends. */
    val ticket: MailSessionTicket? = null,
    val auth: SignInUiState = SignInUiState(),
    val reconnect: ReconnectUiState = ReconnectUiState(),
)

/**
 * The Session Ledger — the single owner of Google session identity and authorization.
 *
 * Two epochs enforce the two distinct ownership rules (Codex HIGH 2):
 *
 * - [authOwnerEpoch] changes hands whenever the *right to drive authorization* moves — an
 *   explicit "Continue with Google" tap, entering the Demo, sign-out, or a background
 *   restoration being superseded. An authorization attempt records the epoch it started
 *   under; results and verification continuations are abandoned the moment their epoch is
 *   no longer current, no matter how the hand-over happened.
 * - [sessionEpoch] changes only on *verified session transitions* — a new session is
 *   established, or the current one ends. Every Gmail operation carries a
 *   [MailSessionTicket] issued for the session epoch it belongs to; Gmail's request
 *   boundaries re-run the ticket's liveness check before each dispatch, so a request whose
 *   session ended or was replaced (even for the same account) stops, cancellation-style.
 *
 * Startup restoration claims [authOwnerEpoch] synchronously, before its first suspension;
 * any explicit user action supersedes it. Only the current authorization owner may initiate
 * verification, persist identity or publish a session. Persistence mutations are serialized
 * under [sessionMutationMutex] with stale-write re-validation, so sign-out and session
 * establishment cannot race across the suspension points inside DataStore writes.
 *
 * Consent correlation is keyed: each consent launch carries a fresh UUID that the
 * navigation layer registers individually (see GranifyNavHost); a result is only ever
 * accepted for the attempt and key that launched it (Codex HIGH 2).
 */
class SessionViewModel(
    private val authManager: AuthManager,
    private val gmailMailRepository: GmailMailRepository,
    private val sessionRepository: SessionRepository,
) : ViewModel() {

    private val _snapshot = MutableStateFlow(SessionSnapshot())
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    // Derived, ordered views over the one authoritative snapshot. Eagerly shared on the
    // main dispatcher so `.value` stays truthful for tests and recomposition alike.
    val session: StateFlow<SessionState> = _snapshot
        .map { it.state }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionState.Restoring)

    val signInState: StateFlow<SignInUiState> = _snapshot
        .map { it.auth }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, SignInUiState())

    val reconnectState: StateFlow<ReconnectUiState> = _snapshot
        .map { it.reconnect }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReconnectUiState())

    /** Serializes persistence mutations against sign-out and session establishment. */
    private val sessionMutationMutex = Mutex()

    // Main-thread-only ownership state (every mutation happens inside _snapshot.update or
    // the sessionMutationMutex, both confined to the main dispatcher).
    private var sessionEpoch = 0
    private var authOwnerEpoch = 0

    /** One-shot notification that an identity failure ended the session from the mail screen. */
    private val _sessionEndedEvents = Channel<Unit>(Channel.BUFFERED)
    val sessionEndedEvents: Flow<Unit> = _sessionEndedEvents.receiveAsFlow()

    /**
     * An in-flight authorization attempt: which auth owner and session epoch it started
     * under, whether it is a reconnect, which identity it must verify against (null for a
     * fresh explicit sign-in), and the key of the consent it launched, if any.
     */
    private data class AuthAttempt(
        val ownerEpoch: Int,
        val sessionEpoch: Int,
        val isReconnect: Boolean,
        val expectedEmail: String?,
        var consentKey: String? = null,
    )

    private var outstandingAttempt: AuthAttempt? = null

    /** Consent launches that have already started — rotation re-runs must not re-launch. */
    private val launchedConsentKeys = mutableSetOf<String>()

    /** Fresh UUID per consent launch — never reused across attempts or process recreation. */
    private fun newConsentKey(): String = UUID.randomUUID().toString()

    private fun isSessionEpochCurrent(epoch: Int): Boolean = epoch == sessionEpoch

    init {
        attemptSilentRestore()
    }

    /**
     * Startup restoration. Ownership of the authorization is claimed synchronously, before
     * the first suspension, so an explicit sign-in, Demo or sign-out that happens while the
     * remembered session is being read or verified supersedes this attempt instead of
     * racing it (Codex HIGH 2).
     */
    private fun attemptSilentRestore() {
        authOwnerEpoch++
        val attempt = AuthAttempt(
            ownerEpoch = authOwnerEpoch,
            sessionEpoch = sessionEpoch,
            isReconnect = false,
            expectedEmail = null,
        )
        viewModelScope.launch {
            val rememberedEmail = sessionRepository.rememberedAccountEmail()
            // Ownership recheck after the persistence read suspension.
            if (attempt.ownerEpoch != authOwnerEpoch) return@launch
            if (!sessionRepository.hasSignedInBefore() || rememberedEmail.isNullOrBlank()) {
                // A remembered session without a remembered identity cannot be verified for
                // continuity (legacy installs, or an inconclusive earlier verification).
                // Fail closed: clear the flag and show the ordinary sign-in screen.
                sessionMutationMutex.withLock {
                    if (attempt.ownerEpoch != authOwnerEpoch) return@withLock
                    sessionRepository.clear()
                    transitionToSignedOutFromRestoring()
                }
                return@launch
            }

            // The silent restore is explicitly for the remembered account: authorization can
            // never silently target the device's default account (Codex HIGH 3).
            val outcome = authManager.authorize(GmailMailRepository.REQUIRED_SCOPES, rememberedEmail)
            if (attempt.ownerEpoch != authOwnerEpoch) return@launch
            when (outcome) {
                is AuthorizeOutcome.ResolutionRequired -> {
                    // Google needs the reader's own confirmation. Never launch anything
                    // automatically: fall back to the ordinary sign-in screen; tapping
                    // "Continue with Google" resolves it the explicit way. The remembered
                    // identity is kept — this isn't proof the account is gone for good.
                    transitionToSignedOutFromRestoring()
                }
                is AuthorizeOutcome.Failed -> {
                    // A genuine, resolved failure (e.g. access was revoked) — stop trying on
                    // every future cold start and fall back to the ordinary sign-in screen.
                    // The clear is serialized and skipped if a newer session already exists.
                    sessionMutationMutex.withLock {
                        if (attempt.ownerEpoch != authOwnerEpoch) return@withLock
                        if (_snapshot.value.state !is SessionState.SignedIn) {
                            sessionRepository.clear()
                        }
                        transitionToSignedOutFromRestoring()
                    }
                }
                is AuthorizeOutcome.Granted -> handleVerifiedGrant(outcome, attempt, rememberedEmail)
            }
        }
    }

    /** Moves a Restoring app to the ordinary sign-in screen (no error copy — the reader never asked). */
    private fun transitionToSignedOutFromRestoring() {
        if (_snapshot.value.state is SessionState.Restoring) {
            _snapshot.update { it.copy(state = SessionState.SignedOut, auth = SignInUiState()) }
        }
    }

    fun enterDemo() {
        // An explicit user action: it supersedes any authorization attempt, including a
        // background restore. The consent-launch bookkeeping is deliberately untouched —
        // Google's open consent screen can still deliver a result, which the keyed protocol
        // then discards because its key no longer belongs to the owning attempt.
        authOwnerEpoch++
        invalidateMailSession()
        _snapshot.update {
            it.copy(
                state = SessionState.Demo,
                auth = SignInUiState(),
                reconnect = ReconnectUiState(),
            )
        }
    }

    fun signInWithGoogle() {
        // One synchronous guard: only while signed out or still restoring (an explicit
        // sign-in supersedes a background restore), and only one authorize in flight. An
        // explicit retry with an abandoned consent outstanding supersedes it (Codex HIGH 2).
        val current = _snapshot.value
        val mayStartFromState = current.state is SessionState.SignedOut ||
            current.state is SessionState.Restoring
        if (!mayStartFromState || current.auth.isLoading) {
            return
        }
        // Explicit user action: supersede background restoration and claim ownership before
        // any suspension (Codex HIGH 2). A fresh explicit sign-in has no continuity to
        // protect — the reader is free to choose the account.
        authOwnerEpoch++
        val attempt = AuthAttempt(
            ownerEpoch = authOwnerEpoch,
            sessionEpoch = sessionEpoch,
            isReconnect = false,
            expectedEmail = null,
        )
        outstandingAttempt = attempt
        _snapshot.update { it.copy(auth = SignInUiState(isLoading = true)) }
        viewModelScope.launch {
            // Unpinned on purpose: the reader is establishing identity and must be free to
            // choose the account (the attempt's expectedEmail is null for the same reason).
            val outcome = authManager.authorize(GmailMailRepository.REQUIRED_SCOPES, accountEmail = null)
            dispatchAuthorizationOutcome(outcome, attempt)
        }
    }

    /**
     * The "Connect again" tap. Runs the pinned silent authorize for the signed-in session's
     * verified account; Google's consent screen is only ever launched as a consequence of
     * this explicit tap. Duplicate taps — including taps while verification or persistence
     * is still running — are ignored.
     */
    fun connectAgain() {
        val current = _snapshot.value
        // Strictly an established session: during Restoring the restore owns authorization
        // and the reader sees neutral checking copy (no Connect again button), so a
        // reconnect while Restoring can only be a programming error and is rejected.
        val mayConnect = current.state is SessionState.SignedIn &&
            !current.reconnect.isConnecting
        if (!mayConnect) return
        val sessionEmail = (current.state as SessionState.SignedIn).email
        authOwnerEpoch++
        val attempt = AuthAttempt(
            ownerEpoch = authOwnerEpoch,
            sessionEpoch = sessionEpoch,
            isReconnect = true,
            expectedEmail = sessionEmail,
        )
        outstandingAttempt = attempt
        // Keep the exact original ticket and session: a reconnect attempt must never
        // invalidate the existing mail session merely because it started.
        _snapshot.update {
            it.copy(reconnect = ReconnectUiState(isNeeded = true, isConnecting = true))
        }
        viewModelScope.launch {
            // Pinned explicitly to the signed-in session's verified account: it must never
            // target the device's default account (Codex HIGH 3).
            val outcome = authManager.authorize(GmailMailRepository.REQUIRED_SCOPES, sessionEmail)
            dispatchAuthorizationOutcome(outcome, attempt)
        }
    }

    private suspend fun dispatchAuthorizationOutcome(outcome: AuthorizeOutcome, attempt: AuthAttempt) {
        // Ownership recheck after the authorize suspension: the reader may have signed out,
        // entered the demo, or started a newer attempt while the authorize ran.
        if (attempt.ownerEpoch != authOwnerEpoch) return
        when (outcome) {
            is AuthorizeOutcome.Granted -> {
                // A reconnect grant never goes through the fresh-session publication path:
                // it is verified against the existing session and preserves the exact
                // original ticket (Codex HIGH 2 — same-account reconnect continuity).
                if (attempt.isReconnect) finishReconnect(outcome, attempt)
                else handleVerifiedGrant(outcome, attempt, attempt.expectedEmail)
            }
            is AuthorizeOutcome.ResolutionRequired -> {
                // Issue the consent key atomically with the pending intent: the navigation
                // layer then registers and launches under this exact key.
                val consentKey = newConsentKey()
                attempt.consentKey = consentKey
                outstandingAttempt = attempt
                _snapshot.update {
                    it.copy(
                        auth = it.auth.copy(
                            isLoading = false,
                            pendingResolution = outcome.pendingIntent,
                            pendingConsentKey = consentKey,
                        ),
                        reconnect = if (attempt.isReconnect) {
                            it.reconnect.copy(isNeeded = true)
                        } else {
                            it.reconnect
                        },
                    )
                }
            }
            is AuthorizeOutcome.Failed -> {
                // A failed authorize never launched a consent, so no callback can belong to
                // this attempt — end it here.
                outstandingAttempt = null
                _snapshot.update {
                    if (attempt.isReconnect) {
                        it.copy(
                            reconnect = it.reconnect.copy(
                                isNeeded = true,
                                isConnecting = false,
                                message = RECONNECT_FAILED_MESSAGE,
                            ),
                        )
                    } else {
                        it.copy(auth = it.auth.copy(isLoading = false, errorMessage = outcome.message))
                    }
                }
            }
        }
    }

    /**
     * Call when a signed-in session's Gmail call reported that Google requires the user's own
     * confirmation ([com.granify.app.data.MailAuthReason.RESOLUTION_REQUIRED]). Idempotent: a
     * burst of failures only ever shows one card, and nothing is launched by it.
     */
    fun onReauthNeeded() {
        val current = _snapshot.value
        val mayShowCard = current.state is SessionState.SignedIn &&
            !current.reconnect.isConnecting &&
            outstandingAttempt?.consentKey == null
        if (mayShowCard) {
            _snapshot.update { it.copy(reconnect = it.reconnect.copy(isNeeded = true)) }
        }
    }

    /**
     * Re-read current authorization ownership and consume the launch edge. The navigation
     * layer calls this before registering and launching; a false return means the key is
     * stale (superseded) or the edge was already consumed (a rotation re-run) and the caller
     * must not launch. Rotation re-registration of a legitimately retained key is separate —
     * see [isRetainedConsentKey].
     */
    fun claimConsentLaunch(key: String): Boolean {
        val attempt = outstandingAttempt ?: return false
        if (attempt.consentKey != key) return false
        if (key in launchedConsentKeys) return false
        launchedConsentKeys += key
        return true
    }

    /**
     * True when the key still belongs to the current outstanding attempt, so the navigation
     * layer may re-register its callback after a rotation (saved results are re-delivered
     * synchronously during that registration, and the captured key rejects stale ones).
     */
    fun isRetainedConsentKey(key: String): Boolean {
        val attempt = outstandingAttempt ?: return false
        return attempt.consentKey == key && key in launchedConsentKeys
    }

    /**
     * The consent callback, keyed. A result is only ever accepted for the attempt and key
     * that launched it; a cancelled or otherwise unsuccessful result never authenticates.
     */
    fun onConsentResult(key: String, resultCode: Int, data: Intent?) {
        val attempt = outstandingAttempt ?: return
        if (attempt.consentKey != key) return
        // The launch edge is consumed; retire the key bookkeeping.
        launchedConsentKeys.remove(key)
        if (resultCode != Activity.RESULT_OK) {
            // A cancelled or otherwise unsuccessful consent screen: the session stays
            // exactly as it was, the card offers an explicit retry, and nothing is launched
            // automatically.
            attempt.consentKey = null
            outstandingAttempt = if (attempt.isReconnect) attempt else null
            _snapshot.update {
                if (attempt.isReconnect) {
                    it.copy(
                        auth = it.auth.copy(pendingResolution = null, pendingConsentKey = null),
                        reconnect = it.reconnect.copy(isNeeded = true, message = RECONNECT_FAILED_MESSAGE),
                    )
                } else {
                    it.copy(
                        auth = it.auth.copy(
                            isLoading = false,
                            pendingResolution = null,
                            pendingConsentKey = null,
                            errorMessage = CONSENT_CANCELLED_MESSAGE,
                        ),
                    )
                }
            }
            return
        }
        viewModelScope.launch {
            val outcome = authManager.resolveAuthorizationResult(data)
            dispatchAuthorizationOutcome(outcome, attempt)
        }
    }

    /** Launch failure (SendIntentException): retire the consent and offer an explicit retry. */
    fun onConsentLaunchFailed(key: String) {
        val attempt = outstandingAttempt ?: return
        if (attempt.consentKey != key) return
        attempt.consentKey = null
        outstandingAttempt = if (attempt.isReconnect) attempt else null
        launchedConsentKeys.remove(key)
        _snapshot.update {
            if (attempt.isReconnect) {
                it.copy(
                    auth = it.auth.copy(pendingResolution = null, pendingConsentKey = null),
                    reconnect = it.reconnect.copy(isNeeded = true, message = RECONNECT_FAILED_MESSAGE),
                )
            } else {
                it.copy(
                    auth = it.auth.copy(
                        isLoading = false,
                        pendingResolution = null,
                        pendingConsentKey = null,
                        errorMessage = CONSENT_CANCELLED_MESSAGE,
                    ),
                )
            }
        }
    }

    /**
     * A grant is only usable once it is verified to belong to a real, nonblank account
     * identity — and, when the attempt protects continuity (silent restore or reconnect), to
     * the same identity as before. Verification re-checks authorization ownership after
     * every suspension; only the current authorization owner may persist identity or publish
     * a session (Codex HIGH 1/2).
     */
    private suspend fun handleVerifiedGrant(
        outcome: AuthorizeOutcome.Granted,
        attempt: AuthAttempt,
        expectedEmail: String?,
    ) {
        val verifiedEmail = verifiedProfileEmail(outcome.accessToken)
        if (attempt.ownerEpoch != authOwnerEpoch) return
        sessionMutationMutex.withLock {
            if (attempt.ownerEpoch != authOwnerEpoch) return
            if (attempt.sessionEpoch != sessionEpoch) return
            val identityMismatch = expectedEmail != null && verifiedEmail != expectedEmail
            if (verifiedEmail == null || identityMismatch) {
                sessionRepository.clear()
                outstandingAttempt = null
                // A failed identity verification ends any startup restoration: the reader
                // sees the ordinary sign-in screen with the plain-language explanation.
                _snapshot.update {
                    val message = when {
                        verifiedEmail == null && expectedEmail != null -> UNVERIFIED_ACCOUNT_MESSAGE
                        verifiedEmail == null -> UNVERIFIED_SIGNIN_MESSAGE
                        expectedEmail != null -> SILENT_ACCOUNT_CHANGED_MESSAGE
                        else -> UNVERIFIED_SIGNIN_MESSAGE
                    }
                    it.copy(
                        state = if (it.state is SessionState.Restoring) SessionState.SignedOut else it.state,
                        auth = it.auth.copy(isLoading = false, errorMessage = message),
                    )
                }
                return
            }
            // recordSignedIn suspends inside the lock; re-validate ownership after the write
            // and re-clear what a stale write landed, so it cannot resurrect a signed-out or
            // replaced session (Codex HIGH 2).
            sessionRepository.recordSignedIn(verifiedEmail)
            if (attempt.ownerEpoch != authOwnerEpoch || attempt.sessionEpoch != sessionEpoch) {
                sessionRepository.clear()
                return
            }
            outstandingAttempt = null
            // A verified session transition: bump the epoch and issue the ticket atomically
            // with the session itself (Codex HIGH 3). Same-account reconnection never gets
            // here — it keeps the original ticket instead.
            sessionEpoch++
            _snapshot.update {
                it.copy(
                    state = SessionState.SignedIn(verifiedEmail),
                    ticket = MailSessionTicket(
                        accountEmail = verifiedEmail,
                        sessionEpoch = sessionEpoch,
                        isSessionEpochCurrent = ::isSessionEpochCurrent,
                    ),
                    auth = SignInUiState(),
                    reconnect = if (attempt.isReconnect) ReconnectUiState() else it.reconnect,
                )
            }
        }
    }

    /**
     * The account behind [accessToken], or null when it could not be verified — including a
     * blank or malformed profile address, which is treated exactly like a failed lookup.
     */
    private suspend fun verifiedProfileEmail(accessToken: String): String? {
        val outcome = runCatching {
            gmailMailRepository.fetchAccountEmail(accessToken).trim().takeIf { it.isNotBlank() }
        }
        // Cancellation must keep propagating (ViewModel teardown, navigation) — never be
        // flattened into "could not verify".
        outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        return outcome.getOrNull()
    }

    /**
     * A reconnect grant only becomes usable after it is verified to belong to the same
     * account that was already signed in — verified again after the lookup suspension, and
     * only while the attempt still owns authorization and the session epoch. Anything else
     * ends the session instead: fail closed (docs/DECISIONS.md, "Google needs to reconnect").
     * On success the exact original ticket, session identity, inbox and selected message are
     * preserved — the reconnect never invalidates or re-issues them.
     */
    private suspend fun finishReconnect(outcome: AuthorizeOutcome.Granted, attempt: AuthAttempt) {
        // Capture the signed-in state BEFORE the verification suspension: it is the session
        // this reconnect is verifying continuity for.
        val stateBeforeVerification = _snapshot.value.state as? SessionState.SignedIn
            ?: return // the reconnect is only meaningful for an established session
        val verifiedEmail = verifiedProfileEmail(outcome.accessToken)
        if (attempt.ownerEpoch != authOwnerEpoch) return
        if (attempt.sessionEpoch != sessionEpoch) return
        // The reconnect verifies continuity against the account that owns the session.
        val identityMismatch = attempt.expectedEmail != null && verifiedEmail != attempt.expectedEmail
        val sessionNow = _snapshot.value.state as? SessionState.SignedIn
        if (
            stateBeforeVerification.email != null &&
            verifiedEmail != null &&
            !identityMismatch &&
            sessionNow == stateBeforeVerification
        ) {
            // Same account, confirmed again at publish time. The card clears; the reader
            // re-taps whatever Gmail action they were on — interrupted actions, including
            // Done reading and Move to Trash, are never replayed automatically. The original
            // ticket is preserved as the exact same object.
            outstandingAttempt = null
            _snapshot.update { it.copy(reconnect = ReconnectUiState()) }
            return
        }
        // Fail closed: end the session, pop the mail screen (sessionEndedEvents), explain in
        // plain language, and clear the remembered identity — the next cold start starts
        // from the explicit sign-in screen, which re-verifies everything fail-closed. The
        // clear is skipped if a newer session has already been established while this
        // coroutine waited.
        invalidateMailSession()
        _snapshot.update {
            it.copy(
                state = SessionState.SignedOut,
                auth = SignInUiState(
                    errorMessage = if (verifiedEmail != null) DIFFERENT_ACCOUNT_MESSAGE else UNVERIFIED_ACCOUNT_MESSAGE,
                ),
                reconnect = ReconnectUiState(),
            )
        }
        sessionMutationMutex.withLock {
            if (_snapshot.value.state is SessionState.SignedIn) return@withLock
            sessionRepository.clear()
        }
        _sessionEndedEvents.trySend(Unit)
    }

    fun signOut() {
        // Synchronous first: the caller navigates immediately after this returns. An
        // explicit user action — it supersedes any authorization attempt, including a
        // background restore, and ends the mail session before anything observes the state.
        authOwnerEpoch++
        invalidateMailSession()
        _snapshot.update {
            it.copy(state = SessionState.SignedOut, auth = SignInUiState(), reconnect = ReconnectUiState())
        }
        viewModelScope.launch {
            sessionMutationMutex.withLock {
                // Re-check under the lock: a newer session may have been established while
                // this clear waited — a stale sign-out must never wipe its identity.
                if (_snapshot.value.state is SessionState.SignedIn) return@withLock
                sessionRepository.clear()
            }
        }
    }

    private fun invalidateMailSession() {
        sessionEpoch++
        _snapshot.update { it.copy(ticket = null) }
        outstandingAttempt = null
        // The consent-launch bookkeeping is deliberately untouched: Google's open consent
        // screen can still deliver a result, which the keyed protocol then discards because
        // its key no longer belongs to the owning attempt.
    }

    /**
     * Test seam mirroring the keyed consent protocol: JVM tests cannot construct a real
     * PendingIntent or drive the Compose launcher, so this issues a consent key for the
     * current outstanding attempt — synthesizing the reconnect attempt exactly as the
     * ResolutionRequired branch would have — and [onConsentResolvedForTesting] delivers its
     * outcome exactly as the keyed launcher callback would (RESULT_OK assumed).
     */
    internal fun issueConsentForTesting(key: String) {
        val attempt = outstandingAttempt ?: AuthAttempt(
            ownerEpoch = authOwnerEpoch,
            sessionEpoch = sessionEpoch,
            isReconnect = _snapshot.value.state is SessionState.SignedIn,
            expectedEmail = null,
        ).also { outstandingAttempt = it }
        attempt.consentKey = key
        _snapshot.update { it.copy(auth = it.auth.copy(pendingConsentKey = key)) }
    }

    /**
     * Test seam: delivers a pre-resolved outcome as if the keyed launcher callback had
     * returned RESULT_OK with a result that resolves to it. The same ownership and key
     * checks as [onConsentResult] apply.
     */
    internal fun onConsentResolvedForTesting(key: String, outcome: AuthorizeOutcome) {
        val attempt = outstandingAttempt ?: return
        if (attempt.consentKey != key) return
        launchedConsentKeys.remove(key)
        viewModelScope.launch {
            dispatchAuthorizationOutcome(outcome, attempt)
        }
    }

    companion object {
        private const val RECONNECT_FAILED_MESSAGE =
            "We could not reconnect to Google. Tap Connect again whenever you're ready to try again."
        private const val CONSENT_CANCELLED_MESSAGE =
            "You closed the Google sign-in screen before finishing. " +
                "Tap Continue with Google whenever you're ready to try again."
        private const val UNVERIFIED_SIGNIN_MESSAGE =
            "Oumatjie could not confirm which Google account signed in, so it did not finish " +
                "signing you in. Please try again."
        private const val SILENT_ACCOUNT_CHANGED_MESSAGE =
            "Google would connect a different account than last time, so Oumatjie did not sign you in. " +
                "Tap Continue with Google to choose your account."
        private const val DIFFERENT_ACCOUNT_MESSAGE =
            "Google reconnected with a different account, so Oumatjie signed you out to stay safe. " +
                "Tap Continue with Google to sign in with the account you want."
        private const val UNVERIFIED_ACCOUNT_MESSAGE =
            "Oumatjie could not confirm which Google account reconnected, so it signed you out to stay safe. " +
                "Tap Continue with Google to sign in again."

        fun factory(
            authManager: AuthManager,
            gmailMailRepository: GmailMailRepository,
            sessionRepository: SessionRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SessionViewModel(authManager, gmailMailRepository, sessionRepository) as T
        }
    }
}
