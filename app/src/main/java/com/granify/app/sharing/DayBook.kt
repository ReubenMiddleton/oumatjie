package com.granify.app.sharing

import java.time.LocalDate

/** Keeps the counts on the day they happened, and turns days and problems into reports. */
internal class DayBook(
    private val records: Records,
    private val outbox: Outbox,
    private val format: ReportFormat,
    private val clock: () -> LocalDate,
) {
    val today: String get() = clock().toString()
    private var hasNewProblem = false

    /** True once after each problem, which is then worth sending straight away. */
    fun takeNewProblem(): Boolean = hasNewProblem.also { hasNewProblem = false }

    /** Closes a day that is over by putting its report in the outbox. */
    fun closeFinishedDay() {
        val state = records.readState()
        if (state.day != null && state.day != today) closeDay(state)
    }

    private fun closeDay(state: BookState): BookState {
        outbox.put("daily-${state.day}", format.daily(state).toString())
        val next = state.copy(
            day = null,
            health = emptyMap(),
            tasks = emptyMap(),
            googleStatus = emptyMap(),
            problems = emptyMap(),
            failedStarts = 0,
        )
        records.writeState(next)
        return next
    }

    /**
     * Every change goes through here, so counts always land on the day they happened. Something that
     * comes to light once its day [on] has made way for a later one is counted on that later day.
     */
    fun change(on: String = today, update: (BookState) -> BookState) {
        val stored = records.readState()
        val current = if (stored.day != null && stored.day < on) closeDay(stored) else stored
        records.writeState(update(current.copy(day = current.day ?: on)))
    }

    /** The same problem on the same day replaces its earlier report, with a higher count. */
    fun problem(code: ProblemCode, note: CrashNote? = null, status: Int? = null, on: String = today) {
        val id = listOfNotNull(code.wire, note?.type, note?.at?.firstOrNull()).joinToString("|")
        change(on) { it.copy(problems = it.problems.plusCount(id)) }
        val report = format.problem(on, code, records.readState().problems.getValue(id), note, status)
        // Named by a hash because the id can hold characters a file name cannot.
        outbox.put("$PROBLEM$on-${code.wire}-${Integer.toHexString(id.hashCode())}", report.toString())
        hasNewProblem = true
    }

    companion object {
        const val PROBLEM = "problem-"
    }
}
