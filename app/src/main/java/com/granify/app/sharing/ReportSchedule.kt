package com.granify.app.sharing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.granify.app.OumatjieApplication
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * When reports are sent. WorkManager waits for a connection and survives restarts. It is looked up
 * only when needed: it does not start with the app, so it cannot be a reason for the app not to.
 */
internal class ReportSchedule(private val context: Context) {
    // Not in the constructor: this exists before the application context does.
    private val work get() = WorkManager.getInstance(context.applicationContext)

    /** For problems, stops and deletions. Takes over from an attempt that is waiting to try again. */
    fun now() = enqueue(NOW, Duration.ZERO, ExistingWorkPolicy.REPLACE)

    /** At the start of the app, in case what is waiting has lost its job. */
    fun ifNotPlanned() = enqueue(NOW, Duration.ZERO, ExistingWorkPolicy.KEEP)

    /** Tonight, once the day is over and its counts are final. */
    fun daily() {
        val today = LocalDate.now()
        val afterMidnight = today.plusDays(1).atTime(DAILY_TIME)
        // Named by day: one that is still waiting for a connection must not stand in for the next.
        enqueue("send-report-$today", Duration.between(LocalDateTime.now(), afterMidnight), ExistingWorkPolicy.KEEP)
    }

    private fun enqueue(name: String, delay: Duration, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<SendReportsWorker>()
            .addTag(TAG)
            .setInitialDelay(delay)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
            .build()
        work.enqueueUniqueWork(name, policy, request)
    }

    fun sessionEnd() {
        val request = OneTimeWorkRequestBuilder<EndSessionWorker>()
            .addTag(TAG)
            .setInitialDelay(Duration.ofMillis(ReportBook.SESSION_GAP_MILLIS))
            .build()
        work.enqueueUniqueWork(SESSION_END, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancelSessionEnd() {
        work.cancelUniqueWork(SESSION_END)
    }

    fun cancel() {
        work.cancelAllWorkByTag(TAG)
    }

    private companion object {
        const val NOW = "send-reports-now"
        const val TAG = "report-sharing"
        const val SESSION_END = "end-session"
        const val RETRY_MINUTES = 10L
        val DAILY_TIME: LocalTime = LocalTime.of(0, 30)
    }
}

internal class SendReportsWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val sharing = (applicationContext as OumatjieApplication).sharing
        return when {
            sharing.deliver() -> Result.success()
            // What she asked to be deleted is tried until it is. Reports go along with the next job.
            sharing.isReceiverToBeTold || runAttemptCount < MAX_RETRIES -> Result.retry()
            else -> Result.failure()
        }
    }

    private companion object {
        const val MAX_RETRIES = 4
    }
}

internal class EndSessionWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        (applicationContext as OumatjieApplication).sharing.appRecorder.endSession()
        return Result.success()
    }
}
