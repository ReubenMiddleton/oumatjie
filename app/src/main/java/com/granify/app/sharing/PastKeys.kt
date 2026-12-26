package com.granify.app.sharing

import java.io.File

/**
 * Keys from times this phone shared before. They are the only way to have those reports deleted.
 * The folder a key is in says what the receiver still has to be told.
 */
internal class PastKeys(root: File) {
    private val stopped = File(root, "stopped")
    private val told = File(root, "told")
    private val deletions = File(root, "deletions")

    /** True when reports were sent that the reader can still have deleted. */
    val hasAny: Boolean get() = (stopped.files() + told.files()).isNotEmpty()

    @Synchronized
    fun keep(file: File, install: String) = file.moveInto(stopped, install)

    @Synchronized
    fun requestDeletion() = (stopped.files() + told.files()).forEach { it.moveInto(deletions, it.name) }

    fun pendingStops(): List<Pairing> = stopped.pairings()

    fun pendingDeletions(): List<Pairing> = deletions.pairings()

    /** She may have asked for a deletion since, and that must not get lost. */
    @Synchronized
    fun stopConfirmed(pairing: Pairing) {
        File(stopped, pairing.install).takeIf { it.exists() }?.moveInto(told, pairing.install)
    }

    fun deletionConfirmed(pairing: Pairing) {
        File(deletions, pairing.install).delete()
    }

    private fun File.pairings() = files().mapNotNull { it.readJson(Pairing.serializer()) }
}
