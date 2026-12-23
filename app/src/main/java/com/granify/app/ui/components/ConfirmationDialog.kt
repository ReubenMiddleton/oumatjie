package com.granify.app.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/**
 * A plain-language confirmation for an action that is hard to undo. Says what will happen next
 * (docs/PRODUCT_PRINCIPLES.md: "Destructive or external actions are explained").
 *
 * Not Material's `AlertDialog`: that one cuts off an explanation that does not fit, at large text or
 * with the phone sideways. Here everything scrolls together, so nothing can be agreed to unread.
 */
@Composable
fun ConfirmationDialog(
    title: String,
    /** Everything the reader needs to know before agreeing. */
    explanation: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    // A dialog is its own window and starts from Android's text size alone, so carry over ours.
    val density = LocalDensity.current
    // Not saved over a rotation: a question always opens at its first line, not partway down.
    val scrollState = remember { ScrollState(initial = 0) }
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalDensity provides density) {
            Surface(
                modifier = Modifier.padding(vertical = 16.dp).semantics { paneTitle = title },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.verticalScroll(scrollState).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(explanation, style = MaterialTheme.typography.bodyLarge)
                    ConfirmationButtons(confirmLabel, onConfirm, onDismiss)
                }
            }
        }
    }
}

@Composable
private fun ConfirmationButtons(confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.heightIn(min = 56.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Text("Cancel", style = MaterialTheme.typography.titleLarge)
        }
        TextButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onConfirm()
            },
            modifier = Modifier.heightIn(min = 56.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Text(confirmLabel, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}
