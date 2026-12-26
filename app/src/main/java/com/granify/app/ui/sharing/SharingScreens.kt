package com.granify.app.ui.sharing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.granify.app.sharing.PairResult
import com.granify.app.sharing.Sharing
import com.granify.app.sharing.SharingOwner
import com.granify.app.ui.components.ConfirmationDialog
import com.granify.app.ui.components.InfoCardTone
import com.granify.app.ui.components.OumatjieHeroButton
import com.granify.app.ui.components.OumatjieInfoCard
import com.granify.app.ui.components.OumatjieSecondaryButton
import com.granify.app.ui.components.OumatjieTertiaryButton
import kotlinx.coroutines.launch

private enum class Step { Question, More, Code }

/**
 * Asks whether to share problem reports. Agreeing alone turns nothing on: the setup code, which
 * only the person who receives the reports can give, does. Leaving at any point means no.
 *
 * If a word of the question changes, raise [Sharing.CONSENT_WORDING].
 */
@Composable
fun SharingRoute(sharing: Sharing, onClose: () -> Unit) {
    val owner = sharing.owner ?: return
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableStateOf(Step.Question) }

    fun close() {
        scope.launch {
            sharing.markAsked()
            onClose()
        }
    }

    BackHandler { if (step == Step.Question) close() else step = Step.Question }
    when (step) {
        Step.Question -> QuestionScreen(
            owner = owner,
            onYes = { step = Step.Code },
            onNo = ::close,
            onMore = { step = Step.More },
        )
        Step.More -> MoreAboutScreen(owner, onBack = { step = Step.Question })
        Step.Code -> SetupCodeScreen(owner, connect = sharing::pair, onClose = ::close)
    }
}

@Composable
private fun SharingPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun Paragraph(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
private fun QuestionScreen(owner: SharingOwner, onYes: () -> Unit, onNo: () -> Unit, onMore: () -> Unit) {
    val name = owner.name
    SharingPage("Help make Oumatjie better?") {
        Paragraph(
            "Oumatjie can send $name a short report each day you use it, and straight away if something goes " +
                "wrong. It says how often you opened the app, your messages and documents, and whether " +
                "something stopped or would not open.",
        )
        Paragraph("It never includes what your emails say, who wrote to you, your documents or your password.")
        Paragraph("$name will see which days you used the app, and roughly when something went wrong.")
        Paragraph(
            "The reports leave South Africa. A company called Cloudflare keeps them in a database in Europe, and " +
                "may handle them in other countries on the way. They are deleted after 90 days, and backup " +
                "copies within 7 more days. $name may keep alert emails longer.",
        )
        Paragraph("You can stop at any time in Settings. Oumatjie works the same if you say no.")
        // The same kind of button for both: neither answer is the one we are steering towards.
        OumatjieSecondaryButton("Yes, share reports", onClick = onYes)
        OumatjieSecondaryButton("No, thank you", onClick = onNo)
        OumatjieTertiaryButton("More about this", onClick = onMore)
    }
}

@Composable
private fun MoreAboutScreen(owner: SharingOwner, onBack: () -> Unit) {
    SharingPage("More about problem reports") {
        OumatjieTertiaryButton("Back to the question", onClick = onBack)
        MORE_ABOUT.forEach { (title, paragraphs) ->
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            paragraphs.forEach { Paragraph(it.replace(NAME, owner.name)) }
        }
        Text(
            "Who to contact",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Paragraph(owner.contact)
        Paragraph(REGULATOR)
        OumatjieTertiaryButton("Back to the question", onClick = onBack)
    }
}

@Composable
private fun SetupCodeScreen(owner: SharingOwner, connect: suspend (String) -> PairResult, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("") }
    var isConnecting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    // Going back now would leave it unclear whether sharing had started.
    BackHandler(enabled = isConnecting) {}
    SharingPage("Enter the setup code") {
        Paragraph("Ask ${owner.name} for the setup code. Nothing is shared until you have entered it.")
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            singleLine = true,
            label = { Text("Setup code") },
            textStyle = MaterialTheme.typography.headlineSmall,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        problem?.let {
            OumatjieInfoCard(
                tone = InfoCardTone.Problem,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) { Paragraph(it) }
        }
        OumatjieHeroButton(
            label = if (isConnecting) "Please wait…" else "Start sharing",
            enabled = code.isNotBlank() && !isConnecting,
            onClick = {
                isConnecting = true
                problem = null
                scope.launch {
                    when (connect(code)) {
                        PairResult.Connected -> onClose()
                        PairResult.WrongCode ->
                            problem = "That code did not work. Check it, or ask ${owner.name} for a new one."
                        PairResult.Unreachable ->
                            problem = "Oumatjie could not connect. Check your internet connection, then try again."
                    }
                    isConnecting = false
                }
            },
        )
        OumatjieSecondaryButton("Not now", enabled = !isConnecting, onClick = onClose)
    }
}

/** The part of Settings where sharing is looked at, started and stopped. */
@Composable
fun SharingSettings(sharing: Sharing, owner: SharingOwner, onStart: () -> Unit) {
    val state by sharing.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showLatest by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    if (confirmDelete) {
        ConfirmationDialog(
            title = if (state.isOn) "Stop and delete reports?" else "Delete earlier reports?",
            explanation = (if (state.isOn) "Oumatjie stops sharing, and every" else "Every") +
                " report ${owner.name} has received from this phone is " +
                "deleted. Backup copies are gone within 7 days. ${owner.name} has to delete any alert emails. " +
                "This cannot be undone.",
            confirmLabel = if (state.isOn) "Stop and delete" else "Delete reports",
            onConfirm = {
                confirmDelete = false
                scope.launch { sharing.stop(thenDelete = true) }
            },
            onDismiss = { confirmDelete = false },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (state.isOn) "Reports are shared with ${owner.name}." else "Nothing is being shared.",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        if (state.isDeleting) {
            Paragraph(
                "Your earlier reports are being deleted. This finishes when your phone is connected to the internet.",
            )
        }
        if (state.isOn) {
            OumatjieSecondaryButton(
                label = if (showLatest) "Hide what was shared" else "What was shared",
                onClick = { showLatest = !showLatest },
            )
            if (showLatest) LatestReport(state.latestReport, owner)
            OumatjieSecondaryButton("Stop sharing", onClick = { scope.launch { sharing.stop(thenDelete = false) } })
            OumatjieSecondaryButton("Stop and delete reports", onClick = { confirmDelete = true })
        } else {
            Paragraph("Oumatjie can tell ${owner.name} when something goes wrong. This is off unless you turn it on.")
            OumatjieSecondaryButton("Start sharing", onClick = onStart)
            if (state.hasEarlierReports) {
                OumatjieSecondaryButton("Delete earlier reports", onClick = { confirmDelete = true })
            }
        }
    }
}

@Composable
private fun LatestReport(report: List<String>?, owner: SharingOwner) = OumatjieInfoCard {
    if (report == null) {
        Paragraph("Nothing has been sent yet.")
    } else {
        Text("The last report", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        report.forEach { Paragraph(it) }
        Paragraph("${owner.name} can show you all of them.")
    }
}
