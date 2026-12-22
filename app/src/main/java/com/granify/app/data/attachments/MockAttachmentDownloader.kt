package com.granify.app.data.attachments

import android.content.Context
import com.granify.app.data.MailAttachment
import com.granify.app.session.MailSessionTicket
import kotlinx.coroutines.delay

/** Serves the same bundled sample PDF for every demo attachment, so "Open document" works
 * end-to-end in the offline demo. */
class MockAttachmentDownloader(
    /** Only for reading the bundled sample. */
    private val context: Context,
    private val files: AttachmentStore,
) : AttachmentDownloader {

    override suspend fun download(messageId: String, attachment: MailAttachment, session: MailSessionTicket?): String {
        delay(300)
        return files.save(attachment.id, attachment.name, ensureWanted = {}) { file ->
            context.assets.open(SAMPLE_ASSET_NAME).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }

    private companion object {
        const val SAMPLE_ASSET_NAME = "sample_document.pdf"
    }
}
