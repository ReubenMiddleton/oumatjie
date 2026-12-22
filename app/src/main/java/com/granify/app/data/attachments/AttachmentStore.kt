package com.granify.app.data.attachments

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Saves downloaded documents under [root]. Every download gets its own folder, so cleaning up one
 * document can never remove another that is still wanted, even when both have the same name.
 */
class AttachmentStore(private val root: File, private val uriFor: (File) -> String) {
    /**
     * Writes a document and returns its uri. [ensureWanted] runs before and after writing and
     * throws when the document is no longer wanted; a document that is unwanted, cancelled or only
     * partly written is deleted before this returns.
     */
    suspend fun save(id: String, name: String, ensureWanted: () -> Unit, write: (File) -> Unit): String {
        val folder = File(root, UUID.randomUUID().toString())
        var isKept = false
        try {
            val uri = withContext(Dispatchers.IO) {
                ensureWanted()
                folder.mkdirs()
                val file = File(folder, AttachmentCache.sanitizedFileName(id, name))
                write(file)
                ensureActive()
                ensureWanted()
                uriFor(file)
            }
            isKept = true
            return uri
        } finally {
            if (!isKept) folder.deleteRecursively()
        }
    }
}
