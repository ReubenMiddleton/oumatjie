package com.granify.app.auth

import android.app.PendingIntent
import android.content.Intent
import com.granify.app.sharing.Trouble

/**
 * Requests Gmail access on the user's behalf. Implementations must never see or store the
 * user's Google password (see docs/PRODUCT_PRINCIPLES.md, "Privacy rules").
 */
interface AuthManager {
    /**
     * Requests the given scopes.
     *
     * [accountEmail] pins this one request to a specific device Google account: session-
     * scoped Gmail work always names the verified account it belongs to, so authorization
     * can never silently fall back to the device's default account. Pass
     * null only where there is deliberately no session yet — establishing identity during
     * initial sign-in — where the reader must be free to choose an account.
     *
     * May succeed silently if the scopes were already granted for that account. Never
     * combine the pin with `AuthorizationRequest.Prompt.SELECT_ACCOUNT` — Google documents
     * it as overriding the pinned account.
     */
    suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome

    /**
     * Drops a token Gmail refused, so the next [authorize] cannot return the same one from Play
     * services' cache. Best effort: never throws, apart from cancellation.
     */
    suspend fun discardToken(accessToken: String)

    /** Finishes an [AuthorizeOutcome.ResolutionRequired] flow after the user responds. */
    fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome
}

sealed interface AuthorizeOutcome {
    data class Granted(val accessToken: String) : AuthorizeOutcome

    /** The user must approve access; launch [pendingIntent] and resolve the result. */
    data class ResolutionRequired(val pendingIntent: PendingIntent) : AuthorizeOutcome

    /**
     * [isTemporary] is true when trying again later may work without the reader changing anything
     * (no connection, Play services busy), so the remembered account must be kept.
     */
    data class Failed(val message: String, val isTemporary: Boolean = false, val trouble: Trouble = Trouble.Unknown) :
        AuthorizeOutcome
}
