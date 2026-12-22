package com.granify.app.data.gmail

import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.auth.GmailScopes
import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.session.MailSessionTicket
import com.granify.app.util.logSwallowed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Reads and updates Gmail through the real REST API.
 *
 * Every operation carries its session's [MailSessionTicket], and authorization names the
 * ticket's verified account explicitly — a session's requests can never silently authorize
 * against the device's default account (Codex HIGH 3). Before each HTTP dispatch the ticket
 * is re-checked: a request whose session was invalidated between its start and its dispatch
 * stops with a cancellation-style exception instead of talking to Gmail, while a request
 * that was already dispatched when the session ended may complete — its result is discarded
 * by the caller's own session checks, and an already-dispatched write is never claimed to
 * be undoable.
 */
class GmailMailRepository(
    private val api: GmailApiService,
    private val authManager: AuthManager,
) : MailRepository {

    override suspend fun loadInbox(session: MailSessionTicket?): InboxLoad = coroutineScope {
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        // Boundary check on entry: a request whose session was already invalidated must not
        // even authorize (Codex HIGH 3).
        ticket.ensureCurrent()
        val token = authHeader(ticket)
        ticket.ensureCurrent()
        val refs = api.listMessages(token).messages
        // Each message is fetched independently and a single failure (a transient blip, or a
        // message deleted between listing and fetching) is dropped rather than failing the
        // whole inbox — showing the 24 that loaded beats a blank error screen over 1 that
        // didn't, and there is nothing actionable a user could do about it anyway.
        // isComplete tells a later refresh apart from that first paint: zero listed ids is a
        // genuinely empty inbox, and any null fetch means the page is incomplete.
        ticket.ensureCurrent()
        val fetched = refs.map { ref -> async { fetchMessageOrNull(token, ref.id) } }.map { it.await() }
        InboxLoad(
            messages = fetched.mapNotNull { it?.toSummary() },
            isComplete = fetched.none { it == null },
        )
    }

    private suspend fun fetchMessageOrNull(token: String, id: String): GmailMessage? = try {
        api.getMessage(token, id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Dropping the message is deliberate (see the comment above). Keeping the cause in debug
        // builds matters here more than anywhere else: if every fetch fails — an expired token,
        // a wrong scope — this returns an empty inbox with no error shown at all, which is
        // indistinguishable from "you have no mail". See DebugLog.
        logSwallowed(LOG_TAG, "could not fetch one message; dropping it from the inbox", e)
        null
    }

    override suspend fun loadMessage(id: String, session: MailSessionTicket?): MailMessage {
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        ticket.ensureCurrent()
        val token = authHeader(ticket)
        ticket.ensureCurrent()
        return api.getMessage(token, id).toMailMessage()
    }

    override suspend fun markDone(id: String, session: MailSessionTicket?) {
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        ticket.ensureCurrent()
        val token = authHeader(ticket)
        ticket.ensureCurrent()
        api.modifyMessage(token, id, GmailModifyRequest(removeLabelIds = listOf("UNREAD")))
    }

    override suspend fun moveToTrash(id: String, session: MailSessionTicket?) {
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        ticket.ensureCurrent()
        val token = authHeader(ticket)
        ticket.ensureCurrent()
        api.trashMessage(token, id)
    }

    /** The signed-in address, for "Signed in as …" display copy. */
    /**
     * [accessToken] is passed in rather than fetched via [authHeader] here, deliberately: every
     * caller of this already just received a fresh [AuthorizeOutcome.Granted] token a moment
     * ago (see [com.granify.app.session.SessionViewModel.handleVerifiedSignInOutcome]) —
     * re-deriving it via another [authHeader] call would silently re-invoke
     * [AuthManager.authorize] a second time per sign-in, which is exactly the bug
     * `SessionViewModelTest` caught (the test asserts `authorize()` is called exactly once for
     * a silent re-auth).
     */
    suspend fun fetchAccountEmail(accessToken: String): String =
        api.getProfile("Bearer $accessToken").emailAddress

    private suspend fun authHeader(ticket: MailSessionTicket): String {
        return when (
            val outcome = authManager.authorize(REQUIRED_SCOPES, ticket.accountEmail)
        ) {
            is AuthorizeOutcome.Granted -> "Bearer ${outcome.accessToken}"
            is AuthorizeOutcome.ResolutionRequired ->
                throw MailAuthException(
                    "Please sign in again to continue.",
                    MailAuthReason.RESOLUTION_REQUIRED,
                )
            is AuthorizeOutcome.Failed ->
                throw MailAuthException(outcome.message, MailAuthReason.AUTH_FAILED)
        }
    }

    companion object {
        private const val LOG_TAG = "GmailMailRepository"

        // Both scopes are requested together at sign-in (docs/SETUP.md step 7: gmail.modify
        // is added once Done/Trash behavior exists, which it now does), so this should
        // resolve silently here.
        val REQUIRED_SCOPES = listOf(GmailScopes.READONLY, GmailScopes.MODIFY)
    }
}
