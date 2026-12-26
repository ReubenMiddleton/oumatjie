package com.granify.app.data.gmail

import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.auth.GmailScopes
import com.granify.app.auth.authorizeWithTimeout
import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.data.MailSummary
import com.granify.app.session.MailSessionTicket
import com.granify.app.util.logSwallowed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import retrofit2.HttpException

/**
 * Reads and updates Gmail through the real REST API.
 *
 * Every operation carries its session's [MailSessionTicket], and authorization names the
 * ticket's verified account explicitly — a session's requests can never silently authorize
 * against the device's default account. Before each HTTP dispatch the ticket
 * is re-checked: a request whose session was invalidated between its start and its dispatch
 * stops with a cancellation-style exception instead of talking to Gmail, while a request
 * that was already dispatched when the session ended may complete — its result is discarded
 * by the caller's own session checks, and an already-dispatched write is never claimed to
 * be undoable.
 */
class GmailMailRepository(private val api: GmailApiService, private val authManager: AuthManager) : MailRepository {

    override suspend fun loadInbox(session: MailSessionTicket?): InboxLoad = withAuthorization(session) { token ->
        val ticket = requireNotNull(session)
        val page = api.listMessages(token)
        val refs = page.messages.distinctBy { it.id }
        // Each message is fetched independently and a single failure (a transient blip, or a
        // message deleted between listing and fetching) is dropped rather than failing the
        // whole inbox — showing the 24 that loaded beats a blank error screen over 1 that
        // didn't, and there is nothing actionable a user could do about it anyway.
        // listedIds still names it, so the reader is told something is missing and an inbox
        // that failed to load is never mistaken for an empty one.
        val fetched = coroutineScope {
            refs.map { ref -> async { fetchSummaryOrNull(token, ref.id, ticket) } }.awaitAll()
        }
        InboxLoad(
            messages = fetched.filterNotNull(),
            listedIds = refs.map { it.id },
            hasMore = page.nextPageToken != null,
        )
    }

    private suspend fun fetchSummaryOrNull(token: String, id: String, ticket: MailSessionTicket): MailSummary? = try {
        ticket.ensureCurrent()
        api.getMessage(token, id).toSummary()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A refused token is not about this one message: withAuthorization has to see it.
        if (e.isRefusedToken()) throw e
        // Dropping the message is deliberate (see the comment above). Keeping the cause in debug
        // builds matters here: if every fetch fails — a wrong scope, for one — the
        // caller only learns that the page is incomplete, not why. See DebugLog.
        logSwallowed(LOG_TAG, "could not fetch one message; dropping it from the inbox", e)
        null
    }

    override suspend fun loadMessage(id: String, session: MailSessionTicket?): MailMessage =
        withAuthorization(session) { token -> api.getMessage(token, id).toMailMessage() }

    override suspend fun markDone(id: String, session: MailSessionTicket?) {
        withAuthorization(session) { token ->
            api.modifyMessage(token, id, GmailModifyRequest(removeLabelIds = listOf("UNREAD")))
        }
    }

    override suspend fun moveToTrash(id: String, session: MailSessionTicket?) {
        withAuthorization(session) { token -> api.trashMessage(token, id) }
    }

    /**
     * The address behind a token that was just granted.
     *
     * [accessToken] is passed in rather than fetched via [withAuthorization] here, deliberately: every
     * caller of this already just received a fresh [AuthorizeOutcome.Granted] token a moment
     * ago (see `session/AuthorizationFlow`) —
     * re-deriving it that way would silently re-invoke
     * [AuthManager.authorize] a second time per sign-in, which is exactly the bug
     * `SessionViewModelTest` caught (the test asserts `authorize()` is called exactly once for
     * a silent re-auth).
     */
    suspend fun fetchAccountEmail(accessToken: String): String = api.getProfile("Bearer $accessToken").emailAddress

    /**
     * Runs one Gmail request with [session]'s own token. If Gmail refuses that token it is
     * discarded and Google is asked again, so that access the reader has to confirm is reported at
     * once and their next try does not meet the same refusal. The request itself is never repeated.
     */
    suspend fun <T> withAuthorization(session: MailSessionTicket?, request: suspend (token: String) -> T): T {
        val token = authorizeFor(requireNotNull(session) { NO_TICKET })
        try {
            return request("Bearer $token")
        } catch (e: HttpException) {
            if (e.isRefusedToken()) {
                authManager.discardToken(token)
                authorizeFor(session)
            }
            throw e
        }
    }

    private fun Exception.isRefusedToken() = this is HttpException && code() == HTTP_UNAUTHORIZED

    /**
     * The token for one request of [ticket]'s session, for exactly that session's
     * account. Checked before authorizing and again before returning, because the session can end
     * while Google is being asked: a dead session neither authorizes nor sends anything.
     */
    private suspend fun authorizeFor(ticket: MailSessionTicket): String {
        ticket.ensureCurrent()
        val outcome = authManager.authorizeWithTimeout(REQUIRED_SCOPES, ticket.accountEmail)
        ticket.ensureCurrent()
        return when (outcome) {
            is AuthorizeOutcome.Granted -> outcome.accessToken
            is AuthorizeOutcome.ResolutionRequired ->
                throw MailAuthException("Please sign in again to continue.", MailAuthReason.RESOLUTION_REQUIRED)
            is AuthorizeOutcome.Failed ->
                throw MailAuthException(outcome.message, MailAuthReason.AUTH_FAILED, outcome.trouble)
        }
    }

    companion object {
        private const val LOG_TAG = "GmailMailRepository"
        private const val HTTP_UNAUTHORIZED = 401
        private const val NO_TICKET = "Gmail operations require a session ticket."

        // Both scopes are requested together at sign-in (docs/SETUP.md step 7: gmail.modify
        // is added once Done/Trash behavior exists, which it now does), so this should
        // resolve silently here.
        val REQUIRED_SCOPES = listOf(GmailScopes.READONLY, GmailScopes.MODIFY)
    }
}
