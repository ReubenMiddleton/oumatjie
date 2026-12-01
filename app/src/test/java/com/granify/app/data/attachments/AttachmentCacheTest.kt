package com.granify.app.data.attachments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the cache filename scheme. The first real Gmail attachment failed
 * with FileNotFoundException because its 404-character attachment id was concatenated raw
 * into the filename and blew the filesystem's 255-byte per-name limit; every test here
 * pins the guarantee that no input can produce an oversized (or unsafe) filename.
 */
class AttachmentCacheTest {

    // URL-safe base64 alphabet, shaped like a real Gmail attachment id, exactly 404 chars.
    private val realisticGmailId: String = buildString {
        repeat(404) { index ->
            append("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-"[index % 64])
        }
    }

    @Test
    fun realisticGmailId_staysWithinTheFilesystemByteLimit() {
        val fileName = AttachmentCache.sanitizedFileName(realisticGmailId, "oumatjie-test.pdf")
        val byteLength = fileName.encodeToByteArray().size
        assertTrue("got $byteLength bytes: $fileName", byteLength <= 200)
        assertTrue(byteLength <= 255)
        // The observed defect: the raw 404-char id must not appear in the filename at all.
        assertFalse(fileName.contains(realisticGmailId))
        // And the extension survives.
        assertTrue(fileName.endsWith(".pdf"))
    }

    @Test
    fun shortIdAndNormalName_areDeterministicAndSanitized() {
        val first = AttachmentCache.sanitizedFileName("demo-1", "Monthly statement.pdf")
        val second = AttachmentCache.sanitizedFileName("demo-1", "Monthly statement.pdf")
        assertEquals(first, second)
        assertTrue(first.endsWith(".pdf"))
        assertFalse(first.contains(' ')) // space sanitized to "_"
    }

    @Test
    fun normalPdf_producesExactlyOneExtension() {
        val fileName = AttachmentCache.sanitizedFileName("demo-1", "oumatjie-test.pdf")
        // Exact structure: 32 lowercase hex fingerprint, underscore, sanitized name, one .pdf.
        assertTrue(fileName.matches(Regex("^[0-9a-f]{32}_oumatjie-test\\.pdf$")))
        // The duplicate-extension regression: exactly one dot in the whole filename.
        assertEquals(1, fileName.count { it == '.' })
    }

    @Test
    fun truncationBoundary_truncatesTheStemOnlyAndKeepsOneExtension() {
        // prefix = 32 hex + "_" = 33 bytes; ".pdf" = 4 bytes; stem budget = 200 - 33 - 4 = 163.
        val atBudget = AttachmentCache.sanitizedFileName("id-1", "${"b".repeat(163)}.pdf")
        assertEquals(Regex("^[0-9a-f]{32}_b{163}\\.pdf$").matches(atBudget), true)
        assertEquals(200, atBudget.encodeToByteArray().size)
        assertEquals(1, atBudget.count { it == '.' })

        // One byte over: the stem alone is cut, the extension stays exactly once.
        val overBudget = AttachmentCache.sanitizedFileName("id-1", "${"b".repeat(164)}.pdf")
        assertEquals(Regex("^[0-9a-f]{32}_b{163}\\.pdf$").matches(overBudget), true)
        assertEquals(200, overBudget.encodeToByteArray().size)
        assertEquals(1, overBudget.count { it == '.' })
    }

    @Test
    fun unusuallyLongOriginalFilename_isTruncatedWithinTheLimitAndKeepsItsExtension() {
        val longName = "${"a".repeat(500)}.pdf"
        val fileName = AttachmentCache.sanitizedFileName("short-id", longName)
        assertTrue(fileName.encodeToByteArray().size <= 200)
        assertTrue(fileName.endsWith(".pdf"))
    }

    @Test
    fun unicodeAndMultibyteFilenames_stayWithinTheByteLimitAndDoNotSplitCharacters() {
        val unicodeName = "Résumé 📄 öländska-åäö documentation scenarionmöte.pdf"
        val fileName = AttachmentCache.sanitizedFileName(realisticGmailId, unicodeName)
        val bytes = fileName.encodeToByteArray()
        assertTrue("got ${bytes.size} bytes", bytes.size <= 200)
        assertTrue(fileName.endsWith(".pdf"))
        // No split multibyte character: the result must decode cleanly back to text
        // (a truncated surrogate would come back as U+FFFD).
        assertFalse(bytes.decodeToString().contains('\uFFFD'))
    }

    @Test
    fun distinctIdsWithIdenticalFilenames_produceDistinctCacheFiles() {
        val idA = realisticGmailId
        val idB = StringBuilder(realisticGmailId).also { it.setCharAt(0, 'Z') }.toString()
        val name = "statement.pdf"
        val fileNameA = AttachmentCache.sanitizedFileName(idA, name)
        val fileNameB = AttachmentCache.sanitizedFileName(idB, name)
        assertNotEquals(fileNameA, fileNameB)
        assertTrue(fileNameA.encodeToByteArray().size <= 200)
        assertTrue(fileNameB.encodeToByteArray().size <= 200)
    }

    @Test
    fun emptyAndMalformedNames_stillProduceValidFilenames() {
        val empty = AttachmentCache.sanitizedFileName("id-1", "")
        assertEquals(empty, AttachmentCache.sanitizedFileName("id-1", ""))
        assertTrue(empty.encodeToByteArray().size <= 200)
        assertTrue(empty.isNotEmpty())

        val dotsOnly = AttachmentCache.sanitizedFileName("id-1", "..")
        assertTrue(dotsOnly.encodeToByteArray().size <= 200)
    }

    @Test
    fun pathTraversalAttempts_cannotEscapeTheCacheDirectory() {
        val traversal = AttachmentCache.sanitizedFileName("id-1", "../../../etc/passwd")
        assertFalse(traversal.contains('/'))
        assertFalse(traversal.contains('\\'))
        val dots = AttachmentCache.sanitizedFileName("id-1", "..\\..\\secret")
        assertFalse(dots.contains('\\'))
    }

    @Test
    fun pathologicalExtension_isTruncatedAndTheNameStaysWithinTheLimit() {
        val fileName = AttachmentCache.sanitizedFileName("id-1", "document.${"x".repeat(400)}")
        assertTrue(fileName.encodeToByteArray().size <= 200)
    }
}
