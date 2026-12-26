package com.granify.app.sharing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The receiver's own tests read the same examples, so the two sides cannot drift apart. */
class ReportFormatTest {
    private fun format(isStorageLow: Boolean = false) = ReportFormat({ INSTALL }, "0.1.0", 34) { isStorageLow }

    @Test
    fun daily_matchesWhatTheReceiverAccepts() {
        val quiet = BookState(day = "2027-01-10", health = mapOf("starts" to 1))
        val busy = BookState(
            day = "2027-01-10",
            health = mapOf("starts" to 3, "freezes" to 1, "frozen_frames" to 2),
            tasks = mapOf(
                "restore" to TaskCounts(mapOf("ok" to 2), mapOf("failed" to mapOf("offline" to 1))),
                "load_inbox" to TaskCounts(mapOf("ok" to 4), mapOf("incomplete" to mapOf("google" to 1))),
                "open_message" to TaskCounts(mapOf("abandoned" to 1)),
            ),
            googleStatus = mapOf("503" to 1),
        )

        assertEquals(fixture("daily-quiet"), format().daily(quiet))
        assertEquals(fixture("daily-busy"), format(isStorageLow = true).daily(busy))
    }

    @Test
    fun problem_matchesWhatTheReceiverAccepts() {
        val note = CrashNote(
            day = "2027-01-10",
            isStart = false,
            type = "java.lang.IllegalStateException",
            at = listOf(
                "androidx.compose.ui.node.LayoutNode.measure:120",
                "com.granify.app.ui.settings.SettingsScreenKt.SettingsScreen\$lambda\$4:88",
            ),
            screen = "settings",
            lastTask = "load_inbox",
        )
        val withheld = CrashNote("2027-01-10", isStart = false, type = "java.lang.IllegalStateException")

        fun crash(repeats: Int, note: CrashNote) = format().problem(note.day, ProblemCode.CRASH, repeats, note, null)
        assertEquals(fixture("problem-crash"), crash(2, note))
        assertEquals(fixture("problem-crash-withheld"), crash(1, withheld))
    }

    @Test
    fun everyReport_canBeShownInPlainWords() {
        assertEquals(
            listOf(
                "About 10 January 2027",
                "Oumatjie was opened 3 times.",
                "It stopped working once.",
                "It was slow to respond 2 times.",
                "The phone is almost full.",
                "Checking your account: worked 2 times, not finished once.",
                "Getting your mail: worked 4 times, not finished once.",
                "Opening a message: worked 0 times, not finished once.",
                "Oumatjie version 0.1.0, Android level 34.",
            ),
            inPlainWords(fixture("daily-busy").toString()),
        )
        val problems = ProblemCode.entries.map { code ->
            checkNotNull(inPlainWords(format().problem("2027-01-10", code, 1, null, null).toString()))[1]
        }
        assertEquals("each problem has its own sentence", problems.size, problems.toSet().size)
        assertTrue(problems.none { it.contains('_') })
        assertNull(inPlainWords("not a report"))
    }
}
