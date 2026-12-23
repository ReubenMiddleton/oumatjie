package com.granify.app.ui.mail

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.granify.app.ui.components.InfoCardTone
import com.granify.app.ui.components.OumatjieInfoCard

/** The buttons are at the bottom of a message and errors at the top, so bring an error into view. */
@Composable
internal fun ScrollToErrors(errorMessage: String?, linkError: String?, listState: LazyListState) {
    LaunchedEffect(errorMessage, linkError) {
        if (errorMessage != null || linkError != null) listState.animateScrollToItem(ERROR_ITEM_INDEX)
    }
}

internal fun LazyListScope.errorCard(message: String?) {
    if (message == null) return
    item {
        OumatjieInfoCard(tone = InfoCardTone.Problem) {
            Text(message, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Errors come right after the "Back to your mail" button. */
private const val ERROR_ITEM_INDEX = 1
