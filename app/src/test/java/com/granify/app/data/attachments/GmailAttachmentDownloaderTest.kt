package com.granify.app.data.attachments

import android.content.Intent
import com.granify.app.auth.AuthManager
import com.granify.app.auth.AuthorizeOutcome
import com.granify.app.data.MailAttachment
import com.granify.app.data.gmail.GmailApiService
import com.granify.app.data.gmail.GmailAttachmentData
import com.granify.app.data.gmail.GmailMailRepository
import com.granify.app.data.gmail.GmailMessage
import com.granify.app.data.gmail.GmailMessageListResponse
import com.granify.app.data.gmail.GmailModifyRequest
import com.granify.app.data.gmail.GmailProfile
import com.granify.app.session.MailSessionInvalidatedException
import com.granify.app.session.MailSessionTicket
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GmailAttachmentDownloaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val attachment = MailAttachment("attachment-1", "Letter.pdf", "application/pdf", "1 KB")
    private var isCurrent = true
    private val ticket = MailSessionTicket("gran@example.test", 1) { isCurrent }
    private val authManager = FakeAuthManager()

    private fun store() = AttachmentStore(folder.root) { it.path }
    private fun downloader(api: GmailApiService): GmailAttachmentDownloader {
        val gmail = GmailMailRepository(api, authManager)
        return GmailAttachmentDownloader(api, gmail, store())
    }

    private fun savedFiles() = folder.root.walk().filter { it.isFile }.toList()

    @Test
    fun download_savesTheDocumentForTheSessionsOwnAccount() = runTest {
        val uri = downloader(FakeApi()).download("message-1", attachment, ticket)

        assertEquals("hello", File(uri).readText())
        assertEquals(listOf<String?>("gran@example.test"), authManager.accounts)
    }

    @Test
    fun download_whenTheSessionEndsWhileAuthorizing_neverAsksGmail() = runTest {
        val api = FakeApi()
        authManager.onAuthorize = { isCurrent = false }

        val failure = runCatching { downloader(api).download("message-1", attachment, ticket) }.exceptionOrNull()

        assertTrue(failure is MailSessionInvalidatedException)
        assertEquals(0, api.attachmentCalls)
    }

    @Test
    fun download_whenTheSessionEndsDuringTheTransfer_leavesNothingOnDisk() = runTest {
        val api = FakeApi(onAttachment = { isCurrent = false })

        val failure = runCatching { downloader(api).download("message-1", attachment, ticket) }.exceptionOrNull()

        assertTrue(failure is MailSessionInvalidatedException)
        assertTrue(savedFiles().isEmpty())
    }

    @Test
    fun save_whenNoLongerWantedAfterWriting_deletesTheDocument() = runTest {
        val failure = runCatching {
            store().save("id", "Letter.pdf", ensureWanted = ticket::ensureCurrent) { file ->
                file.writeText("private")
                isCurrent = false
            }
        }.exceptionOrNull()

        assertTrue(failure is MailSessionInvalidatedException)
        assertTrue(savedFiles().isEmpty())
    }

    @Test
    fun save_whenWritingFails_leavesNoPartialDocument() = runTest {
        runCatching {
            store().save("id", "Letter.pdf", ensureWanted = {}) { file ->
                file.writeText("half")
                throw IOException("disk full")
            }
        }
        assertTrue(savedFiles().isEmpty())
    }

    @Test
    fun save_theSameDocumentTwice_keepsTheCopiesApart() = runTest {
        val first = store().save("id", "Letter.pdf", {}) { it.writeText("1") }
        val second = store().save("id", "Letter.pdf", {}) { it.writeText("2") }

        assertNotEquals(first, second)
        File(first).delete()
        assertEquals("2", File(second).readText())
    }

    private class FakeAuthManager : AuthManager {
        val accounts = mutableListOf<String?>()
        var onAuthorize: () -> Unit = {}

        override suspend fun authorize(scopes: List<String>, accountEmail: String?): AuthorizeOutcome {
            accounts += accountEmail
            onAuthorize()
            return AuthorizeOutcome.Granted("token")
        }

        val discardedTokens = mutableListOf<String>()

        override suspend fun discardToken(accessToken: String) {
            discardedTokens += accessToken
        }

        override fun resolveAuthorizationResult(data: Intent?): AuthorizeOutcome = error("not used")
    }

    private class FakeApi(private val onAttachment: () -> Unit = {}) : GmailApiService {
        var attachmentCalls = 0
            private set

        private val response = GmailAttachmentData(attachmentId = "attachment-1", size = 5, data = "aGVsbG8")

        override suspend fun getAttachment(token: String, messageId: String, attachmentId: String) = response.also {
            attachmentCalls++
            onAttachment()
        }

        override suspend fun getProfile(token: String): GmailProfile = error("not used")
        override suspend fun listMessages(token: String, labelIds: String, maxResults: Int) = GmailMessageListResponse()
        override suspend fun getMessage(token: String, id: String, format: String): GmailMessage = error("not used")
        override suspend fun modifyMessage(token: String, id: String, request: GmailModifyRequest) = notUsed()
        override suspend fun trashMessage(token: String, id: String): GmailMessage = error("not used")

        private fun notUsed(): Nothing = error("not used")
    }
}
