package com.granify.app.auth

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.granify.app.sharing.FailureReason
import com.granify.app.sharing.Trouble
import com.granify.app.util.logSwallowed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/**
 * Requests Gmail scopes through Google Play services' Authorization API. This identifies the
 * app by its package name and signing certificate (see docs/SETUP.md), so no client ID or
 * secret is embedded here.
 *
 * [AuthorizeOutcome] is meant to be a total description of how this can end — callers should
 * never need to catch an exception from these two methods — so failures broader than the
 * documented [ApiException] (Play services missing/outdated, etc.) are still turned into
 * [AuthorizeOutcome.Failed] rather than left to crash the caller.
 */
class GoogleAuthManager(private val authorizationClient: AuthorizationClient) : AuthManager {
    constructor(context: Context) : this(Identity.getAuthorizationClient(context.applicationContext))

    override suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(scopes.map { Scope(it) })
            .apply {
                // When the caller names a verified session account, restrict this one
                // request to it — silent or interactive — so another account's mail can
                // never be authorized for that session. Null means the
                // reader is establishing identity (initial sign-in) and must stay free to
                // choose the account. Deliberately never setPrompt(SELECT_ACCOUNT)
                // alongside a pinned account: Google documents it as overriding the pin.
                accountEmail?.let { email -> setAccount(Account(email, GOOGLE_ACCOUNT_TYPE)) }
            }
            .build()
        return try {
            toOutcome(authorizationClient.authorize(request).await())
        } catch (e: CancellationException) {
            // Play services can cancel its own task. Only our own cancellation may pass silently.
            coroutineContext.ensureActive()
            failed(e)
        } catch (e: Exception) {
            failed(e)
        }
    }

    override suspend fun discardToken(accessToken: String) {
        try {
            val request = ClearTokenRequest.builder().setToken(accessToken).build()
            withTimeoutOrNull(DISCARD_TIMEOUT_MILLIS) { authorizationClient.clearToken(request).await() }
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            logSwallowed(LOG_TAG, "could not discard a refused token", e)
        }
    }

    override fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome = try {
        toOutcome(authorizationClient.getAuthorizationResultFromIntent(data))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed(e)
    }

    private fun toOutcome(result: AuthorizationResult): AuthorizeOutcome {
        val pendingIntent = result.pendingIntent
        if (result.hasResolution() && pendingIntent != null) {
            return AuthorizeOutcome.ResolutionRequired(pendingIntent)
        }
        val token = result.accessToken
        return if (token != null) {
            AuthorizeOutcome.Granted(token)
        } else {
            AuthorizeOutcome.Failed("Google did not grant access to your mail.")
        }
    }

    private fun failed(e: Exception): AuthorizeOutcome {
        val status = (e as? ApiException)?.statusCode
        return AuthorizeOutcome.Failed(
            describe(e),
            isTemporary = !isDefinitiveAuthFailure(status),
            trouble = playServicesTrouble(status),
        )
    }

    // Never surfaces e.message: ApiException's messages are things like
    // "16: [16] Cancelled by user." — accurate for a developer, not for this audience.
    private fun describe(e: Exception): String {
        if (e is ApiException && e.statusCode == CommonStatusCodes.CANCELED) {
            return SIGN_IN_UNFINISHED_MESSAGE
        }
        return "Google could not be reached just now. Please try again."
    }

    private companion object {
        const val LOG_TAG = "GoogleAuthManager"
        const val DISCARD_TIMEOUT_MILLIS = 5_000L

        /** The account type Google accounts are registered under on Android. */
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
    }
}

/** [status] is Play services' own number. A few of them only mean there is no connection. */
internal fun playServicesTrouble(status: Int?): Trouble = when (status) {
    CommonStatusCodes.NETWORK_ERROR -> Trouble(FailureReason.OFFLINE)
    CommonStatusCodes.TIMEOUT -> Trouble(FailureReason.TIMEOUT)
    else -> Trouble(FailureReason.PLAY_SERVICES, status?.takeIf { it in PLAY_SERVICES_STATUSES })
}

private val PLAY_SERVICES_STATUSES = 1..99

/**
 * True only for the statuses that say this account or app registration will not work by waiting.
 * Everything else, including failures without a status, counts as temporary: wrongly forgetting the
 * account costs the reader a full sign-in, while wrongly keeping it costs one more "Try again".
 */
internal fun isDefinitiveAuthFailure(statusCode: Int?): Boolean = when (statusCode) {
    CommonStatusCodes.SIGN_IN_REQUIRED,
    CommonStatusCodes.INVALID_ACCOUNT,
    CommonStatusCodes.DEVELOPER_ERROR,
    -> true
    else -> false
}
