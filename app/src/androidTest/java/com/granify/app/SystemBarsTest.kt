package com.granify.app

import android.app.Activity
import android.view.View
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.granify.app.pdf.PdfViewerActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The way back must never sit under the status bar, where Android ignores taps. Both screens below
 * once had that fault, and it is invisible to a test that only checks that the button exists.
 */
@RunWith(AndroidJUnit4::class)
class SystemBarsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun settings_backIsClearOfTheStatusBar() {
        openDemoInbox()
        scrollToAndClick("Settings")
        waitForText("Text size")

        val top = composeRule.onNodeWithText(BACK_TO_MAIL).fetchSemanticsNode().boundsInWindow.top

        assertTrue("Back starts at $top", top >= statusBarHeight(composeRule.activity))
    }

    @Test
    fun pdfViewer_backIsClearOfTheStatusBar() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(PdfViewerActivity::class.java.name, null, false)
        openDemoInbox()
        scrollToAndClick("Your monthly statement is ready")
        waitForText(BACK_TO_MAIL)
        scrollToAndClick("Open document")
        composeRule.waitUntil(TIMEOUT_MS) { monitor.lastActivity != null }
        val viewer = monitor.lastActivity
        assertNotNull(viewer)

        val location = IntArray(2)
        composeRule.waitUntil(TIMEOUT_MS) { viewer.findViewById<View>(R.id.back_button).height > 0 }
        instrumentation.runOnMainSync { viewer.findViewById<View>(R.id.back_button).getLocationInWindow(location) }

        assertTrue("Back starts at ${location[1]}", location[1] >= statusBarHeight(viewer))
        instrumentation.runOnMainSync { viewer.finish() }
    }

    private fun statusBarHeight(activity: Activity): Int {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        return requireNotNull(insets).getInsets(WindowInsetsCompat.Type.statusBars()).top
    }

    private fun openDemoInbox() {
        composeRule.onNodeWithText("Try the demo inbox").performClick()
        waitForText("Your mail")
    }

    private fun scrollToAndClick(text: String) {
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        composeRule.onNodeWithText(text).performClick()
    }

    private fun waitForText(text: String) = composeRule.waitUntil(TIMEOUT_MS) {
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BACK_TO_MAIL = "Back to your mail"
    }
}
