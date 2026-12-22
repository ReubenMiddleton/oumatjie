package com.granify.app.ui.navigation

import android.content.IntentSender
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.granify.app.session.ConsentStep
import com.granify.app.session.SessionViewModel
import com.granify.app.session.SignInUiState
import com.granify.app.util.logSwallowed

/**
 * Opens Google's consent screen when [auth] asks for it and returns the answer under the same key.
 *
 * Each launch is registered with its own key rather than through one shared launcher, so an old
 * screen's answer cannot reach a newer attempt. After a rotation this runs in a new activity while
 * Google's screen is still open: the key is then only registered again, and Android delivers the
 * answer to it, whether it arrives later or was already waiting.
 */
@Composable
internal fun ConsentLauncher(auth: SignInUiState, sessionViewModel: SessionViewModel) {
    val registry = checkNotNull(LocalActivityResultRegistryOwner.current) {
        "The consent launcher requires an ActivityResultRegistryOwner (activity-compose)."
    }.activityResultRegistry
    var registered by remember { mutableStateOf<ActivityResultLauncher<IntentSenderRequest>?>(null) }
    val key = auth.pendingConsentKey
    val resolution = auth.pendingResolution

    LaunchedEffect(key) {
        // Whatever was registered before belongs to a key that is answered or superseded.
        registered?.unregister()
        registered = null
        if (key == null || resolution == null) return@LaunchedEffect
        val step = sessionViewModel.nextConsentStep(key)
        if (step == ConsentStep.Ignore) return@LaunchedEffect
        val launcher = registry.register(key, ActivityResultContracts.StartIntentSenderForResult()) { result ->
            sessionViewModel.onConsentResult(key, result.resultCode, result.data)
        }
        registered = launcher
        if (step == ConsentStep.Launch) {
            try {
                launcher.launch(IntentSenderRequest.Builder(resolution.intentSender).build())
            } catch (e: IntentSender.SendIntentException) {
                logSwallowed("ConsentLauncher", "could not open Google's consent screen", e)
                sessionViewModel.onConsentLaunchFailed(key)
            }
        }
    }
}
