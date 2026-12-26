package com.granify.app.session

import com.granify.app.auth.AuthManager
import com.granify.app.auth.GOOGLE_TIMEOUT_MILLIS
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.sharing.FailureReason
import com.granify.app.sharing.Trouble
import com.granify.app.sharing.troubleOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException

internal sealed interface AccountCheck {
    data class Known(val email: String) : AccountCheck

    /** Google answered, but not with a usable address. */
    data object Unusable : AccountCheck

    /** Google no longer accepts this token. It was discarded, so asking again gives a fresh answer. */
    data object TokenRejected : AccountCheck

    /** No answer: the connection dropped, or Google is having trouble. */
    data class Unreachable(val trouble: Trouble) : AccountCheck
}

/** Finds out which account a newly granted token really belongs to. */
internal class AccountLookup(private val authManager: AuthManager, private val gmail: GmailMailRepository) {
    suspend fun check(accessToken: String): AccountCheck {
        val lookup = runCatching {
            withTimeoutOrNull(GOOGLE_TIMEOUT_MILLIS) { gmail.fetchAccountEmail(accessToken).trim() }
        }
        val failure = lookup.exceptionOrNull()
        if (failure is CancellationException) throw failure
        val email = lookup.getOrNull()
        val result = when {
            failure != null -> classify(failure)
            email == null -> AccountCheck.Unreachable(Trouble(FailureReason.TIMEOUT))
            email.isEmpty() -> AccountCheck.Unusable
            else -> AccountCheck.Known(email)
        }
        if (result == AccountCheck.TokenRejected) authManager.discardToken(accessToken)
        return result
    }

    /**
     * Only a refused token is certain. Gmail also answers 403 and 429 when it is merely busy, so
     * anything else is "no answer", which never forgets the account.
     */
    private fun classify(failure: Throwable): AccountCheck {
        val isRefusedToken = failure is HttpException && failure.code() == HTTP_UNAUTHORIZED
        return if (isRefusedToken) AccountCheck.TokenRejected else AccountCheck.Unreachable(troubleOf(failure))
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
    }
}
