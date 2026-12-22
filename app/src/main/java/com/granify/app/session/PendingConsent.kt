package com.granify.app.session

import java.util.UUID

/** What the navigation layer must do with the consent key it currently sees. */
enum class ConsentStep {
    /** First sight of this key: register a callback and open Google's screen. */
    Launch,

    /**
     * Google's screen is already open for this key, but the activity was recreated (rotation):
     * register the callback again so its result can arrive, and open nothing.
     */
    Reattach,

    /** The key belongs to an attempt that is over. */
    Ignore,
}

/**
 * Pairs Google's consent screen with the attempt that opened it. Every launch has a fresh key and
 * each key is good for exactly one result, so a late or repeated result can never be taken for a
 * newer attempt's.
 */
internal class PendingConsent(private val owns: (AuthAttempt) -> Boolean) {
    private class Entry(val key: String, val attempt: AuthAttempt, var isLaunched: Boolean = false)

    private var entry: Entry? = null

    fun open(attempt: AuthAttempt): String {
        val key = UUID.randomUUID().toString()
        entry = Entry(key, attempt)
        return key
    }

    fun step(key: String): ConsentStep {
        val current = current(key)
        return when {
            current == null -> ConsentStep.Ignore
            current.isLaunched -> ConsentStep.Reattach
            else -> ConsentStep.Launch.also { current.isLaunched = true }
        }
    }

    /** Consumes the key. Null when it is unknown, already used, or its attempt was superseded. */
    fun take(key: String): AuthAttempt? = current(key)?.attempt?.also { entry = null }

    private fun current(key: String): Entry? = entry?.takeIf { it.key == key && owns(it.attempt) }
}
