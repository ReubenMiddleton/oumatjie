package com.granify.app.sharing

import java.io.File
import java.time.LocalDate

/** One report waiting to be sent. */
internal data class OutboxItem(val file: File, val body: String)

/** Reports waiting to be sent, and a copy of the last one that was. */
internal class Outbox(root: File) {
    private val folder = File(root, "outbox")
    private val latest = File(root, "latest.json")

    fun put(name: String, body: String) = File(folder, name).replaceWith(body)

    /** Problems first. Those that waited [KEEP_DAYS] days are dropped. */
    fun items(today: LocalDate): List<OutboxItem> {
        val oldest = today.minusDays(KEEP_DAYS).toString()
        val (kept, expired) = folder.files()
            .partition { it.name.substringAfter('-').take(DAY_LENGTH) >= oldest }
        expired.forEach { it.delete() }
        return kept.sortedByDescending { it.name }.map { OutboxItem(it, it.readText()) }
    }

    fun hasAny(prefix: String): Boolean = folder.list().orEmpty().any { it.startsWith(prefix) }

    /** Keeps the item when it was rewritten with newer counts while it was being sent. */
    fun wasSent(item: OutboxItem) {
        if (!item.file.exists()) return
        latest.replaceWith(item.body)
        if (item.file.readText() == item.body) item.file.delete()
    }

    fun latestSent(): String? = latest.takeIf { it.exists() }?.readText()

    fun erase() {
        latest.delete()
        folder.deleteRecursively()
    }

    private companion object {
        const val KEEP_DAYS = 14L
        const val DAY_LENGTH = 10
    }
}
