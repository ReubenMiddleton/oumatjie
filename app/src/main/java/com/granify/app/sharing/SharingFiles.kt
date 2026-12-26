package com.granify.app.sharing

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** This phone's own key for the receiver. It can add or delete this phone's reports, never read them. */
@Serializable
internal data class Pairing(val install: String, val key: String, val enabledAtMillis: Long)

/**
 * Everything report sharing keeps on the phone, in one private folder. Plain files rather than
 * DataStore, because the crash handler has to read and write them at once, before anything else in
 * the app has started.
 *
 * Change or read several files together only inside [locked]. The crash handler is the exception:
 * it must never wait for a lock.
 */
internal class SharingFiles(root: File) {
    private val flag = File(root, "recording_enabled")
    private val asked = File(root, "asked")
    val past = PastKeys(root)
    val records = Records(root)
    val outbox = Outbox(root)

    /** The one switch. It exists only after the reader agreed and the setup code was accepted. */
    val isEnabled: Boolean get() = flag.exists()
    val hasBeenAsked: Boolean get() = asked.exists()

    @Synchronized
    fun <T> locked(block: SharingFiles.() -> T): T = block()

    fun pairing(): Pairing? = flag.readJson(Pairing.serializer())

    fun markAsked() = asked.replaceWith("")

    fun enable(pairing: Pairing) = locked {
        erase()
        flag.replaceWith(Pairing.serializer(), pairing)
    }

    /**
     * Stops recording and erases what was recorded. [thenDelete] asks for everything this phone ever
     * sent to be deleted as well. Moves files instead of writing them, so it works on a full phone.
     */
    fun stop(thenDelete: Boolean) = locked {
        try {
            pairing()?.let { past.keep(flag, it.install) }
            if (thenDelete) past.requestDeletion()
        } finally {
            // Whatever goes wrong, nothing more is recorded or sent.
            flag.delete()
            erase()
        }
    }

    private fun erase() {
        records.erase()
        outbox.erase()
    }

    /** Called by the crash handler, so it takes no lock and does as little as possible. */
    fun appendCrash(note: CrashNote) {
        if (isEnabled) records.appendCrash(note)
    }

    fun wasSent(item: OutboxItem) = locked { if (isEnabled) outbox.wasSent(item) }
}

/** What was counted since the last report. */
internal class Records(root: File) {
    private val state = File(root, "state.json")
    private val crashes = File(root, "crashes.jsonl")
    private val recorderOff = File(root, "recorder_off")

    fun readState(): BookState = state.readJson(BookState.serializer()) ?: BookState()

    fun writeState(value: BookState) = state.replaceWith(BookState.serializer(), value)

    fun appendCrash(note: CrashNote) {
        if (crashes.length() > MAX_CRASH_BYTES) return
        crashes.appendText(Json.encodeToString(CrashNote.serializer(), note) + "\n")
    }

    /** A line cut short by the crash itself is skipped. */
    fun crashNotes(): List<CrashNote> = if (crashes.exists()) {
        crashes.readLines().mapNotNull { line ->
            runCatching { Json.decodeFromString(CrashNote.serializer(), line) }.getOrNull()
        }
    } else {
        emptyList()
    }

    fun clearCrashNotes() {
        crashes.delete()
    }

    /** The recorder switched itself off in this version of the app. A later version tries again. */
    fun isRecorderOff(version: String): Boolean = recorderOff.exists() && recorderOff.readText() == version

    fun switchRecorderOff(version: String) = recorderOff.replaceWith(version)

    fun erase() = listOf(state, crashes, recorderOff).forEach { it.delete() }

    private companion object {
        const val MAX_CRASH_BYTES = 32_768L
    }
}
