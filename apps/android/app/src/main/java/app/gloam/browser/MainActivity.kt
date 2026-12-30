package app.gloam.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Gloam for Android — the quiet browser. Built for architecture.
 *
 * A WebView browser with responsive edge-to-edge Blue Hour chrome, a
 * card-based tab switcher, omnibox, interim shield (tracker blocking + URL
 * cleaning), local bookmarks
 * and history, encrypted imported passwords/autofill details, separate private
 * windows, and one-time-pairing local-network sync to Gloam on Windows.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
open class MainActivity : Activity() {

    /** True only in [PrivateWindowActivity] (its own task/window in Recents). */
    protected open val privateWindow: Boolean get() = false

    private lateinit var prefs: Prefs
    private lateinit var store: BrowserStore
    private val vault: Vault by lazy { Vault.get(this) }
    private val versionNameValue: String by lazy { currentVersionName() }

    private lateinit var root: View
    private lateinit var toolbar: View
    private lateinit var content: FrameLayout
    private lateinit var omnibox: EditText
    private lateinit var tabDock: View
    private lateinit var tabSwitcher: View
    private lateinit var tabSwitcherScroll: ScrollView
    private lateinit var tabSwitcherTitle: TextView
    private lateinit var tabSwitcherSubtitle: TextView
    private lateinit var tabCardsContainer: LinearLayout
    private lateinit var btnSwitcherNewTab: TextView
    private lateinit var btnSwitcherOtherWindow: TextView
    private var tabSwitcherShown = false
    private lateinit var tabCount: TextView
    private lateinit var progress: ProgressBar
    private lateinit var privateBanner: TextView
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnMenu: ImageButton

    private data class Tab(
        val id: Int,
        val view: WebView,
        var url: String = "",
        var title: String = "",
        val private: Boolean = false,
        @Volatile var isHome: Boolean = false
    )

    private val tabs = ArrayList<Tab>()
    private var activeIndex = -1
    private var nextTabId = 1

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        store = BrowserStore.get(this)
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        omnibox = findViewById(R.id.omnibox)
        tabDock = findViewById(R.id.tab_dock)
        tabSwitcher = findViewById(R.id.tab_switcher)
        tabSwitcherScroll = findViewById(R.id.tab_switcher_scroll)
        tabSwitcherTitle = findViewById(R.id.tab_switcher_title)
        tabSwitcherSubtitle = findViewById(R.id.tab_switcher_subtitle)
        tabCardsContainer = findViewById(R.id.tab_cards_container)
        btnSwitcherNewTab = findViewById(R.id.btn_switcher_new_tab)
        btnSwitcherOtherWindow = findViewById(R.id.btn_switcher_other_window)
        tabCount = findViewById(R.id.tab_count)
        progress = findViewById(R.id.progress)
        privateBanner = findViewById(R.id.private_banner)
        btnBack = findViewById(R.id.btn_back)
        btnForward = findViewById(R.id.btn_forward)
        btnReload = findViewById(R.id.btn_reload)
        btnMenu = findViewById(R.id.btn_menu)

        applyEdgeToEdge()

        btnBack.setOnClickListener { activeTab()?.view?.goBack() }
        btnForward.setOnClickListener { activeTab()?.view?.goForward() }
        btnReload.setOnClickListener {
            val tab = activeTab() ?: return@setOnClickListener
            if (tab.isHome) showHome(tab) else tab.view.reload()
        }
        tabDock.setOnClickListener { showTabSwitcher() }
        btnMenu.setOnClickListener { showMenu() }
        findViewById<View>(R.id.btn_tab_switcher_close).setOnClickListener { hideTabSwitcher() }
        btnSwitcherNewTab.setOnClickListener {
            hideTabSwitcher()
            addTab()
        }
        btnSwitcherOtherWindow.setOnClickListener {
            hideTabSwitcher()
            if (privateWindow) openNormalWindow() else openPrivateWindow()
        }

