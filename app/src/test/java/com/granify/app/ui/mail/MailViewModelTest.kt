package com.granify.app.ui.mail

import com.granify.app.ai.AiProvider
import com.granify.app.ai.ScamAssessment
import com.granify.app.data.InboxLoad
import com.granify.app.data.MailAttachment
import com.granify.app.data.MailLink
import com.granify.app.data.MailMessage
import com.granify.app.data.MailRepository
import com.granify.app.data.MailSummary
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.data.categories.StarterCategories
import com.granify.app.data.senders.KnownSendersRepository
import com.granify.app.ui.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun finishMessage_marksItReadAndReturnsToInbox() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.finishMessage()

        assertEquals(listOf(repository.message.summary.id), repository.finishedIds)
        assertNull(viewModel.state.value.selectedMessage)
        assertFalse(viewModel.state.value.inbox.single().isUnread)
    }

    @Test
    fun finishMessage_failureKeepsTheMessageOpenForRetry() = runTest {
        val repository = FakeMailRepository(failWhenFinishing = true)
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.finishMessage()

        assertNotNull(viewModel.state.value.selectedMessage)
        assertNotNull(viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun moveSelectedMessageToTrash_removesItFromTheInboxAndNotifies() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.moveSelectedMessageToTrash()

        assertEquals(listOf(repository.message.summary.id), repository.trashedIds)
        assertNull(viewModel.state.value.selectedMessage)
        assertTrue(viewModel.state.value.inbox.isEmpty())
        assertEquals("Moved to Trash. You can get it back from Trash for 30 days.", viewModel.snackbarMessages.first())
    }

    @Test
    fun moveSelectedMessageToTrash_failureKeepsTheMessageOpen() = runTest {
        val repository = FakeMailRepository(failWhenTrashing = true)
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.moveSelectedMessageToTrash()

        assertNotNull(viewModel.state.value.selectedMessage)
        assertNotNull(viewModel.state.value.errorMessage)
    }

    @Test
    fun openAttachment_emitsTheDownloadedDocumentUri() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader(uriToReturn = "content://oumatjie/sample.pdf")
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)

        assertEquals("content://oumatjie/sample.pdf", viewModel.openDocumentEvents.first().uriString)
        assertNull(viewModel.state.value.downloadingAttachmentId)
    }

    @Test
    fun openMessage_failureShowsASnackbarAndStaysOnTheInbox() = runTest {
        val repository = FakeMailRepository(failWhenOpeningMessage = true)
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)

        assertNull(viewModel.state.value.selectedMessage)
        assertNull(viewModel.state.value.errorMessage)
        assertEquals("We could not open this message. Please try again.", viewModel.snackbarMessages.first())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun closeMessage_cancelsAnInFlightAttachmentDownloadInsteadOfOpeningItLate() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader(delayMillis = 1_000)
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)
        assertEquals(repository.attachment.id, viewModel.state.value.downloadingAttachmentId)

        viewModel.closeMessage()
        advanceUntilIdle()

        assertNull(viewModel.state.value.selectedMessage)
        assertNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.downloadingAttachmentId)
    }

    @Test
    fun openAttachment_failureSurfacesAnErrorMessage() = runTest {
        val repository = FakeMailRepository()
        val downloader = FakeAttachmentDownloader(shouldFail = true)
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(repository.attachment)

        assertNotNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.downloadingAttachmentId)
    }

    @Test
    fun openAttachment_unsupportedListedTypesStayOnTheMessageWithoutDownloadingOrOpening() = runTest {
        listOf(
            "image/jpeg" to "photo.jpg",
            "image/png" to "photo.png",
            "application/octet-stream" to "file.bin",
            "application/octet-stream" to "file.pdf",
            "application/x-pdf" to "document.pdf",
            "text/calendar" to "invite.ics",
            "image/jpeg" to "statement.pdf",
        ).forEach { (mimeType, fileName) ->
            assertUnsupportedAttachmentStaysClosed(mimeType, fileName)
        }
    }

    @Test
    fun openAttachment_pdfMimeVariantsStillDownloadAndOpen() = runTest {
        listOf(
            "Application/PDF" to "statement.pdf",
            "APPLICATION/pdf" to "statement.pdf",
            "application/pdf; charset=binary" to "statement.pdf",
            "application/pdf; name=\"statement.pdf\"" to "statement.pdf",
            " application/pdf ; charset=binary " to "scan.bin",
        ).forEach { (mimeType, fileName) ->
            assertPdfAttachmentOpens(mimeType, fileName)
        }
    }

    @Test
    fun openAttachment_pdfAndNonPdfOnTheSameMessageAreHandledIndependently() = runTest {
        val repository = FakeMailRepository()
        val pdf = repository.attachment.copy(id = "pdf", name = "statement.pdf", mimeType = "application/pdf")
        val png = repository.attachment.copy(id = "png", name = "photo.png", mimeType = "image/png")
        repository.message = repository.message.copy(attachments = listOf(pdf, png))
        val downloader = FakeAttachmentDownloader(uriToReturn = "content://oumatjie/statement.pdf")
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(png)

        assertEquals(emptyList<String>(), downloader.downloaded.map { it.id })
        assertNull(withTimeoutOrNull(50) { viewModel.openDocumentEvents.first() })
        assertEquals(repository.message.summary.id, viewModel.state.value.selectedMessage?.summary?.id)
        assertEquals("Oumatjie can only open PDF documents.", viewModel.state.value.errorMessage)

        viewModel.openAttachment(pdf)

        assertEquals(listOf("pdf"), downloader.downloaded.map { it.id })
        assertEquals("content://oumatjie/statement.pdf", viewModel.openDocumentEvents.first().uriString)
        assertEquals(repository.message.summary.id, viewModel.state.value.selectedMessage?.summary?.id)
        assertNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.downloadingAttachmentId)

        viewModel.openAttachment(png)

        assertEquals(listOf("pdf"), downloader.downloaded.map { it.id })
        assertNull(withTimeoutOrNull(50) { viewModel.openDocumentEvents.first() })
        assertEquals(repository.message.summary.id, viewModel.state.value.selectedMessage?.summary?.id)
        assertEquals("Oumatjie can only open PDF documents.", viewModel.state.value.errorMessage)
    }

    @Test
    fun loadInbox_flagsAMessageFromANeverSeenSenderAsFirstContact() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()

        assertTrue(repository.message.summary.id in viewModel.state.value.firstContactMessageIds)
    }

    @Test
    fun newSenderWarning_staysUntilTheMessageHasBeenOpened() = runTest {
        val repository = FakeMailRepository()
        val id = repository.message.summary.id
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()

        viewModel.refreshInbox()
        assertTrue("Checking for mail is not reading it", id in viewModel.state.value.firstContactMessageIds)

        viewModel.openMessage(id)
        assertTrue("It must still show while reading", id in viewModel.state.value.firstContactMessageIds)

        viewModel.closeMessage()
        viewModel.refreshInbox()
        assertFalse(id in viewModel.state.value.firstContactMessageIds)
    }

    @Test
    fun newSenderWarning_goesFromTheirOtherMailTooAfterReadingOne() = runTest {
        val repository = FakeMailRepository()
        val first = repository.message.summary
        val second = summary(id = "second", from = first.senderAddress.uppercase())
        val other = summary(id = "other", from = "other@example.test")
        repository.inboxResults = listOf(InboxLoad(listOf(first, second, other)))
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()

        viewModel.openMessage(first.id)
        viewModel.closeMessage()

        assertEquals(setOf(other.id), viewModel.state.value.firstContactMessageIds)
    }

    @Test
    fun loadInbox_doesNotFlagAMessageFromAnAlreadyKnownSender() = runTest {
        val repository = FakeMailRepository()
        val knownSenders = FakeKnownSendersRepository(alreadyKnown = setOf(repository.message.summary.senderAddress))
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), knownSenders)

        viewModel.loadInbox()

        assertTrue(viewModel.state.value.firstContactMessageIds.isEmpty())
    }

    @Test
    fun openMessage_recordsItsSenderButLoadingTheInboxDoesNot() = runTest {
        val repository = FakeMailRepository()
        val knownSenders = FakeKnownSendersRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), knownSenders)

        viewModel.loadInbox()
        assertTrue(knownSenders.recorded.isEmpty())

        viewModel.openMessage(repository.message.summary.id)
        assertTrue(repository.message.summary.senderAddress in knownSenders.recorded)
    }

    @Test
    fun loadInbox_assignsATier1CategoryWhenTheSubjectMatchesAKnownPattern() = runTest {
        val repository = FakeMailRepository(subject = "Your March statement is ready")
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()

        assertEquals(
            StarterCategories.Bills,
            viewModel.state.value.categoryByMessageId[repository.message.summary.id],
        )
    }

    @Test
    fun loadInbox_leavesAMessageUncategorizedWhenNoRuleMatches() = runTest {
        val repository = FakeMailRepository() // default "Subject"/"Preview" match nothing
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()

        assertTrue(viewModel.state.value.categoryByMessageId.isEmpty())
    }

    @Test
    fun refreshInbox_replacesTheInboxWhenThePageIsComplete() = runTest {
        val original = summary(id = "message-1", from = "sender@example.test")
        val arrived = summary(
            id = "message-2",
            from = "new@example.test",
            subject = "Your March statement is ready",
        )
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(
                InboxLoad(listOf(original)),
                InboxLoad(listOf(original, arrived)),
            )
        }
        val knownSenders = FakeKnownSendersRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), knownSenders)

        viewModel.loadInbox()
        viewModel.refreshInbox()

        assertEquals(listOf("message-1", "message-2"), viewModel.state.value.inbox.map { it.id })
        assertFalse(viewModel.state.value.isRefreshing)
        assertFalse(viewModel.state.value.isLoading)
        assertNull(viewModel.state.value.errorMessage)
        assertNull(viewModel.state.value.refreshErrorMessage)
        assertTrue("message-2" in viewModel.state.value.firstContactMessageIds)
        assertTrue("message-1" in viewModel.state.value.firstContactMessageIds)
        assertEquals(StarterCategories.Bills, viewModel.state.value.categoryByMessageId["message-2"])
        assertTrue(knownSenders.recorded.isEmpty())
    }

    @Test
    fun refreshInbox_completeEmptyPageClearsTheInbox() = runTest {
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(
                InboxLoad(listOf(summary())),
                InboxLoad(emptyList()),
            )
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.refreshInbox()

        assertTrue(viewModel.state.value.inbox.isEmpty())
        assertFalse(viewModel.state.value.isRefreshing)
        assertNull(viewModel.state.value.refreshErrorMessage)
    }

    @Test
    fun refreshInbox_thrownFailureKeepsTheInbox() = runTest {
        val repository = FakeMailRepository().apply { failInboxOnCall = 2 }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        val inboxBefore = viewModel.state.value.inbox
        val firstContactBefore = viewModel.state.value.firstContactMessageIds
        viewModel.refreshInbox()

        assertEquals(inboxBefore, viewModel.state.value.inbox)
        assertEquals(firstContactBefore, viewModel.state.value.firstContactMessageIds)
        assertFalse(viewModel.state.value.isLoading)
        assertFalse(viewModel.state.value.isRefreshing)
        assertNull(viewModel.state.value.errorMessage)
        assertEquals(
            "We could not check for new mail. Please try again.",
            viewModel.state.value.refreshErrorMessage,
        )
    }

    @Test
    fun refreshInbox_oneUnreadableMessage_letsNewMailInAndSaysSomethingIsMissing() = runTest {
        val shown = summary()
        val arrived = summary(id = "new", from = "new@example.test", subject = "Dinner on Sunday")
        val page = InboxLoad(listOf(arrived, shown), listedIds = listOf(arrived.id, "unreadable", shown.id))
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(InboxLoad(listOf(shown), listedIds = listOf("unreadable", shown.id)), page, page)
        }
        val knownSenders = FakeKnownSendersRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), knownSenders)
        viewModel.loadInbox()

        // A message that can never be read fails every check, so repeat it.
        repeat(2) {
            viewModel.refreshInbox()

            assertEquals(listOf(arrived, shown), viewModel.state.value.inbox)
            assertEquals(PARTLY_LOADED, viewModel.state.value.refreshErrorMessage)
            assertFalse(viewModel.state.value.isWholeInbox)
            assertFalse(viewModel.state.value.isRefreshing)
        }
        assertEquals(setOf(arrived.id, shown.id), viewModel.state.value.firstContactMessageIds)
    }

    @Test
    fun refreshInbox_keepsAShownMessageThatFailsThisTimeAndDropsOnesNoLongerListed() = runTest {
        val flaky = summary(id = "flaky", subject = "Your March statement is ready")
        val trashedElsewhere = summary(id = "gone")
        val arrived = summary(id = "new")
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(
                InboxLoad(listOf(flaky, trashedElsewhere)),
                InboxLoad(listOf(arrived), listedIds = listOf(arrived.id, flaky.id)),
                InboxLoad(listOf(arrived, flaky)),
            )
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()

        viewModel.refreshInbox()
        assertEquals(listOf(arrived, flaky), viewModel.state.value.inbox)
        assertEquals(PARTLY_LOADED, viewModel.state.value.refreshErrorMessage)

        viewModel.refreshInbox()
        assertNull(viewModel.state.value.refreshErrorMessage)
        assertTrue(viewModel.state.value.isWholeInbox)
    }

    @Test
    fun refreshInbox_whenNothingCouldBeRead_keepsTheInboxAndSaysTheCheckFailed() = runTest {
        val shown = summary()
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(InboxLoad(listOf(shown)), InboxLoad(emptyList(), listedIds = listOf("new", "other")))
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()

        viewModel.refreshInbox()

        assertEquals(listOf(shown), viewModel.state.value.inbox)
        assertEquals("We could not check for new mail. Please try again.", viewModel.state.value.refreshErrorMessage)
        assertFalse(viewModel.state.value.isWholeInbox)
    }

    @Test
    fun loadInbox_showsAnIncompletePageAndSaysSo() = runTest {
        val partial = summary()
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(InboxLoad(listOf(partial), listedIds = listOf(partial.id, "unreadable")))
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()

        assertEquals(listOf(partial.id), viewModel.state.value.inbox.map { it.id })
        assertNotNull(viewModel.state.value.refreshErrorMessage)
        assertFalse(viewModel.state.value.isWholeInbox)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun trashingTheOnlyShownMessage_whenMoreMailExists_doesNotClaimAnEmptyInbox() = runTest {
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(InboxLoad(listOf(summary()), hasMore = true))
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        viewModel.openMessage(summary().id)
        viewModel.moveSelectedMessageToTrash()

        assertEquals(emptyList<String>(), viewModel.state.value.inbox.map { it.id })
        assertFalse(viewModel.state.value.isWholeInbox)
    }

    @Test
    fun incompleteRefresh_ofAnEmptyInbox_stopsCallingItEmpty() = runTest {
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(
                InboxLoad(emptyList()),
                InboxLoad(emptyList(), listedIds = listOf("unreadable")),
            )
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        assertTrue(viewModel.state.value.isWholeInbox)

        viewModel.refreshInbox()

        assertFalse(viewModel.state.value.isWholeInbox)
        assertNotNull(viewModel.state.value.refreshErrorMessage)
    }

    @Test
    fun failedRefresh_ofAnEmptyInbox_stopsCallingItEmpty() = runTest {
        val repository = FakeMailRepository().apply {
            inboxResults = listOf(InboxLoad(emptyList()))
            failInboxOnCall = 2
        }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        viewModel.loadInbox()
        assertTrue(viewModel.state.value.isWholeInbox)

        viewModel.refreshInbox()

        assertFalse(viewModel.state.value.isWholeInbox)
        assertNotNull(viewModel.state.value.refreshErrorMessage)
    }

    @Test
    fun refreshInbox_whileAlreadyRefreshing_doesNotStartASecondLoad() = runTest {
        val repository = FakeMailRepository().apply { suspendOnCall = 2 }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.refreshInbox()
        assertTrue(viewModel.state.value.isRefreshing)
        viewModel.refreshInbox()

        assertEquals(2, repository.loadInboxCalls)
        repository.suspendGate.complete(Unit)
        assertFalse(viewModel.state.value.isRefreshing)

        viewModel.refreshInbox()
        assertEquals(3, repository.loadInboxCalls)
    }

    @Test
    fun refreshInbox_whileLoadingOrReading_doesNotCallTheRepositoryAgain() = runTest {
        val repository = FakeMailRepository().apply { suspendOnCall = 1 }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.refreshInbox()
        assertEquals(1, repository.loadInboxCalls)

        repository.suspendGate.complete(Unit)
        viewModel.openMessage(repository.message.summary.id)
        viewModel.refreshInbox()

        assertEquals(1, repository.loadInboxCalls)
        assertNotNull(viewModel.state.value.selectedMessage)
    }

    @Test
    fun openMessage_whileRefreshing_doesNotOpenAndWorksAgainAfterwards() = runTest {
        val repository = FakeMailRepository().apply { suspendOnCall = 2 }
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.refreshInbox()
        viewModel.openMessage(repository.message.summary.id)

        assertEquals(0, repository.loadMessageCalls)
        assertNull(viewModel.state.value.selectedMessage)
        assertFalse(viewModel.state.value.isLoading)

        repository.suspendGate.complete(Unit)
        viewModel.openMessage(repository.message.summary.id)

        assertEquals(1, repository.loadMessageCalls)
        assertNotNull(viewModel.state.value.selectedMessage)
    }

    @Test
    fun withLoadedInbox_replacesInboxFieldsAndLeavesTheOpenMessageAlone() {
        val openMessage = messageFor(summary())
        val state = MailUiState(
            inbox = listOf(summary(id = "old")),
            selectedMessage = openMessage,
            isLoading = true,
            isRefreshing = true,
        )

        val updated = state.withLoadedInbox(
            LoadedInbox(
                messages = listOf(summary(id = "new")),
                isWholeInbox = true,
                firstContactMessageIds = setOf("new"),
                categoryByMessageId = mapOf("new" to StarterCategories.Bills),
            ),
        )

        assertEquals(openMessage, updated.selectedMessage)
        assertTrue(updated.isLoading)
        assertTrue(updated.isRefreshing)
        assertEquals(listOf("new"), updated.inbox.map { it.id })
        assertEquals(setOf("new"), updated.firstContactMessageIds)
        assertEquals(StarterCategories.Bills, updated.categoryByMessageId["new"])
    }

    @Test
    fun loadInbox_stillClearsAnOpenMessage() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.loadInbox()

        assertNull(viewModel.state.value.selectedMessage)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun openMessage_resetsScamCheckAndSummaryFromAPreviousMessage() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.checkForScamSignals(FakeAiProvider(scamAssessment = ScamAssessment.NoConcernsFound))
        viewModel.summarizeSelectedMessage(FakeAiProvider(summaryText = "A summary"), isDemo = false)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.scamCheck is ScamCheckUiState.Result)
        assertTrue(viewModel.state.value.summary is SummaryUiState.Result)

        viewModel.openMessage(repository.message.summary.id)

        assertEquals(ScamCheckUiState.Idle, viewModel.state.value.scamCheck)
        assertEquals(SummaryUiState.Idle, viewModel.state.value.summary)
    }

    @Test
    fun checkForScamSignals_surfacesAWorthACloserLookResult() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val provider = FakeAiProvider(
            scamAssessment = ScamAssessment.WorthACloserLook("This asks for your password."),
        )

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.checkForScamSignals(provider)
        advanceUntilIdle()

        val result = viewModel.state.value.scamCheck
        assertTrue(result is ScamCheckUiState.Result)
        assertEquals(
            ScamAssessment.WorthACloserLook("This asks for your password."),
            (result as ScamCheckUiState.Result).assessment,
        )
    }

    @Test
    fun checkForScamSignals_doesNotRunTwiceForTheSameMessage() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val provider = FakeAiProvider(scamAssessment = ScamAssessment.NoConcernsFound)

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.checkForScamSignals(provider)
        advanceUntilIdle()
        viewModel.checkForScamSignals(provider)
        advanceUntilIdle()

        assertEquals(1, provider.scamCheckCallCount)
    }

    @Test
    fun scamCheckAndSummary_sendBodyParagraphsAndNotLinkDestinations() = runTest {
        val repository = FakeMailRepository()
        repository.message = repository.message.copy(
            links = listOf(
                MailLink(
                    destination = "https://phish.example/login",
                    messageLabels = listOf("https://bank.example"),
                ),
            ),
        )
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val provider = FakeAiProvider()

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.checkForScamSignals(provider)
        viewModel.summarizeSelectedMessage(provider, isDemo = false)
        advanceUntilIdle()

        assertEquals("Body", provider.lastScamBody)
        assertEquals("Body", provider.lastSummaryBody)
    }

    @Test
    fun summarizeSelectedMessage_surfacesTheSummaryAndDemoFlag() = runTest {
        val repository = FakeMailRepository()
        val viewModel = MailViewModel(repository, FakeAttachmentDownloader(), FakeKnownSendersRepository())
        val provider = FakeAiProvider(summaryText = "In short: this is a test.")

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.summarizeSelectedMessage(provider, isDemo = true)
        advanceUntilIdle()

        val result = viewModel.state.value.summary
        assertTrue(result is SummaryUiState.Result)
        assertEquals("In short: this is a test.", (result as SummaryUiState.Result).text)
        assertTrue(result.isDemo)
    }

    private suspend fun assertUnsupportedAttachmentStaysClosed(mimeType: String, fileName: String) {
        val repository = FakeMailRepository()
        val attachment = repository.attachment.copy(
            id = "attachment-$mimeType-$fileName",
            name = fileName,
            mimeType = mimeType,
        )
        repository.message = repository.message.copy(attachments = listOf(attachment))
        val downloader = FakeAttachmentDownloader()
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(attachment)

        val opened = withTimeoutOrNull(50) { viewModel.openDocumentEvents.first() }
        val state = viewModel.state.value
        val label = "$mimeType ($fileName)"
        assertEquals(label, emptyList<String>(), downloader.downloaded.map { it.id })
        assertNull(label, opened)
        assertEquals(label, repository.message.summary.id, state.selectedMessage?.summary?.id)
        assertNull(label, state.downloadingAttachmentId)
        assertEquals(label, "Oumatjie can only open PDF documents.", state.errorMessage)
    }

    private suspend fun assertPdfAttachmentOpens(mimeType: String, fileName: String) {
        val repository = FakeMailRepository()
        val attachment = repository.attachment.copy(id = "pdf", name = fileName, mimeType = mimeType)
        repository.message = repository.message.copy(attachments = listOf(attachment))
        val downloader = FakeAttachmentDownloader(uriToReturn = "content://oumatjie/sample.pdf")
        val viewModel = MailViewModel(repository, downloader, FakeKnownSendersRepository())

        viewModel.loadInbox()
        viewModel.openMessage(repository.message.summary.id)
        viewModel.openAttachment(attachment)

        val label = "$mimeType ($fileName)"
        assertEquals(label, listOf(attachment.id), downloader.downloaded.map { it.id })
        assertEquals(label, "content://oumatjie/sample.pdf", viewModel.openDocumentEvents.first().uriString)
        assertEquals(label, repository.message.summary.id, viewModel.state.value.selectedMessage?.summary?.id)
        assertNull(label, viewModel.state.value.errorMessage)
        assertNull(label, viewModel.state.value.downloadingAttachmentId)
    }

    private val sampleSummary = MailSummary(
        id = "message-1",
        senderName = "Sender",
        senderAddress = "a@b.test",
        subject = "Subject",
        preview = "Preview",
        receivedLabel = "Today",
        isUnread = true,
        attachmentCount = 0,
    )

    private fun summary(id: String = "message-1", from: String = "a@b.test", subject: String = "Subject"): MailSummary =
        sampleSummary.copy(id = id, senderAddress = from, subject = subject)

    private fun messageFor(mailSummary: MailSummary): MailMessage = MailMessage(
        summary = mailSummary,
        bodyParagraphs = listOf("Body"),
        attachments = emptyList(),
    )

    private class FakeMailRepository(
        private val failWhenFinishing: Boolean = false,
        private val failWhenTrashing: Boolean = false,
        private val failWhenOpeningMessage: Boolean = false,
        subject: String = "Subject",
    ) : MailRepository {
        var inboxResults: List<InboxLoad>? = null
        var failInboxOnCall: Int? = null
        var suspendOnCall: Int? = null
        val attachment = MailAttachment(
            id = "attachment-1",
            name = "Sample.pdf",
            mimeType = "application/pdf",
            sizeLabel = "10 KB",
        )
        var message = MailMessage(
            summary = MailSummary(
                id = "message-1",
                senderName = "Sender",
                senderAddress = "sender@example.test",
                subject = subject,
                preview = "Preview",
                receivedLabel = "Today",
                isUnread = true,
                attachmentCount = 1,
            ),
            bodyParagraphs = listOf("Body"),
            attachments = listOf(attachment),
        )
        val finishedIds = mutableListOf<String>()
        val trashedIds = mutableListOf<String>()
        var loadInboxCalls = 0
        var loadMessageCalls = 0
        val suspendGate = CompletableDeferred<Unit>()
        private var inboxResultIndex = 0

        override suspend fun loadInbox(session: com.granify.app.session.MailSessionTicket?): InboxLoad {
            loadInboxCalls++
            if (suspendOnCall == loadInboxCalls) suspendGate.await()
            if (failInboxOnCall == loadInboxCalls) error("Could not load inbox")
            val scripted = inboxResults
            if (scripted != null) {
                val result = scripted[inboxResultIndex]
                inboxResultIndex++
                return result
            }
            return InboxLoad(messages = listOf(message.summary))
        }

        override suspend fun loadMessage(id: String, session: com.granify.app.session.MailSessionTicket?): MailMessage {
            loadMessageCalls++
            if (failWhenOpeningMessage) error("Could not load message")
            return message
        }

        override suspend fun markDone(id: String, session: com.granify.app.session.MailSessionTicket?) {
            if (failWhenFinishing) error("Could not update message")
            finishedIds += id
        }

        override suspend fun moveToTrash(id: String, session: com.granify.app.session.MailSessionTicket?) {
            if (failWhenTrashing) error("Could not move message to Trash")
            trashedIds += id
        }
    }

    private class FakeAttachmentDownloader(
        private val uriToReturn: String = "content://oumatjie/attachment",
        private val shouldFail: Boolean = false,
        private val delayMillis: Long = 0,
    ) : AttachmentDownloader {
        val downloaded = mutableListOf<MailAttachment>()

        override suspend fun download(
            messageId: String,
            attachment: MailAttachment,
            session: com.granify.app.session.MailSessionTicket?,
        ): String {
            downloaded += attachment
            if (delayMillis > 0) delay(delayMillis)
            if (shouldFail) error("Could not download attachment")
            return uriToReturn
        }
    }

    private class FakeKnownSendersRepository(alreadyKnown: Set<String> = emptySet()) : KnownSendersRepository {
        val recorded = mutableSetOf<String>().apply { addAll(alreadyKnown.map { it.lowercase() }) }

        override suspend fun isFirstContact(address: String): Boolean {
            val isKnown = address.lowercase() in recorded
            return address.isNotBlank() && !isKnown
        }

        override suspend fun recordSeen(addresses: Collection<String>) {
            recorded += addresses.filter { it.isNotBlank() }.map { it.lowercase() }
        }
    }

    private class FakeAiProvider(
        private val scamAssessment: ScamAssessment = ScamAssessment.NoConcernsFound,
        private val summaryText: String = "Summary",
    ) : AiProvider {
        var scamCheckCallCount = 0
            private set
        var lastScamBody: String? = null
            private set
        var lastSummaryBody: String? = null
            private set

        override suspend fun checkForScamSignals(subject: String, senderAddress: String, bodyText: String): ScamAssessment {
            scamCheckCallCount++
            lastScamBody = bodyText
            return scamAssessment
        }

        override suspend fun summarize(subject: String, bodyText: String): String {
            lastSummaryBody = bodyText
            return summaryText
        }
    }
}

private const val PARTLY_LOADED = "Some of your mail could not be loaded. The rest is below."
