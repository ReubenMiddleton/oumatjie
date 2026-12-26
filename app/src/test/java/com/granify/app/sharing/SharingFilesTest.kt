package com.granify.app.sharing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SharingFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun ReportDesk.recordSomething() {
        repeat(3) { book.ended(TaskCode.LOAD_INBOX, Outcome.FAILED, Trouble.Unknown) }
        files.appendCrash(CrashNote("2027-01-10", isStart = false))
        files.wasSent(files.outbox.items(today).first())
    }

    @Test
    fun beforeSheAgrees_aCrashLeavesNothingBehind() {
        val desk = ReportDesk(folder.root, isAgreed = false)

        desk.files.appendCrash(CrashNote("2027-01-10", isStart = false))

        assertEquals("", desk.everythingStored())
    }

    @Test
    fun stopping_keepsOnlyTheKeyForDeletingLater() {
        val desk = ReportDesk(folder.root)
        desk.recordSomething()

        desk.files.stop(thenDelete = false)

        assertFalse(desk.files.isEnabled)
        assertEquals(listOf(INSTALL), folder.root.walk().filter { it.isFile }.map { it.name }.toList())
        desk.files.past.stopConfirmed(desk.files.past.pendingStops().single())
        assertEquals(emptyList<Pairing>(), desk.files.past.pendingStops())
        assertTrue(desk.files.past.hasAny)
    }

    @Test
    fun deleting_coversEveryTimeSheEverShared() {
        val desk = ReportDesk(folder.root)
        desk.files.stop(thenDelete = false)
        desk.files.past.stopConfirmed(desk.files.past.pendingStops().single())
        desk.files.enable(Pairing("f".repeat(32), "l".repeat(43), 1))
        desk.files.stop(thenDelete = false)

        desk.files.stop(thenDelete = true)

        assertEquals(setOf(INSTALL, "f".repeat(32)), desk.files.past.pendingDeletions().map { it.install }.toSet())
        desk.files.past.pendingDeletions().forEach(desk.files.past::deletionConfirmed)
        assertEquals("", desk.everythingStored())
        assertFalse(desk.files.past.hasAny)
    }

    @Test
    fun askingForADeletion_whileAStopIsBeingConfirmed_isNotLost() {
        val past = ReportDesk(folder.root).files.run {
            stop(thenDelete = false)
            past
        }
        val confirming = past.pendingStops().single()
        past.requestDeletion()

        past.stopConfirmed(confirming)

        assertEquals(1, past.pendingDeletions().size)
    }

    @Test
    fun whenTheKeyCannotBeKept_sharingStillStops() {
        val desk = ReportDesk(folder.root)
        desk.recordSomething()
        File(folder.root, "stopped").writeText("in the way")

        assertTrue(runCatching { desk.files.stop(thenDelete = true) }.isFailure)

        assertFalse(desk.files.isEnabled)
        assertEquals(BookState(), desk.files.records.readState())
    }

    @Test
    fun aReportRewrittenWhileItWasBeingSent_isSentAgain() {
        val desk = ReportDesk(folder.root)
        desk.files.outbox.put("problem-2027-01-10-crash-1", "one")
        val sending = desk.files.outbox.items(desk.today).single()
        desk.files.outbox.put("problem-2027-01-10-crash-1", "two")

        desk.files.wasSent(sending)

        assertEquals("one", desk.files.outbox.latestSent())
        assertEquals("two", desk.files.outbox.items(desk.today).single().body)
    }

    @Test
    fun aReportSentJustAsSheStopped_leavesNoCopy() {
        val desk = ReportDesk(folder.root)
        desk.files.outbox.put("daily-2027-01-10", "one")
        val sending = desk.files.outbox.items(desk.today).single()
        desk.files.stop(thenDelete = false)

        desk.files.wasSent(sending)

        assertNull(desk.files.outbox.latestSent())
    }

    @Test
    fun problemsGoFirst_andTwoWeeksIsLongEnoughToWait() {
        val desk = ReportDesk(folder.root)
        desk.files.outbox.put("daily-2027-01-09", "daily")
        desk.files.outbox.put("problem-2027-01-08-crash-1", "problem")
        desk.files.outbox.put("daily-2026-12-26", "too old")

        assertEquals(listOf("problem", "daily"), desk.files.outbox.items(desk.today).map { it.body })
        assertFalse(desk.everythingStored().contains("too old"))
    }

    @Test
    fun damagedFiles_countAsEmpty() {
        val desk = ReportDesk(folder.root)
        File(folder.root, "state.json").writeText("{\"day\":")
        desk.files.appendCrash(CrashNote("2027-01-10", isStart = true))
        File(folder.root, "crashes.jsonl").appendText("{\"day\":\"20")

        assertEquals(BookState(), desk.files.records.readState())
        assertEquals(1, desk.files.records.crashNotes().size)
    }

    @Test
    fun aRecorderThatSwitchedItselfOff_triesAgainInTheNextVersion() {
        val records = ReportDesk(folder.root).files.records
        records.switchRecorderOff("0.1.0")

        assertTrue(records.isRecorderOff("0.1.0"))
        assertFalse(records.isRecorderOff("0.2.0"))
    }
}
