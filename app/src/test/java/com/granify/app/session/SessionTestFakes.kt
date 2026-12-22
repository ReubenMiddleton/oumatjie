package com.granify.app.session

import android.content.Intent
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.gmail.GmailApiService
import com.granify.app.data.gmail.GmailAttachmentData
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.data.gmail.GmailMessage
import com.granify.app.data.gmail.GmailMessageListResponse
import com.granify.app.data.gmail.GmailModifyRequest
import com.granify.app.data.gmail.GmailProfile
import com.granify.app.fakePendingIntent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

internal fun httpFailure(status: Int) = HttpException(Response.error<Unit>(status, "".toResponseBody()))

internal fun SessionViewModel.consentKey(): String = checkNotNull(snapshot.value.auth.pendingConsentKey)

/** Taps "Connect again" while Google needs the reader, and returns the consent key. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.openReconnect(viewModel: SessionViewModel, authManager: FakeAuthManager): String {
    viewModel.onReauthNeeded(viewModel.snapshot.value.ticket)
    authManager.outcome = AuthorizeOutcome.ResolutionRequired(fakePendingIntent())
    viewModel.connectAgain()
    advanceUntilIdle()
    assertTrue(viewModel.snapshot.value.reconnect.isConnecting)
    return viewModel.consentKey()
}

internal fun sessionViewModel(
    authManager: AuthManager,
    api: FakeGmailApiService = FakeGmailApiService(),
    sessionRepository: SessionRepository = FakeSessionRepository(),
    hasSignedInBefore: Boolean? = null,
): SessionViewModel {
    val repo = if (hasSignedInBefore != null) FakeSessionRepository(hasSignedInBefore) else sessionRepository
    val gmailMailRepository = GmailMailRepository(api, authManager)
    return SessionViewModel(authManager, gmailMailRepository, repo)
}

internal class FakeAuthManager(var outcome: AuthorizeOutcome) : AuthManager {
    var authorizeCallCount = 0
        private set

    /** The account each authorize() was asked for, in order. */
    val authorizedAccounts = mutableListOf<String?>()

    /** The account the most recent authorize() was pinned to, for concise assertions. */
    val lastAuthorizedAccount: String?
        get() = authorizedAccounts.lastOrNull()

    /** When set, an authorize() in flight suspends on this — completes when the test says. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome {
        authorizeCallCount++
        authorizedAccounts += accountEmail
        gate?.await()
        return outcome
    }

    val discardedTokens = mutableListOf<String>()

    /** Runs when a token is discarded, so a test can change Google's next answer. */
    var onDiscard: () -> Unit = {}

    override suspend fun discardToken(accessToken: String) {
        discardedTokens += accessToken
        onDiscard()
    }

    /** What Google's consent screen returns once approved. */
    var consentOutcome: AuthorizeOutcome? = null
    var resolveCallCount = 0
        private set

    override fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome {
        resolveCallCount++
        return checkNotNull(consentOutcome)
    }
}

internal class FakeSessionRepository(initiallySignedIn: Boolean = false) : SessionRepository {
    private var signedIn = initiallySignedIn
    private var accountEmail: String? = null
    var recordSignedInCalls = 0
        private set

    init {
        // A remembered session implies a remembered identity unless the test says
        // otherwise (e.g. the legacy flag-without-identity case).
        if (signedIn && accountEmail == null) accountEmail = "demo@example.test"
    }

    /** When set, recordSignedIn suspends on it — completes when the test says. */
    var recordGate: CompletableDeferred<Unit>? = null

    /** When set, the first persistence read (startup restore) suspends on it. */
    var readGate: CompletableDeferred<Unit>? = null

    override suspend fun hasSignedInBefore(): Boolean = signedIn

    override suspend fun rememberedAccountEmail(): String? {
        readGate?.await()
        readGate = null
        return accountEmail?.takeIf { it.isNotBlank() }
    }

    override suspend fun recordSignedIn(accountEmail: String) {
        recordGate?.await()
        recordSignedInCalls++
        signedIn = true
        this.accountEmail = accountEmail
    }

    override suspend fun clear() {
        signedIn = false
        accountEmail = null
    }
}

internal class FakeGmailApiService(
    /** The profile's email address; null makes the call fail with [profileFailure]. */
    var profileEmail: String? = "demo@example.test",
    /** When set, getProfile suspends on it — completes when the test says. */
    var profileGate: CompletableDeferred<Unit>? = null,
    var profileFailure: Exception = IOException("no connection"),
) : GmailApiService {
    override suspend fun getProfile(token: String): GmailProfile {
        profileGate?.await()
        val email = profileEmail ?: throw profileFailure
        return GmailProfile(emailAddress = email)
    }

    override suspend fun listMessages(token: String, labelIds: String, maxResults: Int) = GmailMessageListResponse()

    override suspend fun getMessage(token: String, id: String, format: String): GmailMessage =
        throw UnsupportedOperationException("Not used by these tests")

    override suspend fun getAttachment(token: String, messageId: String, attachmentId: String) =
        GmailAttachmentData(attachmentId = attachmentId, size = 0, data = null)

    override suspend fun modifyMessage(token: String, id: String, request: GmailModifyRequest): GmailMessage =
        throw UnsupportedOperationException("Not used by these tests")

    override suspend fun trashMessage(token: String, id: String): GmailMessage =
        throw UnsupportedOperationException("Not used by these tests")
}
