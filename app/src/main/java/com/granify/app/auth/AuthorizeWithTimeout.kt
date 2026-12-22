package com.granify.app.auth

import kotlinx.coroutines.withTimeoutOrNull

/** How long one question to Google may take before the reader is offered another try. */
internal const val GOOGLE_TIMEOUT_MILLIS = 30_000L

/** [AuthManager.authorize], but Play services never answering counts as a temporary failure. */
internal suspend fun AuthManager.authorizeWithTimeout(scopes: List<String>, accountEmail: String?): AuthorizeOutcome =
    withTimeoutOrNull(GOOGLE_TIMEOUT_MILLIS) { authorize(scopes, accountEmail) }
        ?: AuthorizeOutcome.Failed("Google took too long to answer. Please try again.", isTemporary = true)
