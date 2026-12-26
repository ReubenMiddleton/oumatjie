package com.granify.app.sharing

import android.app.Application
import android.content.Context
import android.os.Build
import com.granify.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread

/** Who receives the reports. Set when the app is built (docs/SETUP.md); without it nothing is ever offered. */
data class SharingOwner(
    /** The name she knows them by. */
    val name: String,
    /** Full name, address and contact details, which the law says she must be given. */
    val contact: String,
)

data class SharingState(
    val isOn: Boolean = false,
    val hasBeenAsked: Boolean = false,
    /** A deletion is waiting for an internet connection. */
    val isDeleting: Boolean = false,
    /** Sharing is off, but reports from before can still be deleted. */
    val hasEarlierReports: Boolean = false,
    /** The last report that was sent, in plain words. */
    val latestReport: List<String>? = null,
)

/**
 * Report sharing: the reader's choice, and everything that follows from it. Off until they agree
 * and the setup code is accepted. See docs/DECISIONS.md, "Problem reports".
 *
 * Created before the rest of the app, so the constructor only looks at two small files.
 */
class Sharing(context: Context) {
    private val files = SharingFiles(File(context.filesDir, "sharing"))
    private val sender = ReportSender(BuildConfig.REPORT_URL)
    private val format = ReportFormat(
        install = { files.pairing()?.install.orEmpty() },
        appVersion = BuildConfig.VERSION_NAME,
        androidLevel = Build.VERSION.SDK_INT,
        isStorageLow = { context.filesDir.usableSpace < LOW_STORAGE_BYTES },
    )
    private val day = DayBook(files.records, files.outbox, format, LocalDate::now)
    private val book = ReportBook(files, day, System::currentTimeMillis)
    private val delivery = Delivery(files, book, sender)
    private val crashContext = CrashContext()
    private val schedule = ReportSchedule(context)
    private val crashHandler = CrashHandler(files, crashContext)

    /** Kept apart from the file, which cannot be written on a full phone. */
    @Volatile private var wasAskedNow = false

    internal val appRecorder = AppRecorder(context, files, book, crashContext, crashHandler, schedule)

    val recorder: Recorder get() = appRecorder

    /** Null when this build has nobody to send reports to. Nothing is offered then. */
    val owner: SharingOwner? = SharingOwner(BuildConfig.REPORT_OWNER, BuildConfig.REPORT_CONTACT)
        .takeIf { it.name.isNotBlank() && it.contact.isNotBlank() && BuildConfig.REPORT_URL.isNotBlank() }

    // Read at once: a question that was already answered must not flash up while this loads.
    private val _state = MutableStateFlow(SharingState(isOn = files.isEnabled, hasBeenAsked = files.hasBeenAsked))
    val state: StateFlow<SharingState> = _state.asStateFlow()

    /**
     * Call before anything else in the app starts. Catches crashes from here on. If the app keeps
     * crashing before its first screen, this is also the only moment a report can still get out,
     * so it is worth holding the start up for a few seconds.
     */
    fun beforeAppStarts() {
        if (!files.isEnabled) return
        crashHandler.install()
        val isStuck = runCatching {
            files.records.crashNotes().count { it.isStart } >= ReportBook.FAILED_STARTS ||
                files.outbox.hasAny(DayBook.PROBLEM + day.today + "-" + ProblemCode.START_FAILED.wire)
        }.getOrDefault(false)
        if (isStuck) thread(isDaemon = true) { runCatching { deliver() } }.join(RESCUE_MILLIS)
    }

    /** Call on the main thread while the app starts: its first screen may open right after. */
    fun onAppStarting(application: Application) {
        appRecorder.start()
        application.registerActivityLifecycleCallbacks(ActivityWatcher(appRecorder))
        thread {
            refresh()
            runCatching { if (isReceiverToBeTold) schedule.ifNotPlanned() }
        }
    }

    /** From now on a crash is an ordinary one, not a failure to start. */
    fun onScreenDrawn() {
        if (crashContext.isScreenDrawn) return
        crashContext.isScreenDrawn = true
        appRecorder.record { files.records.crashNotes().takeIf { it.isNotEmpty() }?.let(::crashed) }
    }

    fun showing(screen: ScreenCode?) {
        crashContext.screen = screen
    }

    /** The reader has seen the question. It is never asked again; Settings still offers it. */
    suspend fun markAsked() = onDisk {
        wasAskedNow = true
        files.markAsked()
    }

    suspend fun pair(code: String): PairResult = withContext(Dispatchers.IO) {
        val answer = sender.pair(code, CONSENT_WORDING, LocalDate.now().toString())
            .getOrElse { return@withContext PairResult.Unreachable }
            ?: return@withContext PairResult.WrongCode
        // She may have left the screen while waiting, which means no.
        val pairing = Pairing(answer.install, answer.key, System.currentTimeMillis())
        val isOn = isActive && runCatching { files.enable(pairing) }.isSuccess
        if (isOn) {
            wasAskedNow = true
            runCatching { files.markAsked() }
            appRecorder.start(isAppOpen = true)
        } else {
            sender.delete(answer.key)
        }
        refresh()
        if (isOn) PairResult.Connected else PairResult.Unreachable
    }

    suspend fun stop(thenDelete: Boolean) = onDisk {
        try {
            files.stop(thenDelete)
        } finally {
            schedule.cancel()
            if (isReceiverToBeTold) schedule.now()
        }
    }

    internal val isReceiverToBeTold: Boolean
        get() = files.past.pendingDeletions().isNotEmpty() || files.past.pendingStops().isNotEmpty()

    /** Sends what is waiting. Blocking. Returns false when something has to be tried again later. */
    internal fun deliver(): Boolean = delivery.run().also { refresh() }

    private suspend fun onDisk(change: () -> Unit) = withContext(Dispatchers.IO) {
        // A full phone must not turn an answer into a crash.
        runCatching(change)
        refresh()
    }

    @Synchronized
    private fun refresh() {
        _state.value = SharingState(
            isOn = files.isEnabled,
            hasBeenAsked = wasAskedNow || files.hasBeenAsked,
            isDeleting = files.past.pendingDeletions().isNotEmpty(),
            hasEarlierReports = files.past.hasAny,
            latestReport = files.outbox.latestSent()?.let(::inPlainWords),
        )
    }

    companion object {
        /** Raise this whenever the question she is asked changes, so it is on record which one she answered. */
        const val CONSENT_WORDING = 1
        private const val LOW_STORAGE_BYTES = 500_000_000L
        private const val RESCUE_MILLIS = 3_000L
    }
}
