package com.granify.app.data.attachments

import com.granify.app.data.MailAttachment
import com.granify.app.session.MailSessionTicket

interface AttachmentDownloader {
    /**
     * Saves the attachment into the app cache and returns a content:// Uri (as a string) for
     * viewing it. Returned as a string rather than [android.net.Uri] so this interface — and
     * the ViewModel that calls it — stays free of Android framework types and easy to test
     * with plain fakes.
     *
     * [session] carries the verified account and session generation the download belongs to
     * (Codex HIGH 3); the real implementation refuses to authorize or dispatch for an
     * invalidated session. Demo implementations ignore it.
     */
    suspend fun download(messageId: String, attachment: MailAttachment, session: MailSessionTicket?): String
}
