package com.granify.app.data.attachments

import android.content.Context
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.Base64Url
import com.granify.app.data.MailAttachment
import com.granify.app.data.MailAuthException
import com.granify.app.data.MailAuthReason
import com.granify.app.data.gmail.GmailApiService
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.session.MailSessionTicket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class GmailAttachmentDownloader(
    private val context: Context,
    private val api: GmailApiService,
    private val authManager: AuthManager,
) : AttachmentDownloader {

    override suspend fun download(
        messageId: String,
        attachment: MailAttachment,
        session: MailSessionTicket?,
    ): String = withContext(Dispatchers.IO) {
        // A Gmail operation is only reachable with a session ticket (the mail screens gate on
        // it); without one there is no verified identity to authorize for.
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        // Boundary check on entry, before authorization (Codex HIGH 3).
        ticket.ensureCurrent()
        val token = when (
            val outcome = authManager.authorize(GmailMailRepository.REQUIRED_SCOPES, ticket.accountEmail)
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
        // Dispatch boundary: the session may have been invalidated while authorize ran. A
        // request whose session died before dispatch stops here, cancellation-style, instead
        // of talking to Gmail for a session that no longer exists (Codex HIGH 3).
        ticket.ensureCurrent()

        val data = api.getAttachment(token, messageId, attachment.id).data
            // Deliberately not a MailAuthException: nothing went wrong with
            // authorization, so this must never be mistaken for a reason to reconnect
            // (see MailAuthReason). The user simply sees the ordinary "could not open
            // this document" fallback copy.
            ?: error("This document could not be downloaded.")
        val bytes = Base64Url.decodeBytes(data)

        val file = File(
            AttachmentCache.directory(context),
            AttachmentCache.sanitizedFileName(attachment.id, attachment.name),
        )
        file.writeBytes(bytes)
        AttachmentCache.uriFor(context, file).toString()
    }
}
