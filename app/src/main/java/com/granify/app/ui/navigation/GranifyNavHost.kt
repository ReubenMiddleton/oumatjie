package com.granify.app.ui.navigation

import android.content.IntentSender
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.granify.app.data.MailRepository
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.di.AppContainer
import com.granify.app.session.SessionState
import com.granify.app.session.SessionViewModel
import com.granify.app.ui.mail.MailRoute
import com.granify.app.ui.settings.SettingsScreen
import com.granify.app.ui.signin.CheckingYourMailScreen
import com.granify.app.ui.signin.SignInScreen

@Composable
fun OumatjieNavHost(container: AppContainer, modifier: Modifier = Modifier) {
    val navController = rememberNavController()
    val sessionViewModel: SessionViewModel = viewModel(
        factory = SessionViewModel.factory(
            container.authManager,
            container.gmailMailRepository,
            container.sessionRepository,
        ),
    )
    val snapshot by sessionViewModel.snapshot.collectAsStateWithLifecycle()
    val sessionState = snapshot.state

    // --- Keyed consent launcher (Codex HIGH 2) ---
    //
    // Each consent launch is individually registered under its own fresh UUID key, so the
    // callback closure captures exactly its own launch identity: an old consent's result can
    // never be consumed as a newer attempt's. The sequence per launch is: establish
    // ownership (the ViewModel issued the key atomically with the pending intent), re-read
    // current ownership and consume the launch edge (claimConsentLaunch), register, launch.
    // The shared ActivityResultRegistry also re-delivers any saved result for a key
    // synchronously during registration — the captured key then rejects stale outcomes.
    val registry = checkNotNull(LocalActivityResultRegistryOwner.current) {
        "The consent launcher requires an ActivityResultRegistryOwner (activity-compose)."
    }.activityResultRegistry
    var registeredConsentLauncher by remember { mutableStateOf<ActivityResultLauncher<IntentSenderRequest>?>(null) }
    var registeredConsentKey by remember { mutableStateOf<String?>(null) }
    val pendingConsentKey = snapshot.auth.pendingConsentKey
    val pendingResolution = snapshot.auth.pendingResolution

    LaunchedEffect(pendingConsentKey, pendingResolution) {
        if (pendingConsentKey == null || pendingResolution == null) return@LaunchedEffect
        if (registeredConsentKey == pendingConsentKey) return@LaunchedEffect
        // Re-read current ownership and consume the launch edge; a superseded or
        // already-launched key must not launch.
        if (!sessionViewModel.claimConsentLaunch(pendingConsentKey)) return@LaunchedEffect
        // Retire the abandoned consent's registration: an explicit retry replaces it, and
        // retired keys are never reused.
        registeredConsentLauncher?.unregister()
        val launcher: ActivityResultLauncher<IntentSenderRequest> = registry.register(
            pendingConsentKey,
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { result ->
            // The closure captures this launch's key: results are only ever accepted for the
            // attempt and key that launched them.
            sessionViewModel.onConsentResult(pendingConsentKey, result.resultCode, result.data)
        }
        registeredConsentLauncher = launcher
        registeredConsentKey = pendingConsentKey
        try {
            launcher.launch(IntentSenderRequest.Builder(pendingResolution.intentSender).build())
        } catch (e: IntentSender.SendIntentException) {
            sessionViewModel.onConsentLaunchFailed(pendingConsentKey)
        }
    }

    // An identity failure ended the session from the mail screen: pop the whole stack so the
    // previous account's already-fetched mail cannot be reached with Back. Same navigation
    // the Settings sign-out uses.
    LaunchedEffect(sessionViewModel) {
        sessionViewModel.sessionEndedEvents.collect {
            navController.navigate(Destinations.SIGN_IN) {
                popUpTo(0) { inclusive = true }
            }
        }
    }

    // A plain crossfade instead of Navigation Compose's default slide, so moving between
    // screens never relies on spatial motion (docs/PRODUCT_PRINCIPLES.md: "reduced motion").
    val fadeSpec = tween<Float>(150)
    NavHost(
        navController = navController,
        startDestination = Destinations.SIGN_IN,
        modifier = modifier,
        enterTransition = { fadeIn(fadeSpec) },
        exitTransition = { fadeOut(fadeSpec) },
        popEnterTransition = { fadeIn(fadeSpec) },
        popExitTransition = { fadeOut(fadeSpec) },
    ) {
        composable(Destinations.SIGN_IN) {
            // Restored destinations are gated until authentication resolves: Restoring shows
            // neutral checking copy, and navigation only happens for resolved states.
            LaunchedEffect(sessionState) {
                when (sessionState) {
                    SessionState.Restoring, SessionState.SignedOut -> Unit
                    is SessionState.Demo -> navController.navigate(Destinations.inbox(Destinations.DEMO_SESSION_EPOCH)) {
                        popUpTo(Destinations.SIGN_IN) { inclusive = true }
                    }
                    is SessionState.SignedIn -> navController.navigate(
                        Destinations.inbox(snapshot.ticket?.sessionEpoch ?: Destinations.DEMO_SESSION_EPOCH),
                    ) {
                        popUpTo(Destinations.SIGN_IN) { inclusive = true }
                    }
                }
            }

            if (sessionState is SessionState.Restoring) {
                CheckingYourMailScreen()
            } else {
                SignInScreen(
                    uiState = snapshot.auth,
                    onContinueWithGoogle = sessionViewModel::signInWithGoogle,
                    onTryDemo = sessionViewModel::enterDemo,
                )
            }
        }

        composable(
            route = Destinations.inboxPattern,
            arguments = listOf(
                navArgument(Destinations.INBOX_EPOCH_ARG) { type = NavType.IntType },
            ),
        ) { entry ->
            val sessionEpoch = entry.arguments?.getInt(Destinations.INBOX_EPOCH_ARG)
            // Gate restored destinations: a backstack entry whose epoch no longer matches the
            // authoritative snapshot is stale (the session ended or was replaced) and must
            // not construct mail dependencies or show mail.
            val ticket = snapshot.ticket
            val isDemoDestination = sessionEpoch == Destinations.DEMO_SESSION_EPOCH &&
                sessionState is SessionState.Demo
            val isSessionDestination = ticket != null &&
                ticket.sessionEpoch == sessionEpoch &&
                sessionState is SessionState.SignedIn
            if (isDemoDestination || isSessionDestination) {
                MailRoute(
                    session = ticket.takeIf { sessionState is SessionState.SignedIn },
                    sessionViewModel = sessionViewModel,
                    repository = mailRepositoryFor(sessionState, container),
                    attachmentDownloader = attachmentDownloaderFor(sessionState, container),
                    knownSendersRepository = container.knownSendersRepository,
                    settingsRepository = container.settingsRepository,
                    demoAiProvider = container.demoAiProvider,
                    realAiProviderFor = container::anthropicAiProvider,
                    onOpenSettings = { navController.navigate(Destinations.SETTINGS) },
                )
            }
        }

        composable(Destinations.SETTINGS) {
            SettingsScreen(
                settingsRepository = container.settingsRepository,
                session = sessionState,
                onSignOut = {
                    sessionViewModel.signOut()
                    navController.navigate(Destinations.SIGN_IN) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
    }
}

private fun mailRepositoryFor(session: SessionState, container: AppContainer): MailRepository =
    if (session is SessionState.SignedIn) container.gmailMailRepository else container.mockMailRepository

private fun attachmentDownloaderFor(session: SessionState, container: AppContainer): AttachmentDownloader =
    if (session is SessionState.SignedIn) container.gmailAttachmentDownloader else container.mockAttachmentDownloader