        omnibox.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && !event.isShiftPressed)
            ) {
                navigateFromOmnibox()
                true
            } else {
                false
            }
        }
        omnibox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                activeTab()?.let { updateNavButtons(it) }
            }
        })

        if (privateWindow) applyPrivateChrome()

        val intentUrl = intent?.data?.toString()?.takeIf { it.isNotBlank() }
        if (tabs.isEmpty()) {
            addTab(target = intentUrl, private = privateWindow)
        }

        if (!privateWindow) {
            // Warm the encrypted vault off the main thread so page autofill is fast.
            Thread { runCatching { vault.logins(); vault.profiles() } }.start()
            maybeCheckForUpdates()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = intent.data?.toString()
        if (!url.isNullOrBlank()) {
            addTab(target = url)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root.requestApplyInsets()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMPORT_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            importFromUri(uri)
        }
    }

    override fun onDestroy() {
        for (tab in tabs) {
            tab.view.stopLoading()
            content.removeView(tab.view)
            tab.view.destroy()
        }
        tabs.clear()
        super.onDestroy()
    }

    @Deprecated("Handled explicitly for WebView back navigation")
    override fun onBackPressed() {
        if (tabSwitcherShown) {
            hideTabSwitcher()
            return
        }
        val tab = activeTab()
        if (tab != null && tab.view.canGoBack()) {
            tab.view.goBack()
            return
        }
        if (tabs.size > 1) {
            closeTab(activeIndex)
        } else if (privateWindow) {
            finishAndRemoveTask()
        } else {
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------ edge-to-edge

    /**
     * Draws the Blue Hour surface behind the status bar, display cutout,
     * navigation bar and keyboard, then pads the root by the real system-bar /
     * cutout / IME insets. This keeps every control on-screen on Android 15/16
     * (where edge-to-edge is enforced) and on gesture-navigation devices.
     */
    private fun applyEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = lp
            }
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.isNavigationBarContrastEnforced = false
            runCatching {
                window.insetsController?.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            }
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime()
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
            root.requestApplyInsets()
        } else {
            // Android 10 fits system bars for us; keep the bars in the Blue Hour base.
            window.statusBarColor = Color.parseColor("#070A0F")
            window.navigationBarColor = Color.parseColor("#070A0F")
        }
    }

    private fun applyPrivateChrome() {
        root.setBackgroundColor(PRIVATE_BG)
        findViewById<View>(R.id.chrome_root).setBackgroundColor(PRIVATE_BG)
        toolbar.setBackgroundResource(R.drawable.gloam_toolbar_private)
        content.setBackgroundColor(PRIVATE_BG)
        tabSwitcher.setBackgroundColor(PRIVATE_BG)
        privateBanner.text = getString(R.string.private_window_on)
        tabDock.setBackgroundResource(R.drawable.gloam_tab_dock_private)
        findViewById<ImageView>(R.id.tab_dock_icon).setColorFilter(Color.parseColor("#9CA3FF"))
        findViewById<ImageView>(R.id.tab_switcher_icon).setColorFilter(Color.parseColor("#9CA3FF"))
        btnSwitcherNewTab.setBackgroundResource(R.drawable.gloam_button_primary_private)
        btnSwitcherNewTab.setTextColor(PRIVATE_BG)
        btnSwitcherNewTab.text = getString(R.string.new_private_tab)
        btnSwitcherOtherWindow.text = getString(R.string.new_normal_window)
    }

    // ------------------------------------------------------------------- tabs

    private fun activeTab(): Tab? = tabs.getOrNull(activeIndex)

    /** Optional custom homepage from Settings; otherwise new tabs use Gloam home. */
    private fun customHomeUrl(): String? {
        val home = prefs.homePage.trim()
        if (home.isEmpty()) return null
        return if (home.startsWith("http://", ignoreCase = true) ||
            home.startsWith("https://", ignoreCase = true)
        ) home else "https://$home"
    }

    private fun isHomeUrl(url: String): Boolean =
        url == HomePage.BASE_URL || url == "about:blank" || url.isEmpty() ||
            url.startsWith("data:", ignoreCase = true)

    private fun engineLabel(): String = when (prefs.searchEngine) {
        "duckduckgo" -> "DuckDuckGo"
        "brave" -> "Brave Search"
        "bing" -> "Bing"
        "startpage" -> "Startpage"
        "wikipedia" -> "Wikipedia"
        else -> "Google"
    }

    private fun privateLabel(): String =
        if (privateWindow) getString(R.string.private_window) else getString(R.string.private_tab)

    @SuppressLint("SetJavaScriptEnabled")
    private fun addTab(target: String? = null, private: Boolean = false) {
        val isPrivate = private || privateWindow
        val web = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(if (isPrivate) PRIVATE_BG else NORMAL_BG)
            webViewClient = makeClient()
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val tab = view?.let { tabForView(it) } ?: return
                    if (isHomeUrl(view.url.orEmpty())) return
                    val next = title?.trim().orEmpty()
                    if (next.isNotEmpty() && next != tab.title) {
                        tab.title = next
                        if (tabSwitcherShown) renderTabCards()
                    }
                }
            }
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = if (isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                saveFormData = false
                userAgentString = userAgentString?.replace("Chrome/", "Gloam/$versionNameValue Chrome/")
            }
        }
        val tab = Tab(nextTabId++, web, private = isPrivate)
        tabs.add(tab)
        // Switch to the new tab first — it is visible immediately — then load
        // either the requested target or the local home screen (no network wait).
        showTab(tabs.lastIndex)
        if (!target.isNullOrBlank()) {
            loadInTab(tab, target)
        } else if (!isPrivate) {
            val custom = customHomeUrl()
            if (custom != null) loadInTab(tab, custom) else showHome(tab)
        } else {
            // Private tabs always get the distinct private home screen.
            showHome(tab)
        }
    }

    /** Render the local start/home screen instantly in [tab] (normal or private variant). */
    private fun showHome(tab: Tab) {
        tab.isHome = true
        tab.url = ""
        tab.title = if (tab.private) privateLabel() else getString(R.string.new_tab)
        runCatching {
            tab.view.removeJavascriptInterface("Gloam")
            tab.view.addJavascriptInterface(HomeBridge(tab), "Gloam")
        }
        val html = HomePage.html(tab.private, engineLabel(), prefs.shieldsEnabled, versionNameValue)
        tab.view.loadDataWithBaseURL(HomePage.BASE_URL, html, "text/html", "utf-8", null)
        if (activeTab()?.id == tab.id) {
            omnibox.setText("")
            updateNavButtons(tab)
            updatePrivateBanner()
        }
        refreshTabUi()
    }

    private fun showHomeInActiveTab() {
        val tab = activeTab() ?: return
        showHome(tab)
    }

    /**
     * JavaScript bridge for the local home page. It is only attached while a
     * tab is showing the local home document and every method re-checks that,
     * so ordinary websites can never reach it.
     */
    private inner class HomeBridge(private val tab: Tab) {

        @JavascriptInterface
        fun openInput(value: String?) {
            if (!tab.isHome) return
            val text = value?.trim().orEmpty()
            if (text.isEmpty()) return
            runOnUiThread { if (tab.isHome) loadInTab(tab, resolveInput(text)) }
        }

        @JavascriptInterface
        fun openUrl(url: String?) {
            if (!tab.isHome) return
            val target = url?.trim().orEmpty()
            if (!target.startsWith("http://", ignoreCase = true) &&
                !target.startsWith("https://", ignoreCase = true)
            ) return
            runOnUiThread { if (tab.isHome) loadInTab(tab, target) }
        }

        @JavascriptInterface
        fun action(name: String?) {
            if (!tab.isHome) return
            runOnUiThread {
                if (!tab.isHome) return@runOnUiThread
                when (name) {
                    "bookmarks" -> showBookmarks()
                    "history" -> showHistory()
                    "import" -> showImportHub()
                    "sync" -> showSync()
                    "settings" -> showSettings()
                    "about" -> showAbout()
                    "newtab" -> addTab()
                    "newwindow" -> openNormalWindow()
                }
            }
        }

        @JavascriptInterface
        fun bookmarks(): String {
            if (!tab.isHome) return "[]"
            val arr = JSONArray()
            for ((title, url) in store.bookmarks().take(6)) {
                val host = Shield.hostOf(url)
                arr.put(
                    JSONObject()
                        .put("title", title.ifBlank { host })
                        .put("host", host)
                        .put("url", url)
                )
            }
            return arr.toString()
        }
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val closingActive = index == activeIndex
        val tab = tabs.removeAt(index)
        content.removeView(tab.view)
        tab.view.stopLoading()
        tab.view.destroy()
        if (tabs.isEmpty()) {
            addTab(private = privateWindow)
            return
        }
        if (index < activeIndex) {
            activeIndex--
        } else if (closingActive) {
            activeIndex = index.coerceIn(0, tabs.lastIndex)
        }
        showTab(activeIndex)
    }

    private fun showTab(index: Int) {
        if (index !in tabs.indices) return
        activeIndex = index
        val tab = tabs[index]
        for ((i, t) in tabs.withIndex()) {
            t.view.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        content.removeAllViews()
        content.addView(tab.view)
        omnibox.setText(displayUrl(tab))
        omnibox.setSelection(omnibox.text.length)
        updateNavButtons(tab)
        updatePrivateBanner()
        refreshTabUi()
    }

    private fun updateNavButtons(tab: Tab) {
        val canBack = tab.view.canGoBack()
        val canForward = tab.view.canGoForward()
        btnBack.isEnabled = canBack
        btnForward.isEnabled = canForward
        btnBack.alpha = if (canBack) 1f else 0.35f
        btnForward.alpha = if (canForward) 1f else 0.35f
    }

    private fun updatePrivateBanner() {
        val show = privateWindow || activeTab()?.private == true
        privateBanner.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            privateBanner.text = if (privateWindow) {
                getString(R.string.private_window_on)
            } else {
                getString(R.string.private_mode_on)
            }
        }
    }

    private fun refreshTabUi() {
        tabCount.text = if (tabs.size > 99) "99+" else tabs.size.toString()
        val countLabel = resources.getQuantityString(R.plurals.tabs_open, tabs.size, tabs.size)
        tabDock.contentDescription = getString(R.string.tabs) + ", " + countLabel
        if (tabSwitcherShown) renderTabCards()
    }

    private fun showTabSwitcher() {
        hideKeyboard()
        omnibox.clearFocus()
        renderTabCards(scrollToActive = true)
        tabSwitcherShown = true
        tabSwitcher.isClickable = true
        tabSwitcher.animate().cancel()
        tabSwitcher.alpha = 0f
        tabSwitcher.translationY = dp(18).toFloat()
        tabSwitcher.visibility = View.VISIBLE
        tabSwitcher.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(160)
            .start()
    }

    private fun hideTabSwitcher() {
        if (!tabSwitcherShown) return
        tabSwitcherShown = false
        tabSwitcher.isClickable = false
        tabSwitcher.animate().cancel()
        tabSwitcher.animate()
            .alpha(0f)
            .translationY(dp(14).toFloat())
            .setDuration(130)
            .withEndAction {
                if (!tabSwitcherShown) {
                    tabSwitcher.visibility = View.GONE
                    tabSwitcher.alpha = 1f
                    tabSwitcher.translationY = 0f
                }
            }
            .start()
    }

    private fun hideKeyboard() {
        runCatching {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(root.windowToken, 0)
        }
    }

    /**
     * Renders every open tab as a card in an adaptive grid: one column on very
     * narrow windows, two on phones, three on large phones/tablets and four on
     * wide tablets. Cards carry a tinted preview, monogram, title, host and
     * state chips; the active card is outlined and scrolled into view.
     */
    private fun renderTabCards(scrollToActive: Boolean = false) {
        tabSwitcherTitle.text = getString(if (privateWindow) R.string.private_tabs else R.string.tabs)
        tabSwitcherSubtitle.text = resources.getQuantityString(R.plurals.tabs_open, tabs.size, tabs.size)
        tabCardsContainer.removeAllViews()

        val widthDp = resources.configuration.screenWidthDp
        val columns = when {
            widthDp >= 840 -> 4
            widthDp >= 600 -> 3
            widthDp >= 340 -> 2
            else -> 1
        }
        var activeCard: View? = null
        var row: LinearLayout? = null
        var col = 0
        for ((index, tab) in tabs.withIndex()) {
            val targetRow = row ?: LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }.also {
                tabCardsContainer.addView(it)
                row = it
            }
            val card = layoutInflater.inflate(R.layout.item_tab_card, targetRow, false)
            bindTabCard(card, index, tab)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (col < columns - 1) lp.marginEnd = dp(10)
            card.layoutParams = lp
            targetRow.addView(card)
            if (index == activeIndex) activeCard = card
            col++
            if (col == columns) {
                col = 0
                row = null
            }
        }
        // Keep the last row's cards at column width instead of stretching them.
        if (row != null && col > 0) {
            while (col < columns) {
                val spacer = View(this)
                val lp = LinearLayout.LayoutParams(0, 1, 1f)
                if (col < columns - 1) lp.marginEnd = dp(10)
                spacer.layoutParams = lp
                row.addView(spacer)
                col++
            }
        }
        if (scrollToActive) {
            val target = activeCard ?: return
            tabSwitcherScroll.post {
                val rowTop = (target.parent as? View)?.top ?: 0
                val top = (rowTop + target.top - dp(8)).coerceAtLeast(0)
                tabSwitcherScroll.smoothScrollTo(0, top)
            }
        }
    }

    private fun bindTabCard(card: View, index: Int, tab: Tab) {
        val active = index == activeIndex
        card.isSelected = active
        card.setBackgroundResource(
            if (tab.private) R.drawable.gloam_tab_card_private else R.drawable.gloam_tab_card
        )
        card.findViewById<FrameLayout>(R.id.tab_card_preview).background = previewGradient(tab)

        val title = tabLabel(tab)
        val host = Shield.hostOf(tab.url)
        val subtitle = when {
            tab.isHome -> getString(if (tab.private) R.string.private_home else R.string.gloam_home)
            host.isNotBlank() -> host
            else -> displayUrl(tab).ifBlank {
                getString(if (tab.private) R.string.private_window else R.string.new_tab)
            }
        }
        val monogramSource = when {
            tab.isHome -> ""
            host.isNotBlank() -> host
            else -> tab.title.ifBlank { tab.url }
        }
        val monogram = if (tab.isHome) {
            "G"
        } else {
            monogramSource.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "G"
        }

        card.findViewById<TextView>(R.id.tab_card_monogram).text = monogram
        card.findViewById<TextView>(R.id.tab_card_title).text = title
        card.findViewById<TextView>(R.id.tab_card_host).apply {
            text = subtitle
            setTextColor(Color.parseColor(if (tab.private) "#9CA3FF" else "#5BA8FF"))
        }
        card.findViewById<View>(R.id.tab_card_active).visibility =
            if (active) View.VISIBLE else View.GONE
        card.findViewById<View>(R.id.tab_card_private).visibility =
            if (tab.private) View.VISIBLE else View.GONE

        card.contentDescription = buildString {
            append(title)
            append(", ")
            append(subtitle)
            if (active) {
                append(", ")
                append(getString(R.string.tab_active))
            }
        }
        card.findViewById<View>(R.id.tab_card_close).setOnClickListener {
            val wasLast = tabs.size <= 1
            closeTab(index)
            if (wasLast) hideTabSwitcher()
        }
        card.setOnClickListener {
            hideTabSwitcher()
            showTab(index)
        }
    }

    private fun previewGradient(tab: Tab): GradientDrawable {
        val accent = when {
            tab.private -> Color.parseColor("#8B7BFF")
            tab.isHome -> Color.parseColor("#5BA8FF")
            else -> {
                val key = Shield.hostOf(tab.url).ifBlank { tab.title.ifBlank { "gloam" } }
                val palette = intArrayOf(
                    Color.parseColor("#5BA8FF"),
                    Color.parseColor("#7C5CFF"),
                    Color.parseColor("#3DDC97"),
                    Color.parseColor("#FF5C7A"),
                    Color.parseColor("#FFB454"),
                    Color.parseColor("#4FC3F7")
                )
                palette[(key.hashCode() and 0x7fffffff) % palette.size]
            }
        }
        val base = if (tab.private) Color.parseColor("#141A33") else Color.parseColor("#0F1620")
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(blendArgb(base, accent, 0.42f), blendArgb(base, accent, 0.86f))
        ).apply { cornerRadius = dp(12).toFloat() }
    }

    private fun blendArgb(from: Int, to: Int, ratio: Float): Int {
        val inv = 1f - ratio
        return Color.rgb(
            (Color.red(from) * inv + Color.red(to) * ratio).toInt().coerceIn(0, 255),
            (Color.green(from) * inv + Color.green(to) * ratio).toInt().coerceIn(0, 255),
            (Color.blue(from) * inv + Color.blue(to) * ratio).toInt().coerceIn(0, 255)
        )
    }

    private fun tabLabel(tab: Tab): String {
        if (tab.isHome) {
            return if (tab.private) privateLabel() else getString(R.string.new_tab)
        }
        val t = tab.title.trim()
        if (t.isNotEmpty()) return if (t.length > 80) t.take(80) else t
        val h = Shield.hostOf(tab.url)
        return if (h.isNotBlank()) h else if (tab.private) {
            privateLabel()
        } else {
            getString(R.string.new_tab)
        }
    }

    private fun displayUrl(tab: Tab): String =
        if (!tab.isHome && tab.url.startsWith("http", ignoreCase = true)) tab.url else ""

    private fun openPrivateWindow() {
        val intent = Intent(this, PrivateWindowActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure { toast("Could not open a private window.") }
    }

    private fun openNormalWindow() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure { toast("Could not open a normal window.") }
    }

    // ------------------------------------------------------------- navigation

    private fun makeClient(): WebViewClient = object : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            if (!prefs.shieldsEnabled) return null
            val url = request.url?.toString() ?: return null
            if (Shield.shouldBlock(url)) {
                return WebResourceResponse(
                    "text/plain", "utf-8", 200, "OK",
                    mapOf(), ByteArrayInputStream(ByteArray(0))
                )
            }
            return null
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val url = request.url?.toString() ?: return false
            if (request.isForMainFrame && prefs.shieldsEnabled) {
                val cleaned = Shield.cleanUrl(url)
                if (cleaned != url) {
                    view.loadUrl(cleaned)
                    return true
                }
            }
            // Let http/https load in this WebView; hand off other schemes.
            val scheme = request.url?.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") return false
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            val tab = tabForView(view) ?: return
            val u = url.orEmpty()
            if (isHomeUrl(u)) {
                tab.isHome = true
                tab.url = ""
                runCatching {
                    view.removeJavascriptInterface("Gloam")
                    view.addJavascriptInterface(HomeBridge(tab), "Gloam")
                }
                progress.visibility = View.GONE
            } else {
                if (tab.isHome) {
                    tab.isHome = false
                    runCatching { view.removeJavascriptInterface("Gloam") }
                }
                tab.url = u
                progress.visibility = View.VISIBLE
            }
            if (activeTab()?.id == tab.id) omnibox.setText(displayUrl(tab))
        }

        override fun onPageFinished(view: WebView, url: String?) {
            val tab = tabForView(view) ?: return
            val u = url.orEmpty()
            if (isHomeUrl(u)) {
                tab.isHome = true
                tab.url = ""
                tab.title = if (tab.private) privateLabel() else getString(R.string.new_tab)
            } else {
                if (tab.isHome) {
                    tab.isHome = false
                    runCatching { view.removeJavascriptInterface("Gloam") }
                }
                tab.url = u
                tab.title = view.title.orEmpty()
                if (!tab.private && u.startsWith("http", ignoreCase = true)) {
                    store.recordVisit(u, tab.title)
                }
            }
            progress.visibility = View.GONE
            if (activeTab()?.id == tab.id) {
                omnibox.setText(displayUrl(tab))
                updateNavButtons(tab)
            }
            refreshTabUi()
            if (!tab.private && !privateWindow && u.startsWith("http", ignoreCase = true)) {
                injectAutofill(tab, u)
            }
        }
    }

    private fun injectAutofill(tab: Tab, url: String) {
        if (tab.private || privateWindow) return
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        if (host.isBlank()) return
        val logins = runCatching { vault.matchingLogins(host) }.getOrDefault(emptyList())
        val profiles = runCatching { vault.profiles() }.getOrDefault(emptyList())
        if (logins.isEmpty() && profiles.isEmpty()) return
        val script = Autofill.scriptFor(url, logins, profiles) ?: return
        runCatching { tab.view.evaluateJavascript(script, null) }
    }

    private fun tabForView(view: WebView): Tab? = tabs.firstOrNull { it.view === view }

    private fun navigateFromOmnibox() {
        val text = omnibox.text.toString().trim()
        if (text.isEmpty()) return
        loadInActiveTab(resolveInput(text))
        omnibox.clearFocus()
    }

    private fun resolveInput(text: String): String {
        if (text.startsWith("http://", ignoreCase = true) ||
            text.startsWith("https://", ignoreCase = true)
        ) return text
        if (isLikelyUrl(text)) return "https://$text"
        return searchUrl(text)
    }

    private fun isLikelyUrl(text: String): Boolean {
        if (text.contains(' ')) return false
        if (text.startsWith("/")) return false
        val noScheme = text.substringBefore(":", text)
        if (":" in text && !text.contains(".")) return false
        return text.contains(".") && !text.contains(' ')
    }

    private fun searchUrl(query: String): String {
        val encoded = Uri.encode(query)
        return when (prefs.searchEngine) {
            "duckduckgo" -> "https://duckduckgo.com/?q=$encoded"
            "bing" -> "https://www.bing.com/search?q=$encoded"
            "brave" -> "https://search.brave.com/search?q=$encoded"
            "startpage" -> "https://www.startpage.com/sp/search?query=$encoded"
            "wikipedia" -> "https://en.wikipedia.org/w/index.php?search=$encoded"
            else -> "https://www.google.com/search?q=$encoded"
        }
    }

    private fun loadInActiveTab(url: String) {
        val tab = activeTab() ?: return
        loadInTab(tab, url)
    }

    /** Navigate [tab] to an http(s) URL, detaching the local home bridge first. */
    private fun loadInTab(tab: Tab, url: String) {
        val target = if (prefs.shieldsEnabled) Shield.cleanUrl(url) else url
        if (tab.isHome) {
            tab.isHome = false
            runCatching { tab.view.removeJavascriptInterface("Gloam") }
        }
        tab.url = target
        tab.title = ""
        tab.view.loadUrl(target)
        if (activeTab()?.id == tab.id) {
            omnibox.setText(displayUrl(tab))
            updateNavButtons(tab)
        }
    }

    // ------------------------------------------------------------------- menu

    private fun showMenu() {
        val items = ArrayList<Pair<String, () -> Unit>>()
        fun add(labelRes: Int, action: () -> Unit) {
            items.add(getString(labelRes) to action)
        }
        if (privateWindow) {
            add(R.string.new_private_tab) { addTab(private = true) }
            add(R.string.new_normal_window) { openNormalWindow() }
            add(R.string.home) { showHomeInActiveTab() }
            add(R.string.add_bookmark) { bookmarkCurrent() }
            add(R.string.bookmarks) { showBookmarks() }
            add(R.string.check_updates) { checkForUpdates(silent = false) }
            add(R.string.settings) { showSettings() }
            add(R.string.about) { showAbout() }
            add(R.string.close_private_window) { finishAndRemoveTask() }
        } else {
            add(R.string.new_tab) { addTab() }
            add(R.string.new_private_window) { openPrivateWindow() }
            add(R.string.home) { showHomeInActiveTab() }
            add(R.string.add_bookmark) { bookmarkCurrent() }
            add(R.string.bookmarks) { showBookmarks() }
            add(R.string.history) { showHistory() }
            add(R.string.import_from_browser) { showImportHub() }
            add(R.string.sync_with_windows) { showSync() }
            add(R.string.check_updates) { checkForUpdates(silent = false) }
            add(R.string.settings) { showSettings() }
            add(R.string.about) { showAbout() }
        }
        val labels = items.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setItems(labels) { _, which -> items[which].second() }
            .show()
    }

    // -------------------------------------------------------------- bookmarks

    private fun bookmarkCurrent() {
        val tab = activeTab() ?: return
        val url = tab.url
        if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) {
            toast("Open a page first")
            return
        }
        val title = tab.title.ifBlank { Shield.hostOf(url) }
        if (store.addBookmark(title, url)) toast("Bookmark saved") else toast("Already bookmarked")
    }

    private fun showBookmarks() {
        val items = store.bookmarks()
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.bookmarks)
                .setMessage(R.string.no_bookmarks)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val rows = items.map { (title, url) ->
            title.ifBlank { Shield.hostOf(url) } to url
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.bookmarks)
            .setAdapter(twoLineAdapter(rows)) { _, which ->
                addTab(target = items[which].second)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.remove_bookmark) { _, _ -> removeBookmarkDialog(items) }
        builder.show()
    }

    private fun removeBookmarkDialog(items: List<Pair<String, String>>) {
        val rows = items.map { (title, url) -> title.ifBlank { Shield.hostOf(url) } to url }
        AlertDialog.Builder(this)
            .setTitle(R.string.remove_bookmark)
            .setAdapter(twoLineAdapter(rows)) { _, which ->
                store.removeBookmark(items[which].second)
                toast("Bookmark removed")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showHistory() {
        val items = store.history()
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.history)
                .setMessage(R.string.no_history)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val rows = items.take(300).map { (url, title, at) ->
            title.ifBlank { Shield.hostOf(url) } to "$url  ·  ${timeAgo(at)}"
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.history)
            .setAdapter(twoLineAdapter(rows)) { _, which ->
                addTab(target = items[which].first)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.clear_history) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(R.string.clear_history)
                    .setMessage("Delete all browsing history on this device?")
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        store.clearHistory()
                        toast("History cleared")
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }

    // ----------------------------------------------------------------- import

    private fun showImportHub() {
        val browsers = ImportManager.installedBrowsers(this)
        val loginCount = runCatching { vault.logins().size }.getOrDefault(0)
        val profileCount = runCatching { vault.profiles().size }.getOrDefault(0)
        val layout = dialogBody()
        layout.addView(infoText("Bring bookmarks, history, passwords and contact/autofill details over from another browser. Android keeps other browsers' saved data in private app storage, so Gloam can check shared system-browser data where a browser exposes it, and import an export file you choose."))

        layout.addView(label("Installed browsers"))
        val browserRows = ArrayList<Pair<Button, ImportManager.BrowserApp>>()
        if (browsers.isEmpty()) {
            layout.addView(infoText("No other browsers detected on this device."))
        } else {
            for (browser in browsers) {
                val row = actionRowButton(browser.label)
                layout.addView(row)
                browserRows.add(row to browser)
            }
        }

        layout.addView(label("Import options"))
        val fileBtn = actionRowButton("Import from browser export file…")
        val systemBtn = actionRowButton("Check all browsers for shared bookmarks & history")
        val vaultBtn = actionRowButton("Passwords & autofill details ($loginCount logins · $profileCount details)")
        val autofillBtn = actionRowButton(getString(R.string.system_autofill_settings))
        layout.addView(fileBtn)
        layout.addView(systemBtn)
        layout.addView(vaultBtn)
        layout.addView(autofillBtn)
        layout.addView(infoText("Export files supported: bookmarks HTML (Chrome, Edge, Firefox, Samsung Internet, Brave…), Chrome/Firefox bookmarks JSON, Chrome/Edge password CSV, and CSV/JSON for history, passwords and contact details. Imported passwords and details are stored AES-256-GCM encrypted on this device (Android Keystore) and are never uploaded."))

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.import_from_browser)
            .setView(scrollDialogView(layout))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        for ((row, browser) in browserRows) {
            row.setOnClickListener { dialog.dismiss(); showBrowserImportDialog(browser) }
        }
        fileBtn.setOnClickListener { dialog.dismiss(); pickImportFile() }
        systemBtn.setOnClickListener { dialog.dismiss(); importSystemBrowserData() }
        vaultBtn.setOnClickListener { dialog.dismiss(); showVault() }
        autofillBtn.setOnClickListener { dialog.dismiss(); openAutofillSettings() }
        dialog.show()
    }

    private fun showBrowserImportDialog(browser: ImportManager.BrowserApp) {
        val layout = dialogBody()
        val pkg = browser.packageName.lowercase()
        val howTo = when {
            pkg.contains("chrome") || pkg.contains("brave") || pkg.contains("edge") || pkg.contains("emmx") ->
                "Bookmarks: open the bookmark manager and choose Export bookmarks (HTML file).\nPasswords: open Password Manager → Settings → Export passwords (CSV file).\nHistory and autofill details: export them from the browser's data-export / Takeout page as JSON or CSV."
            pkg.contains("firefox") || pkg.contains("mozilla") ->
                "Bookmarks: Bookmarks → Manage bookmarks → Export bookmarks (HTML file).\nPasswords: Logins and passwords → Export logins (CSV file).\nHistory: export history as JSON/CSV from the browser or a data-export tool."
            pkg.contains("samsung") || pkg.contains("sbrowser") ->
                "Bookmarks: Bookmarks → Menu → Export bookmarks (HTML file).\nPasswords and autofill: Samsung Internet uses Samsung Pass or Android autofill; export or switch to Android autofill.\nHistory: export from the browser's data-export page if available."
            else ->
                "In ${browser.label}, open the bookmark manager, password manager or data-export settings and choose Export (HTML, CSV or JSON)."
        }
        layout.addView(infoText(howTo))
        layout.addView(infoText("Android usually blocks apps from reading another browser's private bookmarks, history and passwords. Gloam can first check whether ${browser.label} exposes shared bookmarks/history through Android's browser provider. If it does not, export from ${browser.label} and choose the file here."))
        val checkBtn = actionRowButton("Check ${browser.label} shared bookmarks & history")
        val fileBtn = actionRowButton("Choose ${browser.label} export file…")
        layout.addView(checkBtn)
        layout.addView(fileBtn)
        val dialog = AlertDialog.Builder(this)
            .setTitle(browser.label)
            .setView(scrollDialogView(layout))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        checkBtn.setOnClickListener { dialog.dismiss(); importFromBrowserProvider(browser) }
        fileBtn.setOnClickListener { dialog.dismiss(); pickImportFile() }
        dialog.show()
    }

    private fun importFromBrowserProvider(browser: ImportManager.BrowserApp) {
        val appContext = applicationContext
        val label = browser.label
        toast("Checking $label shared data…")
        Thread {
            val summary = runCatching { ImportManager.importFromSystemBrowser(appContext, browser, store) }
                .getOrElse { ImportManager.Summary(detail = "Could not read shared browser data from $label.") }
            runOnUiThread { showImportSummary(summary, label) }
        }.start()
    }

    private fun pickImportFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, REQUEST_IMPORT_FILE) }
            .onFailure { toast("No file picker is available.") }
    }

    private fun importFromUri(uri: Uri) {
        val appContext = applicationContext
        toast("Reading export file…")
        Thread {
            try {
                val summary = ImportManager.importFromExportFile(appContext, uri, store, vault)
                runOnUiThread { showImportSummary(summary, "Import complete") }
            } catch (e: Exception) {
                val message = (e as? IllegalArgumentException)?.message ?: "Could not read that export file."
                runOnUiThread { showImportSummary(ImportManager.Summary(detail = message), "Import failed") }
            }
        }.start()
    }

    private fun importSystemBrowserData() {
        val appContext = applicationContext
        toast("Checking shared browser data…")
        Thread {
            val summary = runCatching { ImportManager.importFromSystemBrowsers(appContext, store) }
                .getOrElse { ImportManager.Summary(detail = "Could not read system browser data on this device.") }
            runOnUiThread { showImportSummary(summary, getString(R.string.import_from_browser)) }
        }.start()
    }

    private fun showImportSummary(summary: ImportManager.Summary, title: String) {
        val parts = ArrayList<String>()
        if (summary.bookmarks > 0) parts.add("${summary.bookmarks} new bookmarks")
        if (summary.history > 0) parts.add("${summary.history} new history items")
        if (summary.logins > 0) parts.add("${summary.logins} new logins")
        if (summary.profiles > 0) parts.add("${summary.profiles} new contact details")
        val message = buildString {
            if (parts.isNotEmpty()) append("Imported: ").append(parts.joinToString(" · ")).append("\n\n")
            append(summary.detail.ifBlank { if (summary.total > 0) "" else "Nothing new to import." })
        }.trim()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun openAutofillSettings() {
        val intents = arrayOf(
            Intent("android.settings.AUTOFILL_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            val opened = runCatching { startActivity(intent); true }.getOrDefault(false)
            if (opened) return
        }
        toast("Open Android Settings → Passwords & accounts → Autofill")
    }

    // ------------------------------------------------------- passwords & vault

    private fun showVault() {
        val logins = runCatching { vault.logins() }.getOrDefault(emptyList())
        val profiles = runCatching { vault.profiles() }.getOrDefault(emptyList())
        val layout = dialogBody()
        layout.addView(infoText("Saved passwords and contact details are encrypted with a key held by Android Keystore. On matching normal pages Gloam shows a fill chip — tap it to fill; forms are never submitted automatically. Private windows never autofill."))
        val loginsBtn = actionRowButton("${getString(R.string.saved_logins)} (${logins.size})")
        val profilesBtn = actionRowButton("${getString(R.string.saved_details)} (${profiles.size})")
        val addLoginBtn = actionRowButton(getString(R.string.add_login))
        val addProfileBtn = actionRowButton(getString(R.string.add_details))
        val autofillBtn = actionRowButton(getString(R.string.system_autofill_settings))
        layout.addView(loginsBtn)
        layout.addView(profilesBtn)
        layout.addView(addLoginBtn)
        layout.addView(addProfileBtn)
        layout.addView(autofillBtn)
        layout.addView(infoText("Other browsers' saved passwords cannot be read automatically on Android. Import an exported password CSV (Chrome/Edge/Brave) or JSON to bring them into this vault. Android's own autofill service (for example Google Password Manager) can also fill WebView login forms."))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Passwords & autofill")
            .setView(scrollDialogView(layout))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        loginsBtn.setOnClickListener { dialog.dismiss(); showLogins() }
        profilesBtn.setOnClickListener { dialog.dismiss(); showProfiles() }
        addLoginBtn.setOnClickListener { dialog.dismiss(); addLoginDialog() }
        addProfileBtn.setOnClickListener { dialog.dismiss(); addProfileDialog() }
        autofillBtn.setOnClickListener { dialog.dismiss(); openAutofillSettings() }
        dialog.show()
    }

    private fun showLogins() {
        val items = runCatching { vault.logins() }.getOrDefault(emptyList())
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.saved_logins)
                .setMessage("No saved logins yet. Import a password CSV/JSON or add one manually.")
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val rows = items.map { login ->
            val user = login.username.ifBlank { "(no username)" }
            "$user  ·  ${Shield.hostOf(login.url)}" to login.url
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.saved_logins)
            .setAdapter(twoLineAdapter(rows)) { _, which -> showLoginDetail(items[which]) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton("Remove") { _, _ -> pickRemoveLogin(items) }
            .show()
    }

    private fun showLoginDetail(login: Vault.Login, reveal: Boolean = false) {
        val password = if (reveal) login.password else "•".repeat(login.password.length.coerceIn(6, 16))
        val message = "Site: ${Shield.hostOf(login.url)}\nURL: ${login.url}\nUsername: ${login.username.ifBlank { "(none)" }}\nPassword: $password"
        val builder = AlertDialog.Builder(this)
            .setTitle(login.title.ifBlank { Shield.hostOf(login.url) })
            .setMessage(message)
        if (reveal) {
            builder.setPositiveButton(android.R.string.ok, null)
        } else {
            builder.setPositiveButton("Show password") { _, _ -> showLoginDetail(login, reveal = true) }
            builder.setNegativeButton(android.R.string.cancel, null)
        }
        builder.show()
    }

    private fun pickRemoveLogin(items: List<Vault.Login>) {
        val rows = items.map { login ->
            login.username.ifBlank { "(no username)" } to Shield.hostOf(login.url)
        }
        AlertDialog.Builder(this)
            .setTitle("Remove login")
            .setAdapter(twoLineAdapter(rows)) { _, which ->
                if (vault.removeLogin(items[which])) toast("Login removed") else toast("Could not update vault")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showProfiles() {
        val items = runCatching { vault.profiles() }.getOrDefault(emptyList())
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.saved_details)
                .setMessage("No saved contact details yet. Import a CSV/JSON export or add details manually.")
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val rows = items.map { p ->
            val title = p.name.ifBlank { p.email.ifBlank { p.phone.ifBlank { "Contact details" } } }
            val subtitle = listOf(p.email, p.phone, p.city, p.country).filter { it.isNotBlank() }.joinToString(" · ")
                .ifBlank { listOf(p.address, p.company).filter { it.isNotBlank() }.joinToString(" · ") }
                .ifBlank { "Saved contact details" }
            title to subtitle
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.saved_details)
            .setAdapter(twoLineAdapter(rows)) { _, which -> showProfileDetail(items[which]) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton("Remove") { _, _ -> pickRemoveProfile(items) }
            .show()
    }

    private fun showProfileDetail(profile: Vault.Profile) {
        val lines = ArrayList<String>()
        if (profile.name.isNotBlank()) lines.add("Name: ${profile.name}")
        if (profile.email.isNotBlank()) lines.add("Email: ${profile.email}")
        if (profile.phone.isNotBlank()) lines.add("Phone: ${profile.phone}")
        if (profile.address.isNotBlank()) lines.add("Address: ${profile.address}")
        if (profile.city.isNotBlank()) lines.add("City: ${profile.city}")
        if (profile.state.isNotBlank()) lines.add("State/Region: ${profile.state}")
        if (profile.zip.isNotBlank()) lines.add("ZIP/Postal code: ${profile.zip}")
        if (profile.country.isNotBlank()) lines.add("Country: ${profile.country}")
        if (profile.company.isNotBlank()) lines.add("Company: ${profile.company}")
        AlertDialog.Builder(this)
            .setTitle(R.string.saved_details)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun pickRemoveProfile(items: List<Vault.Profile>) {
        val rows = items.map { p ->
            p.name.ifBlank { p.email.ifBlank { p.phone.ifBlank { "Contact details" } } } to
                listOf(p.email, p.phone).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Saved details" }
        }
        AlertDialog.Builder(this)
            .setTitle("Remove details")
            .setAdapter(twoLineAdapter(rows)) { _, which ->
                if (vault.removeProfile(items[which])) toast("Details removed") else toast("Could not update vault")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addLoginDialog() {
        val layout = dialogBody()
        val siteField = field("Site or URL (e.g. example.com)", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val userField = field("Username or email", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val passField = field("Password", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        layout.addView(siteField)
        layout.addView(userField)
        layout.addView(passField)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_login)
            .setView(scrollDialogView(layout))
            .setPositiveButton("Save", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val site = siteField.text.toString().trim()
                val user = userField.text.toString().trim()
                val pass = passField.text.toString()
                if (site.isBlank() || user.isBlank() || pass.isBlank()) {
                    toast("Enter a site, username and password")
                    return@setOnClickListener
                }
                if (vault.addLogin(Vault.Login(site, user, pass))) {
                    dialog.dismiss()
                    toast("Login saved in encrypted vault")
                } else {
                    toast("Could not save that login")
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    private fun addProfileDialog() {
        val layout = dialogBody()
        val nameField = field("Full name", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        val emailField = field("Email", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val phoneField = field("Phone", inputType = InputType.TYPE_CLASS_PHONE)
        val addressField = field("Street address")
        val cityField = field("City")
        val stateField = field("State / Region")
        val zipField = field("ZIP / Postal code")
        val countryField = field("Country")
        val companyField = field("Company (optional)")
        listOf(nameField, emailField, phoneField, addressField, cityField, stateField, zipField, countryField, companyField)
            .forEach { layout.addView(it) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_details)
            .setView(scrollDialogView(layout))
            .setPositiveButton("Save", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameField.text.toString().trim()
                val email = emailField.text.toString().trim()
                val phone = phoneField.text.toString().trim()
                if (name.isBlank() && email.isBlank() && phone.isBlank()) {
                    toast("Enter at least a name, email or phone")
                    return@setOnClickListener
                }
                val profile = Vault.Profile(
                    name = name,
                    email = email,
                    phone = phone,
                    address = addressField.text.toString().trim(),
                    city = cityField.text.toString().trim(),
                    state = stateField.text.toString().trim(),
                    zip = zipField.text.toString().trim(),
                    country = countryField.text.toString().trim(),
                    company = companyField.text.toString().trim()
                )
                if (vault.addProfile(profile)) {
                    dialog.dismiss()
                    toast("Details saved in encrypted vault")
                } else {
                    toast("Could not save those details")
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    // ------------------------------------------------------------------ sync

    private fun showSync() {
        val layout = dialogBody()
        layout.addView(infoText(getString(R.string.sync_intro)))

        if (prefs.isPaired) {
            layout.addView(TextView(this).apply {
                text = getString(R.string.sync_paired, prefs.serverName.ifBlank { prefs.serverHost }) +
                    "\n" + getString(R.string.sync_last, if (prefs.lastSyncAt > 0) timeAgo(prefs.lastSyncAt) else "never")
                setTextColor(Color.parseColor("#3DDC97"))
                textSize = 13f
                setPadding(0, dp(8), 0, dp(10))
            })
        }

        val host = field(getString(R.string.sync_host_hint), prefs.serverHost, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field(getString(R.string.sync_port_hint), prefs.serverPort.toString(), InputType.TYPE_CLASS_NUMBER)
        val code = field(getString(R.string.sync_code_hint), inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        code.visibility = if (prefs.isPaired) View.GONE else View.VISIBLE
        layout.addView(host)
        layout.addView(port)
        layout.addView(code)

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.sync_title)
            .setView(scrollDialogView(layout))
        if (prefs.isPaired) {
            builder.setPositiveButton(R.string.sync_now) { _, _ ->
                syncNow(host.text.toString(), port.text.toString())
            }
            builder.setNeutralButton(R.string.sync_forget) { _, _ ->
                prefs.clearPairing()
                toast("Device forgotten. Pair again with a new code.")
            }
            builder.setNegativeButton(android.R.string.cancel, null)
        } else {
            builder.setPositiveButton(R.string.sync_pair) { _, _ ->
                pairDevice(host.text.toString(), port.text.toString(), code.text.toString())
            }
            builder.setNegativeButton(android.R.string.cancel, null)
        }
        builder.show()
    }

    private fun pairDevice(host: String, portText: String, code: String) {
        val port = portText.toIntOrNull() ?: Prefs.DEFAULT_PORT
        val cleanCode = code.replace("-", "").replace(" ", "").uppercase()
        if (host.isBlank() || cleanCode.length != 12) {
            toast("Enter the Windows host and the 12-character pairing code")
            return
        }
        val deviceName = Build.MODEL ?: "Android device"
        Thread {
            try {
                val result = SyncClient.pair(host, port, cleanCode, prefs.deviceId, deviceName)
                prefs.serverHost = host.trim()
                prefs.serverPort = port
                prefs.deviceToken = result.deviceToken
                prefs.deviceName = deviceName
                prefs.serverName = result.serverName
                // Pull the existing Windows bookmarks/history once after pairing.
                val snapshot = SyncClient.snapshot(host, port, result.deviceToken)
                val (addedBm, addedH) = store.mergeRemote(snapshot.bookmarks, snapshot.history)
                prefs.lastSyncAt = System.currentTimeMillis() / 1000
                prefs.lastReceivedBookmarks = addedBm
                prefs.lastReceivedHistory = addedH
                runOnUiThread {
                    toast("Paired with ${result.serverName.ifBlank { host }}")
                    if (addedBm + addedH > 0) {
                        toast("Pulled $addedBm bookmarks · $addedH history items")
                    }
                }
            } catch (e: SyncClient.SyncException) {
                runOnUiThread { toast(e.message ?: "Pairing failed") }
            }
        }.start()
    }

    private fun syncNow(host: String, portText: String) {
        val port = portText.toIntOrNull() ?: prefs.serverPort
        if (!prefs.isPaired) {
            toast("Pair first with the code shown in Gloam on Windows")
            return
        }
        val deviceName = prefs.deviceName.ifBlank { Build.MODEL ?: "Android device" }
        val bookmarks = store.syncBookmarks()
        val history = store.syncHistory()
        Thread {
            try {
                val result = SyncClient.sync(
                    host, port, prefs.deviceToken, prefs.deviceId, deviceName,
                    bookmarks, history
                )
                val (addedBm, addedH) = store.mergeRemote(result.bookmarks, result.history)
                prefs.serverHost = host.trim()
                prefs.serverPort = port
                prefs.serverName = result.deviceName
                prefs.lastSyncAt = System.currentTimeMillis() / 1000
                prefs.lastSentBookmarks = bookmarks.size
                prefs.lastSentHistory = history.size
                prefs.lastReceivedBookmarks = result.receivedBookmarks
                prefs.lastReceivedHistory = result.receivedHistory
                runOnUiThread {
                    toast(
                        getString(
                            R.string.sync_result,
                            bookmarks.size, history.size,
                            result.receivedBookmarks, result.receivedHistory
                        )
                    )
                }
            } catch (e: SyncClient.SyncException) {
                runOnUiThread { toast(e.message ?: "Sync failed") }
            }
        }.start()
    }

    // -------------------------------------------------------------- settings

    private fun showSettings() {
        val layout = dialogBody()
        layout.addView(label("Homepage"))
        val home = field("Homepage (optional)", prefs.homePage, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        layout.addView(home)
        layout.addView(label("Search engine"))
        val engines = arrayOf("Google", "DuckDuckGo", "Brave Search", "Bing", "Startpage", "Wikipedia")
        val engineValues = arrayOf("google", "duckduckgo", "brave", "bing", "startpage", "wikipedia")
        val current = engineValues.indexOf(prefs.searchEngine).coerceAtLeast(0)
        val engineGroup = RadioGroup(this)
        engines.forEachIndexed { i, name ->
            engineGroup.addView(RadioButton(this).apply {
                id = i
                text = name
                isChecked = i == current
                setTextColor(Color.parseColor("#E8EDF3"))
                textSize = 14f
            })
        }
        layout.addView(engineGroup)

        val shields = Switch(this).apply {
            text = "Block ads & trackers"
            isChecked = prefs.shieldsEnabled
            setTextColor(Color.parseColor("#E8EDF3"))
            setPadding(0, dp(14), 0, 0)
        }
        layout.addView(shields)
        val autoUpdate = Switch(this).apply {
            text = getString(R.string.update_settings_auto)
            isChecked = prefs.autoCheckUpdates
            setTextColor(Color.parseColor("#E8EDF3"))
            setPadding(0, dp(14), 0, 0)
        }
        layout.addView(autoUpdate)
        layout.addView(infoText(getString(R.string.update_settings_auto_desc)))

        val importBtn = actionRowButton(getString(R.string.import_from_browser))
        val vaultBtn = actionRowButton("Passwords & autofill details")
        val checkNow = actionRowButton(getString(R.string.check_updates))
        layout.addView(label("Data & updates"))
        layout.addView(importBtn)
        layout.addView(vaultBtn)
        layout.addView(checkNow)

        fun saveFields() {
            prefs.homePage = home.text.toString()
            prefs.shieldsEnabled = shields.isChecked
            prefs.autoCheckUpdates = autoUpdate.isChecked
            val sel = engineGroup.checkedRadioButtonId
            if (sel >= 0) prefs.searchEngine = engineValues[sel]
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(scrollDialogView(layout))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                saveFields()
                toast("Settings saved")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        importBtn.setOnClickListener { saveFields(); dialog.dismiss(); showImportHub() }
        vaultBtn.setOnClickListener { saveFields(); dialog.dismiss(); showVault() }
        checkNow.setOnClickListener { saveFields(); dialog.dismiss(); checkForUpdates(silent = false) }
        dialog.show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.about)
            .setMessage(getString(R.string.about_body) + "\n\n" + getString(R.string.credit) + " · © 2026")
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // --------------------------------------------------------------- updates
    // The update source is a built-in constant in UpdateClient; nothing about
    // it (host, repository, URL) is shown or linked in the UI.

    private fun currentVersionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0" }
            .getOrDefault("0.0.0")

    private fun maybeCheckForUpdates() {
        if (!prefs.autoCheckUpdates) return
        checkForUpdates(silent = true)
    }

    private fun checkForUpdates(silent: Boolean) {
        val current = versionNameValue
        if (!silent) toast(getString(R.string.update_checking))
        Thread {
            val result = try {
                UpdateClient.check(current)
            } catch (_: UpdateClient.UpdateException) {
                null
            }
            runOnUiThread {
                when {
                    result == null -> if (!silent) toast(getString(R.string.update_check_failed))
                    result.available && result.tag.isNotBlank() -> {
                        // A manual check always shows the prompt, even if the
                        // user previously chose "Later"; startup checks stay quiet
                        // for a dismissed release tag.
                        if (!silent || result.tag != prefs.dismissedUpdateTag) {
                            showUpdatePrompt(result)
                        }
                    }
                    !silent -> toast(getString(R.string.update_up_to_date))
                }
            }
        }.start()
    }

    private fun showUpdatePrompt(info: UpdateClient.UpdateInfo) {
        val container = dialogBody()
        container.addView(TextView(this).apply {
            text = getString(R.string.update_message, info.version)
            setTextColor(Color.parseColor("#E8EDF3"))
            textSize = 14f
        })
        val notes = info.notes.trim()
        if (notes.isNotBlank()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.update_whats_new)
                setTextColor(Color.parseColor("#7D8A99"))
                textSize = 11f
                setPadding(0, dp(12), 0, dp(4))
            })
            container.addView(TextView(this).apply {
                text = notes
                setTextColor(Color.parseColor("#A9B6C5"))
                textSize = 13f
                setLineSpacing(0f, 1.15f)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.update_available)
            .setView(scrollDialogView(container))
            .setPositiveButton(R.string.update_now) { _, _ -> downloadAndInstall(info) }
            .setNegativeButton(R.string.update_later) { _, _ -> prefs.dismissedUpdateTag = info.tag }
            .show()
    }

    private fun downloadAndInstall(info: UpdateClient.UpdateInfo) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(20), dp(8), dp(20), dp(8)) }
        }
        val label = TextView(this).apply {
            text = getString(R.string.update_downloading, 0)
            setTextColor(Color.parseColor("#A9B6C5"))
            textSize = 13f
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.update_available)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label)
                addView(progressBar)
            })
            .setCancelable(false)
            .setNegativeButton(R.string.update_cancel) { d, _ ->
                cancelled.set(true)
                d.dismiss()
            }
            .show()

        val safeName = info.apkName.ifBlank { "Gloam-update.apk" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(filesDir, "updates/$safeName")
        Thread {
            try {
                val file = UpdateClient.downloadApk(info.apkUrl, dest, info.apkSize, info.apkDigest, { pct ->
                    runOnUiThread {
                        progressBar.progress = pct
                        label.text = getString(R.string.update_downloading, pct)
                    }
                }) { cancelled.get() }
                runOnUiThread {
                    dialog.dismiss()
                    installApk(file)
                }
            } catch (e: UpdateClient.UpdateException) {
                runOnUiThread {
                    dialog.dismiss()
                    if (e.message != "cancelled") toast(e.message ?: "Update failed.")
                }
            } catch (_: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    toast("Update failed.")
                }
            }
        }.start()
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            toast(getString(R.string.update_allow_install))
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
            .onFailure { toast("Could not open the installer.") }
    }

    // ------------------------------------------------------------ UI helpers

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun dialogBody(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(4))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun scrollDialogView(view: View): ScrollView = ScrollView(this).apply {
        isFillViewport = false
        addView(view, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#A9B6C5"))
        textSize = 13f
        setLineSpacing(0f, 1.2f)
        setPadding(0, dp(2), 0, dp(10))
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#A9B6C5"))
        textSize = 12f
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun field(
        hint: String,
        value: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        this.inputType = inputType
        isSingleLine = true
        setTextColor(Color.parseColor("#E8EDF3"))
        setHintTextColor(Color.parseColor("#7D8A99"))
        textSize = 14f
        setBackgroundResource(R.drawable.gloam_field)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }

    private fun actionRowButton(text: String): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextColor(Color.parseColor("#E8EDF3"))
        textSize = 14f
        setBackgroundResource(R.drawable.gloam_row)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minHeight = 0
        minimumHeight = 0
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }

    private fun twoLineAdapter(rows: List<Pair<String, String>>): BaseAdapter {
        return object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): Any = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val view = convertView ?: layoutInflater.inflate(
                    android.R.layout.simple_list_item_2, parent, false
                )
                val text1 = view.findViewById<TextView>(android.R.id.text1)
                val text2 = view.findViewById<TextView>(android.R.id.text2)
                text1.text = rows[position].first
                text1.setTextColor(Color.parseColor("#E8EDF3"))
                text1.textSize = 15f
                text1.maxLines = 2
                text1.ellipsize = TextUtils.TruncateAt.END
                text2.text = rows[position].second
                text2.setTextColor(Color.parseColor("#A9B6C5"))
                text2.textSize = 12f
                text2.maxLines = 2
                text2.ellipsize = TextUtils.TruncateAt.END
                return view
            }
        }
    }

    // ----------------------------------------------------------------- utils

    private fun toast(message: String) =
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }

    private fun timeAgo(epochSeconds: Long): String {
        val delta = System.currentTimeMillis() / 1000 - epochSeconds
        return when {
            delta < 60 -> "just now"
            delta < 3600 -> "${delta / 60}m ago"
            delta < 86_400 -> "${delta / 3600}h ago"
            delta < 7 * 86_400 -> "${delta / 86_400}d ago"
            else -> "${delta / (7 * 86_400)}w ago"
        }
    }

    companion object {
        private const val REQUEST_IMPORT_FILE = 4101
        private val NORMAL_BG = Color.parseColor("#070A0F")
        private val PRIVATE_BG = Color.parseColor("#0A0C1A")
        private val PRIVATE_SURFACE = Color.parseColor("#12172B")
    }
}
