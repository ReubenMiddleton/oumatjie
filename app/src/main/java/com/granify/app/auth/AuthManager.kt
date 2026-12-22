package com.granify.app.auth

import android.app.PendingIntent
import android.content.Intent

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
     * can never silently fall back to the device's default account (Codex HIGH 3). Pass
     * null only where there is deliberately no session yet — establishing identity during
     * initial sign-in — where the reader must be free to choose an account.
     *
     * May succeed silently if the scopes were already granted for that account. Never
     * combine the pin with `AuthorizationRequest.Prompt.SELECT_ACCOUNT` — Google documents
     * it as overriding the pinned account.
     */
    suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome

    /** Finishes an [AuthorizeOutcome.ResolutionRequired] flow after the user responds. */
    fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome
}

sealed interface AuthorizeOutcome {
    data class Granted(val accessToken: String) : AuthorizeOutcome

    /** The user must approve access; launch [pendingIntent] and resolve the result. */
    data class ResolutionRequired(val pendingIntent: PendingIntent) : AuthorizeOutcome

    data class Failed(val message: String) : AuthorizeOutcome
}
