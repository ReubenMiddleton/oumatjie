package com.granify.app.sharing

import kotlinx.serialization.Serializable

@Serializable
internal data class TaskCounts(
    /** Ok, cancelled, needs_google and abandoned. */
    val plain: Map<String, Int> = emptyMap(),
    /** Failed and incomplete, each split by reason. */
    val byReason: Map<String, Map<String, Int>> = emptyMap(),
)

/** One day's counts, plus the few things that have to be remembered from one day to the next. */
@Serializable
internal data class BookState(
    /** Null when nothing has been recorded since the last daily report. */
    val day: String? = null,
    val health: Map<String, Int> = emptyMap(),
    val tasks: Map<String, TaskCounts> = emptyMap(),
    val googleStatus: Map<String, Int> = emptyMap(),
    /** How often each problem happened today. */
    val problems: Map<String, Int> = emptyMap(),
    val failedStarts: Int = 0,
    /** Failures in a row, by task. */
    val streaks: Map<String, Int> = emptyMap(),
    val isGoogleNeeded: Boolean = false,
    val hasSignInFailed: Boolean = false,
    val signInFailingSessions: Int = 0,
    val isSessionOpen: Boolean = false,
    val leftAtMillis: Long? = null,
    val lastExitMillis: Long = 0,
)

internal fun BookState.count(name: String, by: Int = 1) = copy(health = health.plusCount(name, by))

/** [trouble] says why when [outcome] is a failure. */
internal fun BookState.count(task: TaskCode, outcome: Outcome, trouble: Trouble): BookState {
    val before = tasks[task.wire] ?: TaskCounts()
    val after = if (outcome == Outcome.FAILED || outcome == Outcome.INCOMPLETE) {
        val reasons = before.byReason[outcome.wire].orEmpty().plusCount(trouble.reason.wire)
        before.copy(byReason = before.byReason + (outcome.wire to reasons))
    } else {
        before.copy(plain = before.plain.plusCount(outcome.wire))
    }
    val statuses = trouble.status?.let { googleStatus.plusCount(it.toString()) } ?: googleStatus
    return copy(tasks = tasks + (task.wire to after), googleStatus = statuses)
}

/** Remembers whether this session still has a sign-in to put right. */
internal fun BookState.followSignIn(task: TaskCode, outcome: Outcome, reason: FailureReason): BookState {
    val isSignIn = task in SIGN_IN_TASKS
    return when {
        outcome == Outcome.NEEDS_GOOGLE -> copy(isGoogleNeeded = true)
        isSignIn && outcome == Outcome.OK ->
            copy(isGoogleNeeded = false, hasSignInFailed = false, signInFailingSessions = 0)
        isSignIn && outcome == Outcome.FAILED && reason != FailureReason.OFFLINE -> copy(hasSignInFailed = true)
        else -> this
    }
}

internal fun Map<String, Int>.plusCount(name: String, by: Int = 1) = this + (name to (this[name] ?: 0) + by)

private val SIGN_IN_TASKS = setOf(TaskCode.SIGN_IN, TaskCode.RESTORE, TaskCode.RECONNECT)
