package com.granify.app.sharing

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** Android's own notes on how this app last ended. They exist from Android 11 on. */
internal class ExitHistory(private val context: Context) {
    private val activityManager get() = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    fun recent(): List<ExitNote> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return activityManager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXITS)
            .filter { it.processName == context.packageName }
            .filterNot { it.processStateSummary?.contentEquals(DEMO_MARK) == true }
            .mapNotNull { exit -> kindOf(exit)?.let { ExitNote(it, exit.timestamp) } }
    }

    /** Android hands this mark back with its note, so that one from the demo can be left out. */
    fun markDemo(isDemo: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching { activityManager.setProcessStateSummary(if (isDemo) DEMO_MARK else null) }
    }

    /** Android closing an app nobody is looking at is normal, so only visible ones count. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun kindOf(exit: ApplicationExitInfo): ExitKind? {
        val wasVisible = exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        return when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> ExitKind.FREEZE
            ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitKind.NATIVE_CRASH
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            -> ExitKind.SYSTEM_KILL.takeIf { wasVisible }
            else -> null
        }
    }

    private companion object {
        const val MAX_EXITS = 16
        val DEMO_MARK = byteArrayOf(1)
    }
}
