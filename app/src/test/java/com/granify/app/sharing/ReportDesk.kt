package com.granify.app.sharing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal const val INSTALL = "0123456789abcdef0123456789abcdef"

/** The recorder's own parts on real files, with a clock that tests can move. */
internal class ReportDesk(val folder: File, isAgreed: Boolean = true) {
    var today: LocalDate = LocalDate.parse("2027-01-10")
    var nowMillis: Long = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val files = SharingFiles(folder)
    private val format = ReportFormat({ files.pairing()?.install.orEmpty() }, "0.1.0", 34) { false }
    val day = DayBook(files.records, files.outbox, format) { today }
    val book = ReportBook(files, day) { nowMillis }

    init {
        if (isAgreed) agree()
    }

    fun agree() = files.enable(Pairing(INSTALL, "k".repeat(43), nowMillis))

    fun waitMinutes(minutes: Long) {
        nowMillis += TimeUnit.MINUTES.toMillis(minutes)
    }

    fun outbox(): List<JsonObject> = files.outbox.items(today).map { Json.parseToJsonElement(it.body).jsonObject }

    fun problems(): List<String> =
        outbox().filter { it.text("kind") == "problem" }.map { "${it.text("problem")} ${it.text("repeats")}" }.sorted()

    /** Ends the day and returns its report, the newest one. */
    fun dailyReport(): JsonObject {
        today = today.plusDays(1)
        day.closeFinishedDay()
        return outbox().first { it.text("kind") == "daily" }
    }

    /** Everything kept on the phone, file names included. */
    fun everythingStored(): String = folder.walk().filter { it.isFile }.joinToString { it.name + "\n" + it.readText() }
}

internal fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

internal fun fixture(name: String): JsonObject {
    val file = checkNotNull(ReportDesk::class.java.getResource("/allowed/$name.json")) { "No example $name" }
    return Json.parseToJsonElement(file.readText()).jsonObject
}

/** Remembers what it was told, as short lines. */
internal class ListRecorder : Recorder {
    val lines = mutableListOf<String>()
    var isMailOpen = false
        private set
    var isDemo = false
        private set

    override fun began(task: TaskCode) = Unit

    override fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble?) {
        lines += listOfNotNull(task.wire, outcome.wire, trouble?.reason?.wire, trouble?.status).joinToString(" ")
    }

    override fun mailOpen(isOpen: Boolean) {
        isMailOpen = isOpen
    }

    override fun demo(isDemo: Boolean) {
        this.isDemo = isDemo
    }
}
