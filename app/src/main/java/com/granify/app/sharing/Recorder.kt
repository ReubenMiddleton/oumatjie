package com.granify.app.sharing

/**
 * What the rest of the app may tell the recorder: fixed codes, never text. Every call returns at
 * once, does nothing unless the reader has agreed to share reports, and never throws.
 */
interface Recorder {
    fun began(task: TaskCode)
    fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble? = null)

    /** While a message is open or opening, a crash report says only that there was a crash. */
    fun mailOpen(isOpen: Boolean)

    /** The demo is never recorded. */
    fun demo(isDemo: Boolean)
}

object NoRecorder : Recorder {
    override fun began(task: TaskCode) = Unit
    override fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble?) = Unit
    override fun mailOpen(isOpen: Boolean) = Unit
    override fun demo(isDemo: Boolean) = Unit
}
