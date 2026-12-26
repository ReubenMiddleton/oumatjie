package com.granify.app.sharing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashNoteTest {
    private val context = CrashContext().apply {
        isScreenDrawn = true
        screen = ScreenCode.SETTINGS
        lastTask = TaskCode.LOAD_INBOX
    }

    private fun Throwable.at(vararg places: Pair<String, String>) = apply {
        stackTrace = places.map { (type, method) -> StackTraceElement(type, method, "File.kt", 12) }.toTypedArray()
    }

    private fun noteOf(failure: Throwable) = crashNote(failure, context, "2027-01-10")

    @Test
    fun saysWhereItBroke_andNeverTheMessage() {
        val failure = IllegalStateException("Could not open Pension letter.pdf from gran@example.test").at(
            "androidx.compose.ui.node.LayoutNode" to "measure",
            "com.granify.app.ui.settings.SettingsScreenKt" to "SettingsScreen",
        )

        val note = noteOf(failure)

        assertEquals("java.lang.IllegalStateException", note.type)
        assertEquals(
            listOf(
                "androidx.compose.ui.node.LayoutNode.measure:12",
                "com.granify.app.ui.settings.SettingsScreenKt.SettingsScreen:12",
            ),
            note.at,
        )
        assertEquals("settings", note.screen)
        assertEquals("load_inbox", note.lastTask)
        assertFalse(note.toString().contains("Pension"))
        assertFalse(note.toString().contains("gran@"))
    }

    @Test
    fun withAMessageOpen_onlyTheKindOfCrashIsKept() {
        context.isMailOpen = true

        val note = noteOf(IllegalStateException().at("com.granify.app.ui.settings.SettingsScreenKt" to "Settings"))

        assertEquals(CrashNote("2027-01-10", isStart = false, type = "java.lang.IllegalStateException"), note)
    }

    @Test
    fun throughCodeThatHandlesMail_onlyTheKindOfCrashIsKept() {
        for (mailCode in listOf("com.granify.app.data.gmail.GmailMailRepository", "androidx.pdf.PdfLoader")) {
            val cause = IllegalStateException().at(mailCode to "load")
            val note = noteOf(RuntimeException(cause).at("android.app.ActivityThread" to "main"))

            assertEquals(CrashNote("2027-01-10", isStart = false, type = "java.lang.IllegalStateException"), note)
        }
    }

    @Test
    fun namesNoCodeItDoesNotKnow() {
        class Letter : Exception()

        val note = noteOf(object : Exception() {}.at("com.example.Letter" to "open", "java.util.List" to "get"))

        assertEquals(listOf("java.util.List.get:12"), note.at)
        assertTrue(noteOf(Letter().at()).at.isEmpty())
    }

    @Test
    fun aMethodNameMadeOfWords_isLeftOut() {
        assertTrue(noteOf(Exception().at("com.granify.app.A" to "Pension letter")).at.isEmpty())
    }

    @Test
    fun beforeTheFirstScreen_itIsAFailureToStart() {
        context.isScreenDrawn = false
        context.screen = null

        val note = noteOf(IllegalStateException().at("com.granify.app.di.AppContainer" to "<init>"))

        assertTrue(note.isStart)
        assertEquals(listOf("com.granify.app.di.AppContainer.<init>:12"), note.at)
        assertNull(note.screen)
    }
}
