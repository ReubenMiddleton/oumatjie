package com.granify.app.sharing

import java.time.LocalDate

/** Writes down a crash in the moment it happens. */
internal class CrashHandler(private val files: SharingFiles, private val context: CrashContext) {
    private var isInstalled = false

    @Synchronized
    fun install() {
        if (isInstalled) return
        isInstalled = true
        val androidsOwn = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            // Whatever goes wrong here, Android must still get to handle the crash.
            runCatching {
                if (!context.isDemo) files.appendCrash(crashNote(failure, context, LocalDate.now().toString()))
            }
            androidsOwn?.uncaughtException(thread, failure)
        }
    }
}
