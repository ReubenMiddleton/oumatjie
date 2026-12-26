package com.granify.app.auth

import com.granify.app.sharing.FailureReason
import com.granify.app.sharing.Trouble
import kotlinx.coroutines.withTimeoutOrNull

/** How long one question to Google may take before the reader is offered another try. */
internal const val GOOGLE_TIMEOUT_MILLIS = 30_000L

/** Google's screen closes the same way offline as when the reader cancels it, so this fits both. */
internal const val SIGN_IN_UNFINISHED_MESSAGE =
    "Signing in with Google was not finished. " +
        "Check your internet connection, then tap Continue with Google when you're ready to try again."

/** [AuthManager.authorize], but Play services never answering counts as a temporary failure. */
internal suspend fun AuthManager.authorizeWithTimeout(scopes: List<String>, accountEmail: String?): AuthorizeOutcome =
    withTimeoutOrNull(GOOGLE_TIMEOUT_MILLIS) { authorize(scopes, accountEmail) }
        ?: AuthorizeOutcome.Failed(
            "Google took too long to answer. Please try again.",
            isTemporary = true,
            trouble = Trouble(FailureReason.TIMEOUT),
        )
