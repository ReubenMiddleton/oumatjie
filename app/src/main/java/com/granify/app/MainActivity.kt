package com.granify.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.granify.app.ui.OumatjieApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Must be called before super.onCreate() — see docs/DECISIONS.md, "Splash screen".
        installSplashScreen()
        // Always the light style: Oumatjie has no dark theme, whatever the phone is set to.
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        val app = application as OumatjieApplication
        setContent {
            OumatjieApp(container = app.container, sharing = app.sharing)
            LaunchedEffect(Unit) {
                // Two frames in, the first one has really been drawn.
                repeat(2) { withFrameNanos {} }
                app.sharing.onScreenDrawn()
            }
        }
    }
}
