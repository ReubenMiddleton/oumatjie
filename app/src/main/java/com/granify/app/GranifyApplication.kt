package com.granify.app

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import com.granify.app.data.attachments.AttachmentCache
import com.granify.app.di.AppContainer
import com.granify.app.sharing.Sharing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class OumatjieApplication :
    Application(),
    Configuration.Provider {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Created when first needed, so a fault in it cannot stop a problem report from being sent. */
    val container: AppContainer by lazy { AppContainer(this) }

    lateinit var sharing: Sharing
        private set

    /** WorkManager starts when it is first used, not with the app (AndroidManifest.xml). */
    override val workManagerConfiguration: Configuration get() = Configuration.Builder()
        // Without this, a full phone would crash the app from inside WorkManager.
        .setInitializationExceptionHandler { }
        .build()

    /** The document viewer runs part of itself in a separate, locked-down process. */
    private val isMainProcess get() = getProcessName() == packageName

    /** The earliest moment there is: even the app's own content providers start after this. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        sharing = Sharing(this)
        if (isMainProcess) sharing.beforeAppStarts()
    }

    override fun onCreate() {
        super.onCreate()
        if (isMainProcess) sharing.onAppStarting(this)
        // Sweep any attachment left behind by a crash or force-stop from a previous run.
        applicationScope.launch { AttachmentCache.clear(this@OumatjieApplication) }
    }
}
