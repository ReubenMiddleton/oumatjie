package com.granify.app.data.attachments

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/**
 * A single cache folder for every downloaded attachment, so it can be swept in one place.
 * Oumatjie never keeps a copy of an attachment longer than it has to
 * (docs/PRODUCT_PRINCIPLES.md, "Privacy rules").
 */
object AttachmentCache {
    private const val DIR_NAME = "attachments"

    // Android's per-filename-component limit is 255 bytes; this cap stays well inside it
    // so the fingerprint, any reasonable original filename, and multibyte characters all
    // fit without ever reaching the limit.
    private const val MAX_FILENAME_BYTES = 200

    // 128 bits of the id's SHA-256: deterministic, collision-resistant at any realistic
    // scale, and it never puts the raw attachment id in the filename.
    private const val FINGERPRINT_HEX_CHARS = 32

    fun directory(context: Context): File = File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    fun uriFor(context: Context, file: File): Uri {
        val authority = "${context.packageName}.fileprovider"
        return FileProvider.getUriForFile(context, authority, file)
    }

    /**
     * Builds a safe cache filename for an attachment.
     *
     * Gmail attachment ids run to hundreds of characters (404 measured on the first real
     * attachment), so the old `"$id_$safeName"` scheme blew the filesystem's 255-byte
     * filename limit and every real download died with FileNotFoundException at file
     * creation. The raw id is therefore replaced by a fixed-length SHA-256 fingerprint of
     * itself: two attachments with the same original filename stay distinct, and the same
     * attachment always maps to the same name.
     *
     * The original filename is still sanitized (anything outside [A-Za-z0-9._-] becomes
     * "_", so no path separators survive) and the last extension is preserved — truncation
     * cuts the base, never the extension, and never splits a multibyte character.
     */
    fun sanitizedFileName(id: String, name: String): String {
        val fingerprint = sha256Hex(id).take(FINGERPRINT_HEX_CHARS)
        val prefix = "${fingerprint}_"
        val safeBase = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "attachment" }

        val lastDot = safeBase.lastIndexOf('.')
        val hasExtension = lastDot > 0 && lastDot < safeBase.lastIndex
        // Stem and extension are separated before truncation: the stem is what gets cut,
        // the extension is re-appended exactly once at the end.
        val stem = if (hasExtension) safeBase.substring(0, lastDot) else safeBase
        val extension = if (hasExtension) safeBase.substring(lastDot) else ""

        // The extension is capped at half the budget so a pathological one can never crowd
        // the base out entirely; the fingerprint alone still keeps the name unique.
        val extensionPart = utf8Truncate(extension, MAX_FILENAME_BYTES / 2)
        val budgetForBase = MAX_FILENAME_BYTES -
            prefix.encodeToByteArray().size -
            extensionPart.encodeToByteArray().size
        val basePart = utf8Truncate(stem, budgetForBase)
        return prefix + basePart + extensionPart
    }

    /** Truncates to at most [maxBytes] UTF-8 bytes without splitting a surrogate pair. */
    private fun utf8Truncate(value: String, maxBytes: Int): String {
        if (value.encodeToByteArray().size <= maxBytes) return value
        val kept = StringBuilder()
        var used = 0
        var index = 0
        while (index < value.length) {
            val step = if (value[index].isHighSurrogate() && index + 1 < value.length) 2 else 1
            val piece = value.substring(index, index + step)
            val pieceBytes = piece.encodeToByteArray().size
            if (used + pieceBytes > maxBytes) break
            kept.append(piece)
            used += pieceBytes
            index += step
        }
        return kept.toString()
    }

    private fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }

    /** Deletes one document given the uri the viewer was opened with. */
    fun delete(context: Context, uri: Uri) {
        context.contentResolver.delete(uri, null, null)
    }

    /** Deletes every cached attachment. Called on app startup, so a crash or force-stop never
     * leaves a downloaded document on disk, and whenever a mail session ends. */
    fun clear(context: Context) {
        directory(context).listFiles()?.forEach { it.deleteRecursively() }
    }
}
