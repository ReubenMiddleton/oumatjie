package com.granify.app.session

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class AuthPurpose { Restore, SignIn, Reconnect }

/** One authorization attempt. [expectedEmail] is the account it must match, if any. */
internal data class AuthAttempt(
    val ownerEpoch: Int,
    val purpose: AuthPurpose,
    val expectedEmail: String? = null,
    /** True once a stale token was discarded and Google is being asked again. */
    val isRetry: Boolean = false,
)

/**
 * The single owner of session identity: which attempt may drive authorization, which mail
 * session is current, and what is remembered on disk.
 *
 * - The *owner epoch* changes whenever the right to authorize moves: a new attempt starts, or the
 *   session ends. Work that suspends re-checks [owns] afterwards and stops if it lost ownership.
 * - The *session epoch* changes when a verified session starts or ends. [MailSessionTicket]s are
 *   issued for one session epoch, so a ticket from an ended or replaced session is never current
 *   again, even for the same account.
 *
 * Main-thread confined, except that tickets may be checked from any thread. Persistence is
 * serialized under a mutex so sign-out and sign-in cannot interleave inside DataStore writes.
 */
internal class SessionLedger(private val repository: SessionRepository, private val onMailSessionEnded: () -> Unit) {
    private val _snapshot = MutableStateFlow(SessionSnapshot())
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    private val persistence = Mutex()
    private var ownerEpoch = 0

    @Volatile
    private var sessionEpoch = 0

    /** Claims authorization for a new attempt, superseding whichever attempt had it. */
    fun claim(purpose: AuthPurpose, expectedEmail: String? = null): AuthAttempt {
        ownerEpoch++
        return AuthAttempt(ownerEpoch, purpose, expectedEmail)
    }

    fun owns(attempt: AuthAttempt): Boolean = attempt.ownerEpoch == ownerEpoch

    fun update(transform: (SessionSnapshot) -> SessionSnapshot) = _snapshot.update(transform)

    /**
     * Ends any mail session and any attempt in flight, and moves to [next]. Synchronous, so the
     * old ticket is already dead before anything can observe the new state.
     */
    fun end(next: SessionState, errorMessage: String? = null) {
        ownerEpoch++
        sessionEpoch++
        _snapshot.value = SessionSnapshot(state = next, auth = SignInUiState(errorMessage = errorMessage))
        onMailSessionEnded()
    }

    /**
     * Forgets the remembered account, unless a newer session was established meanwhile. Not
     * cancellable: closing the app right after signing out must not leave the account remembered.
     */
    suspend fun forget() = withContext(NonCancellable) {
        persistence.withLock {
            if (_snapshot.value.state !is SessionState.SignedIn) repository.clear()
        }
    }

    /** Persists a verified account and publishes its session, if [attempt] still owns the right to. */
    suspend fun establish(attempt: AuthAttempt, verifiedEmail: String) = persistence.withLock {
        if (owns(attempt) && remember(attempt, verifiedEmail)) {
            val epoch = ++sessionEpoch
            _snapshot.value = SessionSnapshot(
                state = SessionState.SignedIn(verifiedEmail),
                ticket = MailSessionTicket(verifiedEmail, epoch) { it == sessionEpoch },
            )
        }
    }

    /**
     * Returns false when ownership was lost during the write. The previous identity is put back in
     * that case, so an abandoned sign-in neither replaces nor erases the remembered account.
     */
    private suspend fun remember(attempt: AuthAttempt, verifiedEmail: String): Boolean {
        // A restored session was verified against what is already stored: nothing to write.
        if (attempt.purpose == AuthPurpose.Restore) return true
        val previous = repository.rememberedAccountEmail()
        repository.recordSignedIn(verifiedEmail)
        val stillOwned = owns(attempt)
        if (!stillOwned) {
            if (previous == null) repository.clear() else repository.recordSignedIn(previous)
        }
        return stillOwned
    }
}
