package com.granify.app.sharing

import java.time.LocalDate

/** Sends everything that is waiting. Blocking. */
internal class Delivery(
    private val files: SharingFiles,
    private val book: ReportBook,
    private val sender: ReportSender,
    private val today: () -> LocalDate = LocalDate::now,
) {
    /** False when something has to be tried again later. */
    fun run(): Boolean {
        val isAllTold = tellReceiver()
        val pairing = files.pairing() ?: return isAllTold
        closeCounts()
        val isAllSent = files.locked { outbox.items(today()) }.all { send(it, pairing) }
        return isAllTold && isAllSent
    }

    /** Passes on deletions and stops. One that fails does not hold up the others. */
    private fun tellReceiver(): Boolean {
        val past = files.past
        past.pendingDeletions().filter { sender.delete(it.key) }.forEach(past::deletionConfirmed)
        past.pendingStops().filter { sender.stopped(it.key) }.forEach(past::stopConfirmed)
        return past.pendingDeletions().isEmpty() && past.pendingStops().isEmpty()
    }

    /** A fault while counting must not hold back what is already waiting. */
    private fun closeCounts() = runCatching {
        files.locked {
            if (!isEnabled) return@locked
            records.crashNotes().takeIf { it.isNotEmpty() }?.let(book::crashed)
            book.day.closeFinishedDay()
        }
    }

    /** False when there is no point in trying the rest now. */
    private fun send(item: OutboxItem, pairing: Pairing): Boolean {
        // She may have stopped sharing while an earlier one was on its way.
        if (files.pairing() != pairing) return true
        val result = sender.send(item.body, pairing.key)
        when (result) {
            SendResult.SENT -> files.wasSent(item)
            SendResult.REFUSED -> item.file.delete()
            SendResult.KEY_CANCELLED -> files.locked { if (pairing() == pairing) stop(thenDelete = false) }
            SendResult.TRY_LATER -> Unit
        }
        return result != SendResult.TRY_LATER
    }
}
