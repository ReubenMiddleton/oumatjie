package com.granify.app.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.granify.app.data.MailRepository
import com.granify.app.data.attachments.AttachmentDownloader
import com.granify.app.di.AppContainer
import com.granify.app.session.SessionSnapshot
import com.granify.app.session.SessionState
import com.granify.app.session.SessionViewModel
import com.granify.app.sharing.NoRecorder
import com.granify.app.sharing.ScreenCode
import com.granify.app.sharing.Sharing
import com.granify.app.ui.mail.MailRoute
import com.granify.app.ui.settings.SettingsScreen
import com.granify.app.ui.sharing.SharingRoute
import com.granify.app.ui.signin.CheckingYourMailScreen
import com.granify.app.ui.signin.MailUnavailableScreen
import com.granify.app.ui.signin.SignInScreen

@Composable
fun OumatjieNavHost(container: AppContainer, sharing: Sharing, modifier: Modifier = Modifier) {
    val navController = rememberNavController()
    val sessionViewModel: SessionViewModel = viewModel(
        factory = SessionViewModel.factory(
            container.authManager,
            container.gmailMailRepository,
            container.sessionRepository,
            container::onMailSessionEnded,
            sharing.recorder,
        ),
    )
    val snapshot by sessionViewModel.snapshot.collectAsStateWithLifecycle()
    val sharingState by sharing.state.collectAsStateWithLifecycle()
    val shouldAskToShare = sharing.owner != null && !sharingState.isOn && !sharingState.hasBeenAsked

    ConsentLauncher(snapshot.auth, sessionViewModel)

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
        composable(Destinations.SIGN_IN) { SignInDestination(snapshot, sessionViewModel) }

        composable(
            route = Destinations.inboxPattern,
            arguments = listOf(navArgument(Destinations.INBOX_EPOCH_ARG) { type = NavType.IntType }),
        ) { entry ->
            // An entry whose session ended or was replaced shows nothing and builds nothing;
            // FollowSession is already moving the reader on.
            val isCurrent = entry.route() == sessionHome(snapshot)
            when {
                // Once, after signing in for real and before the inbox: one question at a time.
                isCurrent && snapshot.state is SessionState.SignedIn && shouldAskToShare ->
                    SharingRoute(sharing, onClose = {})
                isCurrent ->
                    MailRoute(
                        session = snapshot.ticket,
                        sessionViewModel = sessionViewModel,
                        repository = mailRepositoryFor(snapshot.state, container),
                        attachmentDownloader = attachmentDownloaderFor(snapshot.state, container),
                        knownSendersRepository = container.knownSendersFor(snapshot.ticket?.accountEmail),
                        settingsRepository = container.settingsRepository,
                        documentViewerGate = container.documentViewerGate,
                        demoAiProvider = container.demoAiProvider,
                        realAiProviderFor = container::anthropicAiProvider,
                        recorder = if (snapshot.state is SessionState.SignedIn) sharing.recorder else NoRecorder,
                        onOpenSettings = { navController.navigate(Destinations.SETTINGS) { launchSingleTop = true } },
                    )
                snapshot.state is SessionState.Restoring -> CheckingYourMailScreen()
            }
        }

        composable(Destinations.SETTINGS) {
            SettingsScreen(
                settingsRepository = container.settingsRepository,
                session = snapshot.state,
                sharing = sharing,
                onStartSharing = { navController.navigate(Destinations.SHARING) { launchSingleTop = true } },
                onSignOut = sessionViewModel::signOut,
                // Names Settings, so a second tap while it fades out cannot close the inbox too.
                onBack = { navController.popBackStack(Destinations.SETTINGS, inclusive = true) },
            )
        }

        composable(Destinations.SHARING) {
            SharingRoute(sharing, onClose = { navController.popBackStack(Destinations.SHARING, inclusive = true) })
        }
    }

    FollowSession(snapshot, navController)
    ReportScreen(snapshot.state, navController, sharing)
}

/** Keeps the name of the current screen at hand for a crash report. */
@Composable
private fun ReportScreen(state: SessionState, navController: NavHostController, sharing: Sharing) {
    val entry by navController.currentBackStackEntryAsState()
    val screen = screenCode(entry?.destination?.route, state)
    LaunchedEffect(screen) { sharing.showing(screen) }
}

internal fun screenCode(route: String?, state: SessionState): ScreenCode? = when (route) {
    Destinations.SETTINGS -> ScreenCode.SETTINGS
    Destinations.inboxPattern -> if (state == SessionState.Restoring) ScreenCode.CHECKING else ScreenCode.INBOX
    Destinations.SIGN_IN -> when (state) {
        SessionState.Restoring, is SessionState.SignedIn -> ScreenCode.CHECKING
        SessionState.Unavailable -> ScreenCode.UNAVAILABLE
        SessionState.SignedOut, SessionState.Demo -> ScreenCode.SIGN_IN
    }
    else -> null
}

/**
 * Keeps the back stack on the current session. This is the only place that navigates because of a
 * sign-in, sign-out or failed check, so it also repairs a back stack that Android restored from
 * before the app was closed. The whole stack is replaced, so Back never reaches an ended session.
 */
@Composable
private fun FollowSession(snapshot: SessionSnapshot, navController: NavHostController) {
    val home = sessionHome(snapshot)
    LaunchedEffect(home) {
        val onStack = listOf(navController.currentBackStackEntry, navController.previousBackStackEntry)
        if (home != null && onStack.none { it?.route() == home }) {
            navController.navigate(home) { popUpTo(0) { inclusive = true } }
        }
    }
}

/** The concrete route, with the inbox's session filled in. */
private fun NavBackStackEntry.route(): String? = if (destination.route == Destinations.inboxPattern) {
    arguments?.getInt(Destinations.INBOX_EPOCH_ARG)?.let(Destinations::inbox)
} else {
    destination.route
}

@Composable
private fun SignInDestination(snapshot: SessionSnapshot, sessionViewModel: SessionViewModel) {
    when (snapshot.state) {
        // SignedIn: only while this screen fades out, when its buttons must not be there to tap.
        SessionState.Restoring, is SessionState.SignedIn -> CheckingYourMailScreen()
        SessionState.Unavailable -> MailUnavailableScreen(
            onTryAgain = sessionViewModel::restoreRememberedSession,
            onSignInAgain = sessionViewModel::signInWithGoogle,
        )
        SessionState.SignedOut, SessionState.Demo -> SignInScreen(
            uiState = snapshot.auth,
            onContinueWithGoogle = sessionViewModel::signInWithGoogle,
            onTryDemo = sessionViewModel::enterDemo,
        )
    }
}

private fun mailRepositoryFor(session: SessionState, container: AppContainer): MailRepository =
    if (session is SessionState.SignedIn) container.gmailMailRepository else container.mockMailRepository

private fun attachmentDownloaderFor(session: SessionState, container: AppContainer): AttachmentDownloader =
    if (session is SessionState.SignedIn) container.gmailAttachmentDownloader else container.mockAttachmentDownloader
