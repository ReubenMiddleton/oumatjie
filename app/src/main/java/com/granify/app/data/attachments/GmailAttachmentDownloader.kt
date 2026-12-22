package com.granify.app.data.attachments

import com.granify.app.data.Base64Url
import com.granify.app.data.MailAttachment
import com.granify.app.data.gmail.GmailApiService
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.session.MailSessionTicket

class GmailAttachmentDownloader(
    private val api: GmailApiService,
    private val gmail: GmailMailRepository,
    private val store: AttachmentStore,
) : AttachmentDownloader {

    override suspend fun download(messageId: String, attachment: MailAttachment, session: MailSessionTicket?): String {
        val ticket = requireNotNull(session) { "Gmail operations require a session ticket." }
        val response = gmail.withAuthorization(ticket) { token -> api.getAttachment(token, messageId, attachment.id) }
        val data = response.data
            // Deliberately not a MailAuthException: authorization worked, so this must not be
            // mistaken for a reason to reconnect (see MailAuthReason).
            ?: error("This document could not be downloaded.")
        return store.save(attachment.id, attachment.name, ensureWanted = ticket::ensureCurrent) { file ->
            file.writeBytes(Base64Url.decodeBytes(data))
        }
    }
}
