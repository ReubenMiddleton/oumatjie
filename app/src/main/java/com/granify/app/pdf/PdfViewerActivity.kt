package com.granify.app.pdf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import com.granify.app.OumatjieApplication
import com.granify.app.R
import com.granify.app.data.attachments.AttachmentCache
import com.granify.app.sharing.Outcome
import com.granify.app.sharing.TaskCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val EXTRA_DOCUMENT_URI = "document_uri"

/**
 * Hosts the document viewer outside Compose, since androidx.pdf's PdfViewerFragment is a
 * classic View/Fragment component (see docs/SETUP.md: "AndroidX PDF viewer behind a
 * replaceable viewer boundary").
 */
class PdfViewerActivity :
    AppCompatActivity(R.layout.activity_pdf_viewer),
    PdfLoadCallback {

    private val recorder get() = (application as OumatjieApplication).sharing.recorder

    /** Set once this document's outcome is known, so a rotation does not count it twice. */
    private var isRecorded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isRecorded = savedInstanceState?.getBoolean(STATE_RECORDED) ?: false

        val documentUri = intent.documentUri()
        val gateKey = (application as OumatjieApplication).container.documentViewerGate.key
        val openedWithKey = intent.getStringExtra(EXTRA_GATE_KEY)
        if (documentUri == null || openedWithKey != gateKey.value) {
            // Left over from an earlier session: nobody asked to open this now.
            isRecorded = true
            finish()
            return
        }
        lifecycleScope.launch {
            gateKey.first { it != openedWithKey }
            finish()
        }
        keepClearOfSystemBars(findViewById(R.id.pdf_screen))
        val documentTitle = intent.getStringExtra(EXTRA_DOCUMENT_TITLE)
            ?: getString(R.string.pdf_default_title)

        findViewById<TextView>(R.id.document_title).text = documentTitle
        findViewById<Button>(R.id.back_button).setOnClickListener { finish() }
        findViewById<Button>(R.id.error_back_button).setOnClickListener { finish() }

        if (savedInstanceState == null) {
            val fragment = OumatjiePdfViewerFragment()
            // commitNow (not commit): the fragment must actually be attached — which a
            // merely-scheduled commit does not guarantee — before its documentUri setter can
            // reach its own ViewModelStore. Setting documentUri any earlier (e.g. while still
            // building the fragment) throws "Can't access ViewModels from detached fragment".
            supportFragmentManager.commitNow {
                replace(R.id.pdf_fragment_container, fragment, PDF_FRAGMENT_TAG)
            }
            fragment.documentUri = documentUri
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_RECORDED, isRecorded)
    }

    private fun recordOnce(outcome: Outcome) {
        if (!isRecorded) recorder.ended(TaskCode.OPEN_DOCUMENT, outcome)
        isRecorded = true
    }

    override fun onPdfLoadResult(result: PdfLoadResult) {
        recordOnce(if (result == PdfLoadResult.Success) Outcome.OK else Outcome.FAILED)
        findViewById<ProgressBar>(R.id.loading_indicator).visibility = View.GONE
        findViewById<View>(R.id.error_container).visibility = when (result) {
            PdfLoadResult.Success -> View.GONE
            is PdfLoadResult.Error -> View.VISIBLE
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // A true finish (not a rotation) is the last moment Oumatjie can promptly delete the
        // cached copy; OumatjieApplication also sweeps this on next launch as a backstop. Only
        // this document: Android may run this late, when the reader has already opened another.
        if (isFinishing) {
            recordOnce(Outcome.ABANDONED)
            intent.documentUri()?.let { AttachmentCache.delete(applicationContext, it) }
        }
    }

    companion object {
        private const val PDF_FRAGMENT_TAG = "pdf_fragment"
        private const val STATE_RECORDED = "is_recorded"
        private const val EXTRA_GATE_KEY = "gate_key"
        private const val EXTRA_DOCUMENT_TITLE = "document_title"

        fun createIntent(context: Context, documentUri: Uri, gateKey: String, documentTitle: String? = null): Intent =
            Intent(context, PdfViewerActivity::class.java).apply {
                putExtra(EXTRA_DOCUMENT_URI, documentUri)
                putExtra(EXTRA_GATE_KEY, gateKey)
                if (documentTitle != null) putExtra(EXTRA_DOCUMENT_TITLE, documentTitle)
            }
    }
}

/** Android draws the screen behind the status bar and ignores taps there, so pad around it. */
private fun keepClearOfSystemBars(screen: View) {
    ViewCompat.setOnApplyWindowInsetsListener(screen) { view, insets ->
        val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
        WindowInsetsCompat.CONSUMED
    }
}

private fun Intent.documentUri(): Uri? = if (Build.VERSION.SDK_INT >= 33) {
    getParcelableExtra(EXTRA_DOCUMENT_URI, Uri::class.java)
} else {
    @Suppress("DEPRECATION")
    getParcelableExtra(EXTRA_DOCUMENT_URI)
}
