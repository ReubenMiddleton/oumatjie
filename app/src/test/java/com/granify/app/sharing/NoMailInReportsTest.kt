package com.granify.app.sharing

import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAttachment
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.data.MailSummary
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.data.senders.KnownSendersRepository
import com.granify.app.session.MailSessionTicket
import com.granify.app.ui.MainDispatcherRule
import com.granify.app.ui.mail.MailViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The promise this whole feature rests on. A mailbox where every text holds a marker word goes
 * through the real view model, recorder and files, including failures whose own message repeats it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoMailInReportsTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var desk: ReportDesk
    private val context = CrashContext()
    private val mail = MarkedMail()

    @Before
    fun setUp() {
        desk = ReportDesk(folder.root)
    }

    /** AppRecorder without Android. */
    private inner class DeskRecorder : Recorder {
        override fun began(task: TaskCode) {
            context.lastTask = task
        }

        override fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble?) {
            desk.book.ended(task, outcome, trouble)
        }

        override fun mailOpen(isOpen: Boolean) {
            context.isMailOpen = isOpen
        }

        override fun demo(isDemo: Boolean) = Unit
    }

    @Test
    fun noWordFromAMessage_reachesAnythingStored() = runTest {
        val viewModel = MailViewModel(mail, mail, mail, recorder = DeskRecorder())
        desk.book.opened()
        viewModel.loadInbox()
        advanceUntilIdle()
        viewModel.openMessage(mail.message.summary.id)
        advanceUntilIdle()
        assertTrue(context.isMailOpen)
        desk.files.appendCrash(crashNote(mail.failure, context, desk.today.toString()))
        mail.isFailing = true
        repeat(3) {
            viewModel.openAttachment(mail.message.attachments.first())
            advanceUntilIdle()
        }
        viewModel.closeMessage()
        assertFalse(context.isMailOpen)
        repeat(3) {
            viewModel.openMessage(mail.message.summary.id)
            advanceUntilIdle()
            viewModel.refreshInbox()
            advanceUntilIdle()
        }
        desk.book.crashed(desk.files.records.crashNotes())
        desk.dailyReport()

        assertEquals(
            listOf("crash 1", "document_failing 1", "inbox_failing 1", "message_failing 1"),
            desk.problems(),
        )
        assertFalse(desk.everythingStored().contains(MARKER, ignoreCase = true))
    }

    @Test
    fun leavingADownload_isRecordedAsLeft() = runTest {
        val recorder = ListRecorder()
        mail.downloadGate = CompletableDeferred()
        val viewModel = MailViewModel(mail, mail, mail, recorder = recorder)
        viewModel.loadInbox()
        viewModel.openMessage(mail.message.summary.id)
        advanceUntilIdle()
        viewModel.openAttachment(mail.message.attachments.first())
        advanceUntilIdle()
        viewModel.closeMessage()
        advanceUntilIdle()

        assertEquals(listOf("load_inbox ok", "open_message ok", "open_document abandoned"), recorder.lines)
        assertFalse(recorder.isMailOpen)
    }
}

private const val MARKER = "zebrafinch"

private class MarkedMail :
    MailRepository,
    AttachmentDownloader,
    KnownSendersRepository {
    var isFailing = false
    var downloadGate: CompletableDeferred<Unit>? = null
    val failure = IllegalStateException("Could not read $MARKER.pdf from $MARKER@example.test")

    val message = MailMessage(
        summary = MailSummary(
            id = "id-$MARKER",
            senderName = MARKER,
            senderAddress = "$MARKER@example.test",
            subject = MARKER,
            preview = MARKER,
            receivedLabel = MARKER,
            isUnread = true,
            attachmentCount = 1,
        ),
        bodyParagraphs = listOf(MARKER),
        attachments = listOf(MailAttachment(MARKER, "$MARKER.pdf", "application/pdf", "10 KB")),
    )

    private fun <T> answer(value: T): T = if (isFailing) throw failure else value

    override suspend fun loadInbox(session: MailSessionTicket?) = answer(InboxLoad(listOf(message.summary)))
    override suspend fun loadMessage(id: String, session: MailSessionTicket?) = answer(message)
    override suspend fun markDone(id: String, session: MailSessionTicket?) = answer(Unit)
    override suspend fun moveToTrash(id: String, session: MailSessionTicket?) = answer(Unit)

    override suspend fun download(messageId: String, attachment: MailAttachment, session: MailSessionTicket?): String {
        downloadGate?.await()
        return answer("content://$MARKER")
    }

    override suspend fun isFirstContact(address: String) = false
    override suspend fun recordSeen(addresses: Collection<String>) = Unit
}
