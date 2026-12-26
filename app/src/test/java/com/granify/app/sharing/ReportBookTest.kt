package com.granify.app.sharing

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReportBookTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var desk: ReportDesk
    private val book get() = desk.book

    private val google = Trouble(FailureReason.GOOGLE, 503)
    private val offline = Trouble(FailureReason.OFFLINE)

    @Before
    fun setUp() {
        desk = ReportDesk(folder.root)
    }

    private fun fail(task: TaskCode, trouble: Trouble = google) = book.ended(task, Outcome.FAILED, trouble)

    private fun crash(isStart: Boolean) = CrashNote(desk.today.toString(), isStart, "java.lang.IllegalStateException")

    /** She puts the phone down for long enough to end the session, then comes back. */
    private fun comeBackLater() {
        book.left()
        desk.waitMinutes(5)
        book.opened()
    }

    @Test
    fun aDay_becomesOneReportWithItsCounts() {
        book.opened()
        repeat(2) { book.ended(TaskCode.RESTORE, Outcome.OK, null) }
        fail(TaskCode.RESTORE, offline)
        repeat(4) { book.ended(TaskCode.LOAD_INBOX, Outcome.OK, null) }
        book.ended(TaskCode.LOAD_INBOX, Outcome.INCOMPLETE, google)
        book.ended(TaskCode.OPEN_MESSAGE, Outcome.ABANDONED, null)

        val report = desk.dailyReport()

        val expected = fixture("daily-busy")
        assertEquals("2027-01-10", report.text("day"))
        assertEquals(expected["tasks"], report["tasks"])
        assertEquals(expected["google_status"], report["google_status"])
    }

    @Test
    fun theNextDay_startsAtZero() {
        book.opened()
        book.left()
        desk.dailyReport()
        desk.waitMinutes(600)
        book.opened()

        val second = desk.dailyReport()

        assertEquals("2027-01-11", second.text("day"))
        assertEquals("1", second.getValue("health").jsonObject.text("starts"))
    }

    @Test
    fun aDayWithoutOumatjie_sendsNothing() {
        desk.today = desk.today.plusDays(3)
        desk.day.closeFinishedDay()

        assertEquals(emptyList<Any>(), desk.outbox())
    }

    @Test
    fun threeFailuresInARow_areAProblem_withTheLatestStatus() {
        repeat(2) { fail(TaskCode.LOAD_INBOX) }
        assertFalse(desk.day.takeNewProblem())
        fail(TaskCode.LOAD_INBOX)

        assertTrue(desk.day.takeNewProblem())
        assertFalse(desk.day.takeNewProblem())
        assertEquals(fixture("problem-inbox-failing"), desk.outbox().single())
    }

    @Test
    fun aSuccessInBetween_startsTheCountAgain() {
        repeat(2) { fail(TaskCode.OPEN_MESSAGE) }
        book.ended(TaskCode.OPEN_MESSAGE, Outcome.OK, null)
        repeat(2) { fail(TaskCode.OPEN_MESSAGE) }

        assertEquals(emptyList<String>(), desk.problems())
    }

    @Test
    fun beingOffline_isNeverAProblem() {
        repeat(10) { fail(TaskCode.LOAD_INBOX, offline) }
        book.opened()
        repeat(3) {
            fail(TaskCode.SIGN_IN, offline)
            comeBackLater()
        }

        assertEquals(emptyList<String>(), desk.problems())
    }

    @Test
    fun theSameProblemAgain_replacesItsReportWithAHigherCount() {
        repeat(6) { fail(TaskCode.OPEN_DOCUMENT) }

        assertEquals(listOf("document_failing 2"), desk.problems())
    }

    @Test
    fun googleNeedsHer_andSheReconnects_isNotAProblem() {
        book.opened()
        book.ended(TaskCode.LOAD_INBOX, Outcome.NEEDS_GOOGLE, null)
        book.ended(TaskCode.RECONNECT, Outcome.OK, null)
        comeBackLater()

        assertEquals(emptyList<String>(), desk.problems())
    }

    @Test
    fun googleNeedsHer_andSheGivesUp_isReportedOnceTheSessionIsOver() {
        book.opened()
        book.ended(TaskCode.LOAD_INBOX, Outcome.NEEDS_GOOGLE, null)
        assertTrue(book.left())
        desk.waitMinutes(4)
        book.opened()
        assertEquals("she was only briefly away", emptyList<String>(), desk.problems())

        comeBackLater()

        assertEquals(listOf("signed_out 1"), desk.problems())
    }

    @Test
    fun signInFailingInTwoSessions_isAProblem() {
        book.opened()
        repeat(4) { fail(TaskCode.SIGN_IN) }
        comeBackLater()
        assertEquals(emptyList<String>(), desk.problems())
        fail(TaskCode.SIGN_IN)
        comeBackLater()

        assertEquals(listOf("sign_in_failing 1"), desk.problems())
    }

    @Test
    fun aSessionCutShortByACrash_isClosedAtTheNextStart() {
        book.opened()
        book.ended(TaskCode.RESTORE, Outcome.NEEDS_GOOGLE, null)
        book.processStarted()

        assertEquals(listOf("signed_out 1"), desk.problems())
    }

    @Test
    fun oneFailedStart_isACrash_twoInADayAreMore() {
        book.crashed(listOf(crash(isStart = true)))
        assertEquals(listOf("crash 1"), desk.problems())
        book.crashed(listOf(crash(isStart = true)))

        assertEquals(listOf("crash 1", "start_failed 1"), desk.problems())
        assertEquals("2", desk.dailyReport().getValue("health").jsonObject.text("crashes"))
    }

    @Test
    fun crashesAfterTheFirstScreen_areNeverAFailureToStart() {
        book.crashed(List(3) { crash(isStart = false) })

        assertEquals(listOf("crash 3"), desk.problems())
    }

    @Test
    fun aCrashFoundDaysLater_isCountedOnTheDayItHappened() {
        book.opened()
        val note = crash(isStart = false)
        desk.files.appendCrash(note)
        desk.today = desk.today.plusDays(3)
        book.finishEarlierDays()
        book.opened()

        val (problems, daily) = desk.outbox().partition { it.text("kind") == "problem" }
        assertEquals("2027-01-10", problems.single().text("day"))
        assertEquals("2027-01-10", daily.single().text("day"))
        assertEquals("1", daily.single().getValue("health").jsonObject.text("crashes"))
    }

    @Test
    fun todaysFailedStarts_areLeftForTheNextStartToSee() {
        desk.files.appendCrash(crash(isStart = true))

        book.finishEarlierDays()

        assertEquals(1, desk.files.records.crashNotes().size)
    }

    @Test
    fun whatAndroidRemembers_countsOnce_andOnlyAfterSheAgreed() {
        val agreedAt = desk.nowMillis
        val exits = listOf(
            ExitNote(ExitKind.FREEZE, agreedAt - 1),
            ExitNote(ExitKind.FREEZE, agreedAt + 1),
            ExitNote(ExitKind.SYSTEM_KILL, agreedAt + 2),
        )
        repeat(2) { book.exits(exits) }

        assertEquals(listOf("freeze 1"), desk.problems())
        val health = desk.dailyReport().getValue("health").jsonObject
        assertEquals("1", health.text("freezes"))
        assertEquals("1", health.text("system_kills"))
    }
}
