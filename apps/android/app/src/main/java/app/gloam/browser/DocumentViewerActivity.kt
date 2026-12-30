package app.gloam.browser

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * Gloam's offline document viewer.
 *
 * PDFs are rendered in-app with the platform [PdfRenderer] (no third-party
 * dependency), page by page, into a scrollable column. Other document formats
 * (Word, Excel, PowerPoint, …) cannot be rendered by the platform, so this
 * screen offers a one-tap hand-off to whatever app on the device can open them.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class DocumentViewerActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var titleView: TextView
    private lateinit var pagesColumn: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var loading: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        applyEdgeToEdge()
        val uriString = intent.getStringExtra(EXTRA_URI).orEmpty()
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Document" }
        titleView.text = name
        if (uriString.isBlank()) {
            showMissing()
            return
        }
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
        if (uri == null) {
            showMissing()
            return
        }
        val isPdf = name.lowercase().endsWith(".pdf") ||
            runCatching { contentResolver.getType(uri) }.getOrNull()?.contains("pdf") == true
        if (isPdf) {
            renderPdf(uri, name)
        } else {
            showOtherFormat(uri, name)
        }
    }

    private fun applyEdgeToEdge() {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        rootPadding()
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun rootPadding() {
        // no-op; insets listener sets padding
    }

    private fun buildUi() {
        root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.parseColor(GloamUi.BG))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(root)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(column)

        // Top bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(android.graphics.Color.parseColor(GloamUi.SURFACE))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(android.graphics.Color.parseColor(GloamUi.TEXT))
            background = null
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { finish() }
            contentDescription = getString(R.string.sheet_close)
        }
        topBar.addView(back)
        titleView = TextView(this).apply {
            setTextColor(android.graphics.Color.parseColor(GloamUi.TEXT))
            textSize = 15f
            setTypeface(GloamUi.typeface(this@DocumentViewerActivity, GloamUi.DISPLAY_FAMILY, 600))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        topBar.addView(titleView)
        column.addView(topBar)

        loading = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(loading)

        scroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        pagesColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(10), dp(8), dp(24))
        }
        scroll.addView(pagesColumn)
        column.addView(scroll)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun showMissing() {
        loading.visibility = View.GONE
        pagesColumn.addView(messageView("This file could not be opened."))
    }

    /** Non-PDF document: offer a hand-off to an app that can open it. */
    private fun showOtherFormat(uri: Uri, name: String) {
        loading.visibility = View.GONE
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(40), dp(24), dp(24))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        box.addView(messageView("$name is not a PDF, so Gloam can't render it in-app."))
        box.addView(messageView("Open it with an app on this device that supports this format."))
        val open = TextView(this).apply {
            text = "Open with…"
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(50)
            setTypeface(GloamUi.typeface(this@DocumentViewerActivity, GloamUi.DISPLAY_FAMILY, 700))
            textSize = 13.5f
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundResource(R.drawable.gloam_button_primary)
            isClickable = true
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
            setOnClickListener { handOff(uri) }
        }
        box.addView(open)
        pagesColumn.addView(box)
    }

    private fun handOff(uri: Uri) {
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: "application/octet-stream"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                pagesColumn.addView(messageView("No app on this device can open that format."))
            }
    }

    /** Renders a PDF page-by-page with the platform PdfRenderer. */
    private fun renderPdf(uri: Uri, name: String) {
        loading.visibility = View.VISIBLE
        Thread {
            val targetWidth = resources.displayMetrics.widthPixels - dp(16)
            val bitmaps = ArrayList<Bitmap>()
            runCatching {
                contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                    PdfRenderer(fd).use { renderer ->
                        val count = renderer.pageCount
                        for (i in 0 until count) {
                            renderer.openPage(i).use { page ->
                                // Fit the page to the screen width, keep aspect.
                                val scale = targetWidth.toFloat() / page.width
                                val w = targetWidth
                                val h = (page.height * scale).toInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmaps.add(bmp)
                            }
                        }
                    }
                }
            }
            runOnUiThread {
                loading.visibility = View.GONE
                if (bitmaps.isEmpty()) {
                    pagesColumn.addView(messageView("This PDF could not be rendered."))
                    return@runOnUiThread
                }
                for ((index, bmp) in bitmaps.withIndex()) {
                    val page = ImageView(this).apply {
                        setImageBitmap(bmp)
                        setBackgroundColor(android.graphics.Color.parseColor(GloamUi.SURFACE))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(10)
                        }
                        contentDescription = "Page ${index + 1}"
                    }
                    pagesColumn.addView(page)
                }
                scroll.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun messageView(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(android.graphics.Color.parseColor(GloamUi.TEXT_SECONDARY))
        textSize = 13.5f
        setLineSpacing(0f, 1.3f)
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, dp(8))
    }

    companion object {
        const val EXTRA_URI = "app.gloam.browser.DOC_URI"
        const val EXTRA_NAME = "app.gloam.browser.DOC_NAME"

        fun intent(activity: Activity, uri: String, name: String): Intent =
            Intent(activity, DocumentViewerActivity::class.java)
                .putExtra(EXTRA_URI, uri)
                .putExtra(EXTRA_NAME, name)
    }
}
