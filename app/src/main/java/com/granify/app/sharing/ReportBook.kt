package com.granify.app.sharing

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** A freeze, native crash or system kill that Android itself wrote down. */
internal enum class ExitKind { FREEZE, NATIVE_CRASH, SYSTEM_KILL }

internal data class ExitNote(val kind: ExitKind, val atMillis: Long)

/**
 * Decides what is worth counting and what is a problem. Everything here works on codes and numbers.
 * It is plain Kotlin without Android, and runs inside [SharingFiles.locked].
 */
internal class ReportBook(private val files: SharingFiles, val day: DayBook, private val nowMillis: () -> Long) {
    private val records = files.records

    /** False when the reader is in the app, or came back in time. */
    val hasLeft: Boolean get() = records.readState().leftAtMillis != null

    /** A session still open now was cut short by a crash or by Android, so it never got to say it ended. */
    fun processStarted() {
        val state = records.readState()
        if (state.isSessionOpen && state.leftAtMillis == null) endSession()
    }

    fun opened() {
        val left = records.readState().leftAtMillis
        if (left != null && nowMillis() - left >= SESSION_GAP_MILLIS) endSession()
        day.change { state ->
            val opened = if (state.isSessionOpen) state else state.count("starts")
            opened.copy(isSessionOpen = true, leftAtMillis = null)
        }
    }

    /** Returns true when the end of this session has something to say, so it is worth waking up for. */
    fun left(): Boolean {
        day.change { it.copy(leftAtMillis = nowMillis()) }
        return records.readState().run { isGoogleNeeded || hasSignInFailed }
    }

    /** The reader has been away long enough for this to be over. */
    fun endSession() {
        val state = records.readState()
        if (!state.isSessionOpen) return
        val failing = if (state.hasSignInFailed) state.signInFailingSessions + 1 else state.signInFailingSessions
        day.change {
            it.copy(
                isSessionOpen = false,
                leftAtMillis = null,
                isGoogleNeeded = false,
                hasSignInFailed = false,
                signInFailingSessions = failing,
            )
        }
        if (state.isGoogleNeeded) day.problem(ProblemCode.SIGNED_OUT)
        if (state.hasSignInFailed && failing >= SIGN_IN_SESSIONS) day.problem(ProblemCode.SIGN_IN_FAILING)
    }

    fun ended(task: TaskCode, outcome: Outcome, trouble: Trouble?) {
        val known = trouble ?: Trouble.Unknown
        day.change { it.count(task, outcome, known).followSignIn(task, outcome, known.reason) }
        FAILING_PROBLEMS[task]?.let { followStreak(it, task, outcome, trouble) }
    }

    /** A failure without a connection says nothing either way. */
    private fun followStreak(problem: ProblemCode, task: TaskCode, outcome: Outcome, trouble: Trouble?) {
        val before = records.readState().streaks[task.wire] ?: 0
        val streak = when (outcome) {
            Outcome.OK -> 0
            Outcome.FAILED, Outcome.INCOMPLETE -> if (trouble?.reason == FailureReason.OFFLINE) before else before + 1
            else -> before
        }
        val isFailing = streak >= STREAK
        day.change { it.copy(streaks = it.streaks + (task.wire to if (isFailing) 0 else streak)) }
        if (isFailing) day.problem(problem, status = trouble?.status)
    }

    /** Reports crashes the handler wrote down. Two failed starts in a day are one bigger problem. */
    fun crashed(notes: List<CrashNote>) {
        for (note in notes) {
            day.change(note.day) { state ->
                state.count("crashes").copy(failedStarts = state.failedStarts + if (note.isStart) 1 else 0)
            }
            val isStartFailing = note.isStart && records.readState().failedStarts >= FAILED_STARTS
            day.problem(if (isStartFailing) ProblemCode.START_FAILED else ProblemCode.CRASH, note, on = note.day)
        }
        records.clearCrashNotes()
    }

    /**
     * Counts crashes from earlier days on the day they happened. Today's wait until the app has
     * drawn a screen: they are how the next start knows that it keeps failing.
     */
    fun finishEarlierDays() {
        val notes = records.crashNotes()
        if (notes.any { it.day < day.today }) crashed(notes)
    }

    /** Ignores anything Android wrote down before the reader agreed, or that was counted already. */
    fun exits(notes: List<ExitNote>) {
        val after = maxOf(records.readState().lastExitMillis, files.pairing()?.enabledAtMillis ?: Long.MAX_VALUE)
        for (note in notes.filter { it.atMillis > after }.sortedBy { it.atMillis }) {
            val counter = when (note.kind) {
                ExitKind.FREEZE -> "freezes"
                ExitKind.NATIVE_CRASH -> "crashes"
                ExitKind.SYSTEM_KILL -> "system_kills"
            }
            val on = Instant.ofEpochMilli(note.atMillis).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            day.change(on) { it.count(counter).copy(lastExitMillis = note.atMillis) }
            when (note.kind) {
                ExitKind.FREEZE -> day.problem(ProblemCode.FREEZE, on = on)
                ExitKind.NATIVE_CRASH -> day.problem(ProblemCode.CRASH, on = on)
                ExitKind.SYSTEM_KILL -> Unit
            }
        }
    }

    /** Adds to one of the plain counters, such as "frozen_frames". */
    fun count(name: String, by: Int = 1) = day.change { it.count(name, by) }

    companion object {
        val SESSION_GAP_MILLIS: Long = TimeUnit.MINUTES.toMillis(5)
        const val FAILED_STARTS = 2
        private const val STREAK = 3
        private const val SIGN_IN_SESSIONS = 2
        private val FAILING_PROBLEMS = mapOf(
            TaskCode.LOAD_INBOX to ProblemCode.INBOX_FAILING,
            TaskCode.OPEN_MESSAGE to ProblemCode.MESSAGE_FAILING,
            TaskCode.OPEN_DOCUMENT to ProblemCode.DOCUMENT_FAILING,
        )
    }
}
