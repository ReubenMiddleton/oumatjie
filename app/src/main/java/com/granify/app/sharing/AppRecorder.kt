package com.granify.app.sharing

import android.content.Context
import com.granify.app.BuildConfig
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Records what happens in the app. It must never slow the app down or break it: work happens on
 * one background thread with a short queue, a full queue drops records, and a fault in here is
 * swallowed. Three faults in a row switch it off until the next version of the app.
 */
internal class AppRecorder(
    context: Context,
    private val files: SharingFiles,
    private val book: ReportBook,
    private val crashContext: CrashContext,
    private val crashHandler: CrashHandler,
    private val schedule: ReportSchedule,
) : Recorder {
    private val exits = ExitHistory(context)
    private val droppedRecords = AtomicInteger()
    private val faults = AtomicInteger()
    private val background = ThreadPoolExecutor(
        1,
        1,
        IDLE_SECONDS,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(QUEUE_SIZE),
    ) { _, _ -> droppedRecords.incrementAndGet() }.apply { allowCoreThreadTimeOut(true) }

    /** Called as the app starts, before any screen, and with [isAppOpen] when sharing is switched on inside it. */
    fun start(isAppOpen: Boolean = false) {
        if (!files.isEnabled) return
        crashHandler.install()
        record {
            if (isAppOpen) {
                opened()
            } else {
                // What ended the last run comes first, so that it lands on its own day.
                finishEarlierDays()
                exits(exits.recent())
                processStarted()
            }
        }
        plan { daily() }
    }

    override fun began(task: TaskCode) {
        crashContext.lastTask = task
    }

    override fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble?) = record { ended(task, outcome, trouble) }

    override fun mailOpen(isOpen: Boolean) {
        crashContext.isMailOpen = isOpen
    }

    override fun demo(isDemo: Boolean) {
        crashContext.isDemo = isDemo
        if (files.isEnabled) exits.markDemo(isDemo)
    }

    /** Blocking; called by the background job. Does nothing when the reader came back just before. */
    fun endSession() = runGuarded { if (hasLeft) endSession() }

    fun record(change: ReportBook.() -> Unit) {
        if (!files.isEnabled || crashContext.isDemo) return
        background.execute { runGuarded(change) }
    }

    /** In the background too: setting up WorkManager takes a moment, and it can fail on a full phone. */
    fun plan(change: ReportSchedule.() -> Unit) {
        if (files.isEnabled) background.execute { runCatching { schedule.change() } }
    }

    private fun runGuarded(change: ReportBook.() -> Unit) {
        runCatching {
            files.locked {
                if (!isEnabled || records.isRecorderOff(BuildConfig.VERSION_NAME)) return@locked
                droppedRecords.getAndSet(0).takeIf { it > 0 }?.let { book.count("dropped", it) }
                book.change()
            }
        }.onSuccess { faults.set(0) }.onFailure {
            if (faults.incrementAndGet() == MAX_FAULTS) runCatching { switchOff() }
        }
        runCatching { if (book.day.takeNewProblem()) schedule.now() }
    }

    private fun switchOff() = files.locked {
        if (!isEnabled) return@locked
        records.switchRecorderOff(BuildConfig.VERSION_NAME)
        book.day.problem(ProblemCode.RECORDER_OFF)
    }

    private companion object {
        const val QUEUE_SIZE = 64
        const val IDLE_SECONDS = 30L
        const val MAX_FAULTS = 3
    }
}
