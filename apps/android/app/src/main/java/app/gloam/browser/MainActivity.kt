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
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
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
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.abs

/**
 * Gloam for Android — the quiet browser. Built for architecture.
 *
 * A WebView browser with a rebuilt Blue Hour UI system: edge-to-edge chrome
 * with a floating toolbar card, a full-screen card tab switcher, an in-activity
 * bottom-sheet host for every menu and panel, custom snackbar feedback, local
 * bookmarks and history, encrypted imported passwords/autofill details,
 * separate private windows, and one-time-pairing local-network sync to Gloam
 * on Windows. All controls are built through [GloamUi] so the app keeps one
 * coherent look across every surface.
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

    private lateinit var root: FrameLayout
    private lateinit var chromeRoot: View
    private lateinit var toolbar: View
    private lateinit var content: FrameLayout
    private lateinit var omnibox: EditText
    private lateinit var omniboxIcon: ImageView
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
    private lateinit var privateBannerWrap: View
    private lateinit var privateBanner: TextView
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnMenu: ImageButton

    // Bottom-sheet host
    private lateinit var sheetRoot: View
    private lateinit var sheetScrim: View
    private lateinit var sheetPanel: View
    private lateinit var sheetScroll: ScrollView
    private lateinit var sheetBody: LinearLayout
    private lateinit var sheetFooter: LinearLayout
    private lateinit var sheetTitle: TextView
    private lateinit var sheetSubtitle: TextView
    private var sheetOpen = false
    private var sheetPrivate = false

    // Snackbar
    private lateinit var snack: View
    private lateinit var snackText: TextView
    private val snackHandler = Handler(Looper.getMainLooper())
    private var snackHide: Runnable? = null

    // Fullscreen (video / Fullscreen API) — hides all chrome + system bars.
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Auto-hide bottom toolbar while scrolling down.
    private var toolbarHidden = false

    // Find-in-page
    private var findActive = false
    private var findMatches = 0
    private var findIndex = -1
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView

    /**
     * A browser tab. [view] is the view actually shown in the content area — a
     * [WebView] for ordinary web tabs, or a native panel container for panel
     * tabs (Settings, History, Bookmarks, …). [webView] is null for panel tabs,
     * so every web-only operation guards on it.
     */
    private data class Tab(
        val id: Int,
        val view: View,
        val webView: WebView?,
        var url: String = "",
        var title: String = "",
        val private: Boolean = false,
        @Volatile var isHome: Boolean = false,
        val isPanel: Boolean = false,
        var isReader: Boolean = false
    )

    private val tabs = ArrayList<Tab>()
    private var activeIndex = -1
    private var nextTabId = 1

    /** Builders that (re)create the native content of each panel tab. */
    private val panelBuilders = HashMap<Int, () -> View>()

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        store = BrowserStore.get(this)
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        chromeRoot = findViewById(R.id.chrome_root)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        omnibox = findViewById(R.id.omnibox)
        omniboxIcon = findViewById(R.id.omnibox_icon)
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
        privateBannerWrap = findViewById(R.id.private_banner_wrap)
        privateBanner = findViewById(R.id.private_banner)
        btnBack = findViewById(R.id.btn_back)
        btnForward = findViewById(R.id.btn_forward)
        btnReload = findViewById(R.id.btn_reload)
        btnMenu = findViewById(R.id.btn_menu)

        sheetRoot = findViewById(R.id.sheet_root)
        sheetScrim = findViewById(R.id.sheet_scrim)
        sheetPanel = findViewById(R.id.sheet_panel)
        sheetScroll = findViewById(R.id.sheet_scroll)
        sheetBody = findViewById(R.id.sheet_body)
        sheetFooter = findViewById(R.id.sheet_footer)
        sheetTitle = findViewById(R.id.sheet_title)
        sheetSubtitle = findViewById(R.id.sheet_subtitle)
        snack = findViewById(R.id.snack)
        snackText = findViewById(R.id.snack_text)

        findBar = findViewById(R.id.find_bar)
        findInput = findViewById(R.id.find_input)
        findCount = findViewById(R.id.find_count)
        findViewById<View>(R.id.find_prev).setOnClickListener { activeTab()?.webView?.findNext(false) }
        findViewById<View>(R.id.find_next).setOnClickListener { activeTab()?.webView?.findNext(true) }
        findViewById<View>(R.id.find_close).setOnClickListener { hideFindBar() }
        findInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO) {
                runFind(findInput.text.toString())
                true
            } else false
        }
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                runFind(s?.toString().orEmpty())
            }
        })

        applyEdgeToEdge()

        btnBack.setOnClickListener { activeTab()?.webView?.goBack() }
        btnForward.setOnClickListener { activeTab()?.webView?.goForward() }
        btnReload.setOnClickListener {
            val tab = activeTab() ?: return@setOnClickListener
            if (tab.isPanel) return@setOnClickListener
            if (tab.isHome) showHome(tab) else tab.webView?.reload()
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
        findViewById<View>(R.id.btn_sheet_close).setOnClickListener { closeSheet() }
        sheetScrim.setOnClickListener { closeSheet() }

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
            content.removeView(tab.view)
            tab.webView?.stopLoading()
            tab.webView?.destroy()
        }
        tabs.clear()
        panelBuilders.clear()
        super.onDestroy()
    }

    @Deprecated("Handled explicitly for WebView back navigation")
    override fun onBackPressed() {
        if (customView != null) {
            exitCustomView()
            return
        }
        if (sheetOpen) {
            closeSheet()
            return
        }
        if (tabSwitcherShown) {
            hideTabSwitcher()
            return
        }
        val tab = activeTab()
        if (tab != null && !tab.isPanel && tab.webView?.canGoBack() == true) {
            tab.webView?.goBack()
            return
        }
        // Panel tabs and the last web tab: close the current tab (a panel tab
        // simply disappears; the previous tab, or a fresh home tab, shows).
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
        val privateBg = Color.parseColor(GloamUi.PRIVATE_BG)
        root.setBackgroundColor(privateBg)
        chromeRoot.setBackgroundColor(privateBg)
        toolbar.setBackgroundResource(R.drawable.gloam_toolbar_private)
        content.setBackgroundColor(privateBg)
        tabSwitcher.setBackgroundColor(privateBg)
        privateBanner.text = getString(R.string.private_window_on)
        privateBanner.setTextColor(Color.parseColor(GloamUi.PRIVATE))
        tabDock.setBackgroundResource(R.drawable.gloam_tab_dock_private)
        findViewById<ImageView>(R.id.tab_dock_icon).setColorFilter(Color.parseColor(GloamUi.PRIVATE))
        findViewById<ImageView>(R.id.tab_switcher_icon).setColorFilter(Color.parseColor(GloamUi.PRIVATE))
        btnSwitcherNewTab.setBackgroundResource(R.drawable.gloam_button_primary_private)
        btnSwitcherNewTab.setTextColor(privateBg)
        btnSwitcherNewTab.text = getString(R.string.new_private_tab)
        btnSwitcherOtherWindow.text = getString(R.string.new_normal_window)
        omniboxIcon.setColorFilter(Color.parseColor(GloamUi.PRIVATE))
        sheetPrivate = true
    }

    // ------------------------------------------------------------- fullscreen

    /**
     * Shows a web-requested fullscreen view (video player or Fullscreen API)
     * over everything and hides the browser chrome plus the system bars, so
     * YouTube & friends get a genuinely immersive surface.
     */
    private fun enterCustomView(view: View, callback: WebChromeClient.CustomViewCallback?) {
        if (customView != null) {
            callback?.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        hideKeyboard()
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        root.addView(view)
        view.elevation = 40f
        chromeRoot.visibility = View.GONE
        tabSwitcher.visibility = View.GONE
        setSystemBarsImmersive(true)
    }

    /** Tears down the fullscreen view and restores the chrome + system bars. */
    private fun exitCustomView() {
        val view = customView ?: return
        customView = null
        runCatching { root.removeView(view) }
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        chromeRoot.visibility = View.VISIBLE
        if (!tabSwitcherShown) tabSwitcher.visibility = View.GONE
        setSystemBarsImmersive(false)
    }

    /** Hides / restores the status and navigation bars (immersive, swipe-to-return). */
    private fun setSystemBarsImmersive(immersive: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val controller = window.insetsController ?: return
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_BARS_BY_SWIPE
                if (immersive) {
                    controller.hide(WindowInsets.Type.systemBars())
                } else {
                    controller.show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                val decor = window.decorView
                decor.systemUiVisibility = if (immersive) {
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                } else {
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                }
            }
        }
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

                override fun onShowCustomView(
                    view: View?,
                    callback: CustomViewCallback?
                ) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    enterCustomView(view, callback)
                }

                override fun onHideCustomView() {
                    exitCustomView()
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
                // Force-dark sites that lack a dark theme (opt-in from Settings).
                runCatching {
                    setForceDark(if (prefs.forceDark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF)
                    setAlgorithmicDarkeningAllowed(prefs.forceDark)
                }
                userAgentString = userAgentString?.replace("Chrome/", "Gloam/$versionNameValue Chrome/")
            }
            // Auto-hide the bottom toolbar while scrolling down; reveal on scroll up.
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                onWebScroll(scrollY, oldScrollY)
            }
            // Report find-in-page match counts to the find bar.
            runCatching {
                setFindListener { ordinal, matches, done ->
                    if (done) {
                        findIndex = ordinal
                        findMatches = matches
                        if (findActive) updateFindCount()
                    }
                }
            }
            // File downloads go to the system DownloadManager and are tracked.
            setDownloadListener { url, _, _, mimeType, _ ->
                startSystemDownload(url, mimeType)
            }
        }
        // Edge swipes navigate back/forward; a downward drag at the top of the
        // page pull-to-refreshes. The listener returns false so normal page
        // scrolling, taps and forms are untouched.
        val edgeSwipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > dp(64) && abs(dx) > abs(dy) * 2 && abs(velocityX) > 200) {
                    val edge = dp(32)
                    if (e1.x < edge && dx > 0) {
                        web.goBack()
                        return true
                    }
                    if (web.width > 0 && e1.x > web.width - edge && dx < 0) {
                        web.goForward()
                        return true
                    }
                }
                return false
            }
        })
        var downY = 0f
        var downX = 0f
        var pulledFromTop = false
        web.setOnTouchListener { _, event ->
            edgeSwipe.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    downX = event.x
                    pulledFromTop = web.scrollY <= 0
                }
                MotionEvent.ACTION_UP -> {
                    if (pulledFromTop && event.y - downY > dp(130) &&
                        abs(event.x - downX) < dp(90)
                    ) {
                        web.reload()
                    }
                }
            }
            false
        }
        val tab = Tab(nextTabId++, web, web, private = isPrivate)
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

    /**
     * Opens a native panel (Settings, History, Bookmarks, Sync, Import, Vault,
     * About, Update) in its OWN tab, leaving the tab the user was on intact.
     * [build] returns the panel's root view and is re-run whenever the panel
     * becomes active so live data (history counts, vault entries, …) stays
     * fresh. The panel gets a `gloam://`-style [url] for the tab card/omnibox.
     */
    private fun openPanelTab(
        title: String,
        url: String,
        build: () -> View
    ) {
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(if (privateWindow) PRIVATE_BG else NORMAL_BG)
        }
        val tab = Tab(
            nextTabId++, container, null,
            url = url, title = title,
            private = privateWindow, isPanel = true
        )
        panelBuilders[tab.id] = build
        tabs.add(tab)
        showTab(tabs.lastIndex)
        refreshTabUi()
    }

    /** Re-run the active panel's builder so its content updates in place. */
    private fun refreshActivePanel() {
        val tab = activeTab() ?: return
        if (!tab.isPanel) return
        val container = tab.view as? ViewGroup ?: return
        container.removeAllViews()
        panelBuilders[tab.id]?.invoke()?.let { built ->
            container.addView(
                built,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    /** Scrollable panel body: returns the ScrollView and its content column. */
    private fun panelScroll(): Pair<ScrollView, LinearLayout> {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(
                GloamUi.dp(this@MainActivity, 18), GloamUi.dp(this@MainActivity, 6),
                GloamUi.dp(this@MainActivity, 18), GloamUi.dp(this@MainActivity, 26)
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        scroll.addView(body)
        return scroll to body
    }

    /** Large title + muted subtitle used at the top of every panel. */
    private fun panelHeader(title: String, subtitle: String?): View {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = GloamUi.dp(this@MainActivity, 14) }
        }
        head.addView(GloamUi.text(this, title, 24f, GloamUi.TEXT, GloamUi.DISPLAY_FAMILY, 700))
        if (!subtitle.isNullOrBlank()) {
            head.addView(GloamUi.text(this, subtitle, 12.5f, GloamUi.TEXT_MUTED, maxLines = 3).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = GloamUi.dp(this@MainActivity, 4) }
            })
        }
        return head
    }

    /** Render the local start/home screen instantly in [tab] (normal or private variant). */
    private fun showHome(tab: Tab) {
        tab.isHome = true
        tab.url = ""
        tab.title = if (tab.private) privateLabel() else getString(R.string.new_tab)
        val web = tab.webView ?: return
        runCatching {
            web.removeJavascriptInterface("Gloam")
            web.addJavascriptInterface(HomeBridge(tab), "Gloam")
        }
        val html = HomePage.html(tab.private, engineLabel(), prefs.shieldsEnabled, versionNameValue)
        web.loadDataWithBaseURL(HomePage.BASE_URL, html, "text/html", "utf-8", null)
        if (activeTab()?.id == tab.id) {
            omnibox.setText("")
            updateNavButtons(tab)
            updateOmniboxIcon(tab)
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
        panelBuilders.remove(tab.id)
        tab.webView?.stopLoading()
        tab.webView?.destroy()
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
        // Rebuild native panel content so it is always fresh when shown.
        if (tab.isPanel) {
            val container = tab.view as? ViewGroup
            container?.removeAllViews()
            panelBuilders[tab.id]?.invoke()?.let { built ->
                container?.addView(
                    built,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }
        for ((i, t) in tabs.withIndex()) {
            t.view.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        content.removeAllViews()
        content.addView(tab.view)
        omnibox.setText(displayUrl(tab))
        omnibox.setSelection(omnibox.text.length)
        updateNavButtons(tab)
        updateOmniboxIcon(tab)
        updatePrivateBanner()
        refreshTabUi()
    }

    private fun updateNavButtons(tab: Tab) {
        val canBack = tab.webView?.canGoBack() ?: false
        val canForward = tab.webView?.canGoForward() ?: false
        btnBack.isEnabled = canBack
        btnForward.isEnabled = canForward
        btnBack.alpha = if (canBack) 1f else 0.35f
        btnForward.alpha = if (canForward) 1f else 0.35f
    }

    private fun updatePrivateBanner() {
        val show = privateWindow || activeTab()?.private == true
        privateBannerWrap.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            privateBanner.text = if (privateWindow) {
                getString(R.string.private_window_on)
            } else {
                getString(R.string.private_mode_on)
            }
        }
    }

    /** Leading omnibox glyph: lock for https, globe for other schemes, search at home. */
    private fun updateOmniboxIcon(tab: Tab?) {
        val url = tab?.url.orEmpty()
        val accent = if (tab?.private == true || privateWindow) GloamUi.PRIVATE else GloamUi.TEXT_MUTED
        val icon = when {
            tab == null -> R.drawable.ic_search
            tab.isPanel -> R.drawable.ic_settings
            tab.isHome || url.isBlank() -> R.drawable.ic_search
            url.startsWith("https://", ignoreCase = true) -> R.drawable.ic_lock
            else -> R.drawable.ic_globe
        }
        omniboxIcon.setImageResource(icon)
        omniboxIcon.setColorFilter(Color.parseColor(accent))
    }

    // ---------------------------------------------------- auto-hide toolbar

    /** Reveals/hides the bottom toolbar based on scroll direction. */
    private fun onWebScroll(scrollY: Int, oldScrollY: Int) {
        if (sheetOpen || tabSwitcherShown || customView != null) return
        when {
            scrollY <= 0 -> showToolbar()
            scrollY > oldScrollY && scrollY > dp(72) -> hideToolbar()
            scrollY < oldScrollY -> showToolbar()
        }
    }

    private fun hideToolbar() {
        if (toolbarHidden) return
        toolbarHidden = true
        toolbar.animate().cancel()
        toolbar.animate()
            .translationY(dp(110).toFloat())
            .alpha(0f)
            .setDuration(180)
            .start()
    }

    private fun showToolbar() {
        if (!toolbarHidden) return
        toolbarHidden = false
        toolbar.animate().cancel()
        toolbar.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(180)
            .start()
    }

    /** Applies a saved per-website zoom before a navigation (best effort). */
    private fun applySiteZoom(web: WebView, url: String) {
        val host = Shield.hostOf(url)
        val zoom = prefs.siteZoom(host)
        if (zoom != 1f) {
            runCatching { web.setInitialScale((zoom * 100).toInt().coerceIn(25, 500)) }
        }
    }

    // ------------------------------------------------------- find in page

    private fun showFindBar() {
        if (activeTab()?.webView == null) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        findActive = true
        findBar.visibility = View.VISIBLE
        findInput.setText("")
        findInput.requestFocus()
        runCatching {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideFindBar() {
        findActive = false
        findBar.visibility = View.GONE
        findCount.text = ""
        findInput.setText("")
        runCatching {
            activeTab()?.webView?.evaluateJavascript(
                "window.getSelection() && window.getSelection().removeAllRanges();", null
            )
        }
        hideKeyboard()
    }

    private fun runFind(query: String) {
        val web = activeTab()?.webView ?: return
        if (query.isBlank()) {
            findMatches = 0
            findIndex = -1
            findCount.text = ""
            runCatching { web.findAllAsync("") }
            return
        }
        web.findAllAsync(query)
    }

    private fun updateFindCount() {
        findCount.text = when {
            findMatches == 0 ->
                if (findInput.text.isNotEmpty()) getString(R.string.find_no_matches) else ""
            else -> "${findIndex + 1}/$findMatches"
        }
    }

    /** Re-applies the force-dark preference to every open web tab. */
    private fun applyForceDarkToTabs() {
        for (tab in tabs) {
            val web = tab.webView ?: continue
            runCatching {
                web.settings.setForceDark(
                    if (prefs.forceDark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
                )
                web.settings.setAlgorithmicDarkeningAllowed(prefs.forceDark)
            }
        }
    }

    // --------------------------------------------------------- reader mode

    /** Toggles a clean, text-focused reading view for the current page. */
    private fun toggleReaderMode() {
        val tab = activeTab() ?: return
        val web = tab.webView ?: return
        if (tab.url.isBlank() || isHomeUrl(tab.url)) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        if (tab.isReader) {
            tab.isReader = false
            web.loadUrl(tab.url)
            toast(getString(R.string.reader_off))
        } else {
            tab.isReader = true
            runCatching { web.evaluateJavascript(READER_JS, null) }
            toast(getString(R.string.reader_on))
        }
    }

    // ------------------------------------------------------------ downloads

    /** Hands a download to the system DownloadManager and records it. */
    private fun startSystemDownload(url: String, mimeType: String?) {
        runCatching {
            val fileName = url.substringAfterLast('/').substringBefore('?')
                .ifBlank { "gloam-download" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val request = android.app.DownloadManager.Request(Uri.parse(url))
                .setMimeType(mimeType ?: "application/octet-stream")
                .setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setTitle(getString(R.string.app_name))
                .setDestinationInExternalPublicDir(
                    android.os.Environment.DIRECTORY_DOWNLOADS, fileName
                )
            val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
            val id = dm.enqueue(request)
            prefs.addDownload(id, fileName, url)
            toast(getString(R.string.download_started))
        }.onFailure { toast(getString(R.string.download_failed)) }
    }

    /** Lists downloads Gloam has started; tapping opens a completed file. */
    private fun showDownloads() {
        openPanelTab(getString(R.string.downloads), "gloam://downloads") {
            val (scroll, body) = panelScroll()
            body.addView(panelHeader(getString(R.string.downloads), null))
            val items = prefs.downloads()
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_import, getString(R.string.no_downloads)))
            } else {
                val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
                for ((id, title, url) in items) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_file, title, Shield.hostOf(url),
                            accentHex = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT,
                            trailingIconRes = R.drawable.ic_external,
                            trailingTintHex = GloamUi.BLUEPRINT,
                            onTrailingClick = { openDownload(dm, id) }
                        ) { openDownload(dm, id) }
                    )
                }
            }
            scroll
        }
    }

    /** Prints the current page through the system print dialog (PDF + printers). */
    private fun printCurrentPage() {
        val tab = activeTab() ?: return
        val web = tab.webView
        if (web == null) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        runCatching {
            val adapter = web.createPrintDocumentAdapter()
            val printManager = getSystemService(
                android.content.Context.PRINT_SERVICE
            ) as android.print.PrintManager
            val attrs = android.print.PrintAttributes.Builder().build()
            printManager.print(getString(R.string.app_name), adapter, attrs)
        }.onFailure { toast(getString(R.string.print_failed)) }
    }

    private fun openDownload(dm: android.app.DownloadManager, id: Long) {
        val uri = runCatching { dm.getUriForDownloadedFile(id) }.getOrNull()
        if (uri == null) {
            toast(getString(R.string.download_not_ready))
            return
        }
        val name = prefs.downloads().firstOrNull { it.first == id }?.second.orEmpty()
        runCatching {
            startActivity(DocumentViewerActivity.intent(this, uri.toString(), name))
        }.onFailure { toast(getString(R.string.download_open_failed)) }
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
            tab.isPanel -> getString(R.string.gloam_panel)
            tab.isHome -> getString(if (tab.private) R.string.private_home else R.string.gloam_home)
            host.isNotBlank() -> host
            else -> displayUrl(tab).ifBlank {
                getString(if (tab.private) R.string.private_window else R.string.new_tab)
            }
        }
        val monogramSource = when {
            tab.isHome -> ""
            tab.isPanel -> tab.title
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
            tab.isPanel -> Color.parseColor("#7C5CFF")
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
            if (activeTab()?.id == tab.id) {
                omnibox.setText(displayUrl(tab))
                updateOmniboxIcon(tab)
            }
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
                updateOmniboxIcon(tab)
            }
            refreshTabUi()
            if (!tab.private && !privateWindow && u.startsWith("http", ignoreCase = true)) {
                injectAutofill(tab, u)
            }
        }
    }

    private fun injectAutofill(tab: Tab, url: String) {
        if (tab.isPanel || tab.private || privateWindow) return
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        if (host.isBlank()) return
        val logins = runCatching { vault.matchingLogins(host) }.getOrDefault(emptyList())
        val profiles = runCatching { vault.profiles() }.getOrDefault(emptyList())
        if (logins.isEmpty() && profiles.isEmpty()) return
        val script = Autofill.scriptFor(url, logins, profiles) ?: return
        runCatching { tab.webView?.evaluateJavascript(script, null) }
    }

    private fun tabForView(view: WebView): Tab? = tabs.firstOrNull { it.webView === view }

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
        if (tab.isPanel) {
            // Navigating while a native panel is open starts a fresh web tab and
            // leaves the panel tab in place.
            addTab(target = url)
            return
        }
        loadInTab(tab, url)
    }

    /** Navigate [tab] to an http(s) URL, detaching the local home bridge first. */
    private fun loadInTab(tab: Tab, url: String) {
        val web = tab.webView ?: return
        val target = if (prefs.shieldsEnabled) Shield.cleanUrl(url) else url
        if (tab.isHome) {
            tab.isHome = false
            runCatching { web.removeJavascriptInterface("Gloam") }
        }
        tab.url = target
        tab.title = ""
        applySiteZoom(web, target)
        web.loadUrl(target)
        if (activeTab()?.id == tab.id) {
            omnibox.setText(displayUrl(tab))
            updateNavButtons(tab)
            updateOmniboxIcon(tab)
        }
    }

    // ------------------------------------------------------------------- menu

    private fun showMenu() {
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        openSheet(
            title = if (privateWindow) getString(R.string.private_window) else getString(R.string.menu),
            subtitle = getString(R.string.tagline)
        ) { body ->
            fun row(iconRes: Int, labelRes: Int, action: () -> Unit) {
                body.addView(
                    GloamUi.rowCard(
                        this, iconRes, getString(labelRes),
                        accentHex = accent, chevron = true
                    ) {
                        closeSheet()
                        action()
                    }
                )
            }
            if (privateWindow) {
                row(R.drawable.ic_plus, R.string.new_private_tab) { addTab(private = true) }
                row(R.drawable.ic_window, R.string.new_normal_window) { openNormalWindow() }
                row(R.drawable.ic_home, R.string.home) { showHomeInActiveTab() }
                row(R.drawable.ic_search, R.string.find_in_page) { showFindBar() }
                row(R.drawable.ic_reader, R.string.reader_mode) { toggleReaderMode() }
                row(R.drawable.ic_print, R.string.print_page) { printCurrentPage() }
                row(R.drawable.ic_bookmark, R.string.add_bookmark) { bookmarkCurrent() }
                row(R.drawable.ic_bookmark, R.string.bookmarks) { showBookmarks() }
                row(R.drawable.ic_update, R.string.check_updates) { checkForUpdates(silent = false) }
                row(R.drawable.ic_settings, R.string.settings) { showSettings() }
                row(R.drawable.ic_info, R.string.about) { showAbout() }
                row(R.drawable.ic_close, R.string.close_private_window) { finishAndRemoveTask() }
            } else {
                row(R.drawable.ic_plus, R.string.new_tab) { addTab() }
                row(R.drawable.ic_mask, R.string.new_private_window) { openPrivateWindow() }
                row(R.drawable.ic_home, R.string.home) { showHomeInActiveTab() }
                row(R.drawable.ic_search, R.string.find_in_page) { showFindBar() }
                row(R.drawable.ic_reader, R.string.reader_mode) { toggleReaderMode() }
                row(R.drawable.ic_print, R.string.print_page) { printCurrentPage() }
                row(R.drawable.ic_bookmark, R.string.add_bookmark) { bookmarkCurrent() }
                row(R.drawable.ic_bookmark, R.string.bookmarks) { showBookmarks() }
                row(R.drawable.ic_history, R.string.history) { showHistory() }
                row(R.drawable.ic_import, R.string.downloads) { showDownloads() }
                row(R.drawable.ic_import, R.string.import_from_browser) { showImportHub() }
                row(R.drawable.ic_sync, R.string.sync_with_windows) { showSync() }
                row(R.drawable.ic_update, R.string.check_updates) { checkForUpdates(silent = false) }
                row(R.drawable.ic_settings, R.string.settings) { showSettings() }
                row(R.drawable.ic_info, R.string.about) { showAbout() }
            }
        }
    }

    // -------------------------------------------------------------- bookmarks

    private fun bookmarkCurrent() {
        val tab = activeTab() ?: return
        val url = tab.url
        if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        val title = tab.title.ifBlank { Shield.hostOf(url) }
        if (store.addBookmark(title, url)) {
            toast(getString(R.string.bookmark_saved))
        } else {
            toast(getString(R.string.bookmark_exists))
        }
    }

    private fun showBookmarks() {
        openPanelTab(getString(R.string.bookmarks), "gloam://bookmarks") {
            val (scroll, body) = panelScroll()
            val items = store.bookmarks()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.WARNING
            body.addView(
                panelHeader(
                    getString(R.string.bookmarks),
                    if (items.isEmpty()) null else pluralRows(items.size, "bookmark")
                )
            )
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_bookmark, getString(R.string.no_bookmarks)))
            } else {
                for ((title, url) in items) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_bookmark,
                            title.ifBlank { Shield.hostOf(url) }, Shield.hostOf(url),
                            accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            trailingTintHex = GloamUi.DANGER,
                            onTrailingClick = {
                                store.removeBookmark(url)
                                toast(getString(R.string.bookmark_removed))
                                refreshActivePanel()
                            }
                        ) {
                            addTab(target = url)
                        }
                    )
                }
            }
            scroll
        }
    }

    private fun showHistory() {
        openPanelTab(getString(R.string.history), "gloam://history") {
            val (scroll, body) = panelScroll()
            val items = store.history()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.SIGNAL
            body.addView(
                panelHeader(
                    getString(R.string.history),
                    if (items.isEmpty()) null else pluralRows(items.size, "item")
                )
            )
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_history, getString(R.string.no_history)))
            } else {
                for ((url, title, at) in items.take(300)) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_history,
                            title.ifBlank { Shield.hostOf(url) },
                            "${Shield.hostOf(url)}  ·  ${timeAgo(at)}",
                            accentHex = accent
                        ) {
                            addTab(target = url)
                        }
                    )
                }
                body.addView(
                    GloamUi.dangerButton(this, getString(R.string.clear_history)) {
                        confirmClearHistory()
                    }
                )
            }
            scroll
        }
    }

    private fun confirmClearHistory() {
        openSheet(
            title = getString(R.string.clear_history),
            subtitle = getString(R.string.confirm_clear_history),
            footer = { footer ->
                footer.addView(
                    GloamUi.dangerButton(this, getString(R.string.clear_history)) {
                        store.clearHistory()
                        toast(getString(R.string.history_cleared))
                        closeSheet()
                        refreshActivePanel()
                    }
                )
                footer.addView(
                    GloamUi.outlineButton(
                        this, getString(R.string.sheet_cancel),
                        privateStyle = privateWindow
                    ) { closeSheet() }
                )
            }
        ) { body ->
            body.addView(sheetNote(getString(R.string.confirm_clear_history), R.drawable.ic_trash, GloamUi.DANGER))
        }
    }

    /** Dashed empty-state tile with an icon and a message. */
    private fun emptyState(activity: MainActivity, iconRes: Int, message: String): View {
        val tile = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.gloam_empty)
            setPadding(GloamUi.dp(activity, 22), GloamUi.dp(activity, 26), GloamUi.dp(activity, 22), GloamUi.dp(activity, 26))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = GloamUi.dp(activity, 4); bottomMargin = GloamUi.dp(activity, 4) }
        }
        tile.addView(GloamUi.iconBubble(activity, iconRes, GloamUi.TEXT_MUTED, 52, 24, 18).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = GloamUi.dp(activity, 14) }
        })
        tile.addView(GloamUi.text(activity, message, 12.5f, GloamUi.TEXT_MUTED, maxLines = 6, gravity = Gravity.CENTER))
        return tile
    }

    private fun pluralRows(count: Int, noun: String): String =
        if (count == 1) "1 $noun" else "$count $noun${"s"}"

    // ----------------------------------------------------------------- import

    private fun showImportHub() {
        openPanelTab(getString(R.string.import_from_browser), "gloam://import") {
            val (scroll, body) = panelScroll()
            val priv = privateWindow
            val accent = if (priv) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(panelHeader(getString(R.string.import_from_browser), null))
            body.addView(sheetNote(getString(R.string.import_intro), R.drawable.ic_import, accent))

            body.addView(sheetSection(getString(R.string.import_installed)))
            val browsers = ImportManager.installedBrowsers(this)
            if (browsers.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_globe, getString(R.string.import_none_found)))
            } else {
                for (browser in browsers) {
                    body.addView(
                        GloamUi.rowCard(this, R.drawable.ic_globe, browser.label,
                            accentHex = accent, chevron = true) { showBrowserImportSheet(browser) }
                    )
                }
            }

            body.addView(sheetSection(getString(R.string.import_options)))
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_file, getString(R.string.import_from_file),
                    accentHex = accent, chevron = true) { pickImportFile() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_shield, getString(R.string.import_shared_all),
                    accentHex = accent, chevron = true) { importSystemBrowserData() }
            )
            val loginCount = runCatching { vault.logins().size }.getOrDefault(0)
            val profileCount = runCatching { vault.profiles().size }.getOrDefault(0)
            body.addView(
                GloamUi.rowCard(
                    this, R.drawable.ic_vault,
                    "${getString(R.string.saved_logins)} ($loginCount) · ${getString(R.string.saved_details)} ($profileCount)",
                    accentHex = if (priv) GloamUi.PRIVATE else GloamUi.VIOLET, chevron = true
                ) { showVault() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_key, getString(R.string.system_autofill_settings),
                    accentHex = accent, chevron = true) { openAutofillSettings() }
            )
            body.addView(sheetNote(getString(R.string.import_note), R.drawable.ic_info))
            scroll
        }
    }

    private fun showBrowserImportSheet(browser: ImportManager.BrowserApp) {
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
        openSheet(title = browser.label) { body ->
            body.addView(sheetNote(howTo, R.drawable.ic_info))
            body.addView(
                sheetNote(
                    "Android usually blocks apps from reading another browser's private bookmarks, history and passwords. Gloam can first check whether ${browser.label} exposes shared bookmarks/history through Android's browser provider. If it does not, export from ${browser.label} and choose the file here.",
                    R.drawable.ic_lock
                )
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_shield,
                    "Check ${browser.label} shared bookmarks & history",
                    accentHex = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT, chevron = true) {
                    closeSheet()
                    importFromBrowserProvider(browser)
                }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_file,
                    "Choose ${browser.label} export file…",
                    accentHex = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT, chevron = true) {
                    closeSheet()
                    pickImportFile()
                }
            )
        }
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
        openSheet(title = title) { body ->
            body.addView(sheetNote(message, R.drawable.ic_check, GloamUi.SIGNAL))
        }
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
        openPanelTab(getString(R.string.vault_title), "gloam://vault") {
            val (scroll, body) = panelScroll()
            val priv = privateWindow
            val accent = if (priv) GloamUi.PRIVATE else GloamUi.VIOLET
            val logins = runCatching { vault.logins() }.getOrDefault(emptyList())
            val profiles = runCatching { vault.profiles() }.getOrDefault(emptyList())
            body.addView(panelHeader(getString(R.string.vault_title), null))
            body.addView(sheetNote(getString(R.string.vault_intro), R.drawable.ic_vault, accent))
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_user,
                    "${getString(R.string.saved_logins)} (${logins.size})",
                    accentHex = accent, chevron = true) { showLogins() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_id,
                    "${getString(R.string.saved_details)} (${profiles.size})",
                    accentHex = accent, chevron = true) { showProfiles() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_plus, getString(R.string.add_login),
                    accentHex = accent, chevron = true) { addLoginSheet() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_plus, getString(R.string.add_details),
                    accentHex = accent, chevron = true) { addProfileSheet() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_key, getString(R.string.system_autofill_settings),
                    accentHex = accent, chevron = true) { openAutofillSettings() }
            )
            body.addView(sheetNote(getString(R.string.vault_note), R.drawable.ic_info))
            scroll
        }
    }

    private fun showLogins() {
        val items = runCatching { vault.logins() }.getOrDefault(emptyList())
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.VIOLET
        openSheet(
            title = getString(R.string.saved_logins),
            subtitle = if (items.isEmpty()) null else pluralRows(items.size, "login"),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.add_login), privateWindow) {
                        closeSheet()
                        addLoginSheet()
                    }
                )
            }
        ) { body ->
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_user, getString(R.string.no_logins_yet)))
                return@openSheet
            }
            for (login in items) {
                body.addView(
                    GloamUi.listRow(
                        this, R.drawable.ic_user,
                        login.username.ifBlank { getString(R.string.no_username) },
                        Shield.hostOf(login.url),
                        accentHex = accent,
                        trailingIconRes = R.drawable.ic_trash,
                        onTrailingClick = {
                            if (vault.removeLogin(login)) {
                                toast(getString(R.string.login_removed))
                            } else {
                                toast(getString(R.string.vault_updated))
                            }
                            showLogins()
                        }
                    ) { showLoginDetail(login) }
                )
            }
        }
    }

    private fun showLoginDetail(login: Vault.Login, reveal: Boolean = false) {
        val password = if (reveal) login.password else "•".repeat(login.password.length.coerceIn(6, 16))
        val footerFn: ((LinearLayout) -> Unit)? = if (reveal) null else { footer ->
            footer.addView(
                GloamUi.outlineButton(this, getString(R.string.show_password), privateWindow) {
                    showLoginDetail(login, reveal = true)
                }
            )
        }
        openSheet(
            title = login.title.ifBlank { Shield.hostOf(login.url) },
            footer = footerFn
        ) { body ->
            body.addView(detailRow("Site", Shield.hostOf(login.url)))
            body.addView(detailRow("URL", login.url, mono = true))
            body.addView(detailRow("Username", login.username.ifBlank { "(none)" }))
            body.addView(detailRow("Password", password, mono = true))
        }
    }

    private fun showProfiles() {
        val items = runCatching { vault.profiles() }.getOrDefault(emptyList())
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.VIOLET
        openSheet(
            title = getString(R.string.saved_details),
            subtitle = if (items.isEmpty()) null else pluralRows(items.size, "entry"),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.add_details), privateWindow) {
                        closeSheet()
                        addProfileSheet()
                    }
                )
            }
        ) { body ->
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_id, getString(R.string.no_details_yet)))
                return@openSheet
            }
            for (p in items) {
                val title = p.name.ifBlank { p.email.ifBlank { p.phone.ifBlank { getString(R.string.contact_details) } } }
                val subtitle = listOf(p.email, p.phone, p.city, p.country).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { listOf(p.address, p.company).filter { it.isNotBlank() }.joinToString(" · ") }
                    .ifBlank { getString(R.string.saved_contact_details) }
                body.addView(
                    GloamUi.listRow(
                        this, R.drawable.ic_id, title, subtitle,
                        accentHex = accent,
                        trailingIconRes = R.drawable.ic_trash,
                        onTrailingClick = {
                            if (vault.removeProfile(p)) {
                                toast(getString(R.string.details_removed))
                            } else {
                                toast(getString(R.string.vault_updated))
                            }
                            showProfiles()
                        }
                    ) { showProfileDetail(p) }
                )
            }
        }
    }

    private fun showProfileDetail(profile: Vault.Profile) {
        openSheet(title = getString(R.string.saved_details)) { body ->
            if (profile.name.isNotBlank()) body.addView(detailRow("Name", profile.name))
            if (profile.email.isNotBlank()) body.addView(detailRow("Email", profile.email))
            if (profile.phone.isNotBlank()) body.addView(detailRow("Phone", profile.phone))
            if (profile.address.isNotBlank()) body.addView(detailRow("Address", profile.address))
            if (profile.city.isNotBlank()) body.addView(detailRow("City", profile.city))
            if (profile.state.isNotBlank()) body.addView(detailRow("State / Region", profile.state))
            if (profile.zip.isNotBlank()) body.addView(detailRow("ZIP / Postal code", profile.zip))
            if (profile.country.isNotBlank()) body.addView(detailRow("Country", profile.country))
            if (profile.company.isNotBlank()) body.addView(detailRow("Company", profile.company))
        }
    }

    private fun addLoginSheet() {
        val priv = privateWindow
        val (_, siteField) = GloamUi.labeledField(
            this, "Site or URL", "example.com", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, priv
        )
        val (_, userField) = GloamUi.labeledField(
            this, "Username or email", "", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, priv
        )
        val (_, passField) = GloamUi.labeledField(
            this, "Password", "", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, priv
        )
        openSheet(
            title = getString(R.string.add_login),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.save), priv) {
                        val site = siteField.text.toString().trim()
                        val user = userField.text.toString().trim()
                        val pass = passField.text.toString()
                        when {
                            site.isBlank() || user.isBlank() || pass.isBlank() ->
                                toast(getString(R.string.login_missing_fields))
                            vault.addLogin(Vault.Login(site, user, pass)) -> {
                                closeSheet()
                                toast(getString(R.string.login_saved))
                                refreshActivePanel()
                            }
                            else -> toast(getString(R.string.login_save_failed))
                        }
                    }
                )
            }
        ) { body ->
            body.addView(siteField.parent as View)
            body.addView(userField.parent as View)
            body.addView(passField.parent as View)
        }
    }

    private fun addProfileSheet() {
        val priv = privateWindow
        val fields = listOf(
            "Full name" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME),
            "Email" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            "Phone" to InputType.TYPE_CLASS_PHONE,
            "Street address" to InputType.TYPE_CLASS_TEXT,
            "City" to InputType.TYPE_CLASS_TEXT,
            "State / Region" to InputType.TYPE_CLASS_TEXT,
            "ZIP / Postal code" to InputType.TYPE_CLASS_TEXT,
            "Country" to InputType.TYPE_CLASS_TEXT,
            "Company (optional)" to InputType.TYPE_CLASS_TEXT
        ).map { (labelText, type) ->
            GloamUi.labeledField(this, labelText, labelText, "", type, priv)
        }
        val edits = fields.map { it.second }
        openSheet(
            title = getString(R.string.add_details),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.save), priv) {
                        val name = edits[0].text.toString().trim()
                        val email = edits[1].text.toString().trim()
                        val phone = edits[2].text.toString().trim()
                        if (name.isBlank() && email.isBlank() && phone.isBlank()) {
                            toast(getString(R.string.details_missing_fields))
                        } else {
                            val profile = Vault.Profile(
                                name = name,
                                email = email,
                                phone = phone,
                                address = edits[3].text.toString().trim(),
                                city = edits[4].text.toString().trim(),
                                state = edits[5].text.toString().trim(),
                                zip = edits[6].text.toString().trim(),
                                country = edits[7].text.toString().trim(),
                                company = edits[8].text.toString().trim()
                            )
                            if (vault.addProfile(profile)) {
                                closeSheet()
                                toast(getString(R.string.details_saved))
                                refreshActivePanel()
                            } else {
                                toast(getString(R.string.details_save_failed))
                            }
                        }
                    }
                )
            }
        ) { body ->
            fields.forEach { body.addView(it.first) }
        }
    }

    /** Labelled read-only detail line used by the vault detail sheets. */
    private fun detailRow(labelText: String, value: String, mono: Boolean = false): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = GloamUi.dp(this@MainActivity, 12) }
        }
        wrap.addView(
            GloamUi.eyebrow(
                this, labelText,
                if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            )
        )
        wrap.addView(
            GloamUi.text(
                this, value, 14f, GloamUi.TEXT,
                if (mono) GloamUi.MONO_FAMILY else GloamUi.BODY_FAMILY, 500, 4
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = GloamUi.dp(this@MainActivity, 4) }
            }
        )
        return wrap
    }

    // ------------------------------------------------------------------ sync

    private fun showSync() {
        openPanelTab(getString(R.string.sync_title), "gloam://sync") {
            val (scroll, body) = panelScroll()
            val priv = privateWindow
            body.addView(panelHeader(getString(R.string.sync_title), getString(R.string.sync_intro)))
            if (prefs.isPaired) {
                body.addView(
                    sheetNote(
                        getString(R.string.sync_paired, prefs.serverName.ifBlank { prefs.serverHost }) +
                            "\n" + getString(
                                R.string.sync_last,
                                if (prefs.lastSyncAt > 0) timeAgo(prefs.lastSyncAt) else "never"
                            ),
                        R.drawable.ic_sync, GloamUi.SIGNAL
                    )
                )
            }
            val (_, host) = GloamUi.labeledField(
                this, getString(R.string.sync_host_hint), getString(R.string.sync_host_hint),
                prefs.serverHost,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, priv
            )
            body.addView(host.parent as View)
            val (_, port) = GloamUi.labeledField(
                this, getString(R.string.sync_port_hint), getString(R.string.sync_port_hint),
                prefs.serverPort.toString(), InputType.TYPE_CLASS_NUMBER, priv
            )
            body.addView(port.parent as View)
            if (prefs.isPaired) {
                body.addView(
                    GloamUi.primaryButton(this, getString(R.string.sync_now), priv) {
                        syncNow(host.text.toString(), port.text.toString())
                    }
                )
                body.addView(
                    GloamUi.dangerButton(this, getString(R.string.sync_forget)) {
                        prefs.clearPairing()
                        toast(getString(R.string.sync_forget_toast))
                        refreshActivePanel()
                    }
                )
            } else {
                val (_, code) = GloamUi.labeledField(
                    this, getString(R.string.sync_code_hint), getString(R.string.sync_code_hint),
                    "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, priv, mono = true
                )
                body.addView(code.parent as View)
                body.addView(
                    GloamUi.primaryButton(this, getString(R.string.sync_pair), priv) {
                        pairDevice(host.text.toString(), port.text.toString(), code.text.toString())
                    }
                )
            }
            scroll
        }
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
                    refreshActivePanel()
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
                    refreshActivePanel()
                }
            } catch (e: SyncClient.SyncException) {
                runOnUiThread { toast(e.message ?: "Sync failed") }
            }
        }.start()
    }

    // -------------------------------------------------------------- settings

    private fun showSettings() {
        openPanelTab(getString(R.string.settings), "gloam://settings") {
            val (scroll, body) = panelScroll()
            val priv = privateWindow
            val accent = if (priv) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(panelHeader(getString(R.string.settings), getString(R.string.tagline)))

            // Homepage (saved when the field loses focus).
            val (_, homeField) = GloamUi.labeledField(
                this, getString(R.string.settings_homepage),
                getString(R.string.settings_homepage_hint), prefs.homePage,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, priv
            )
            homeField.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) prefs.homePage = homeField.text.toString().trim()
            }
            body.addView(homeField.parent as View)

            // Search engine — tap a row to choose; saved immediately.
            body.addView(sheetSection(getString(R.string.settings_search)))
            val engines = arrayOf("Google", "DuckDuckGo", "Brave Search", "Bing", "Startpage", "Wikipedia")
            val engineValues = arrayOf("google", "duckduckgo", "brave", "bing", "startpage", "wikipedia")
            engines.forEachIndexed { i, name ->
                val value = engineValues[i]
                val selected = value == prefs.searchEngine
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    setBackgroundResource(R.drawable.gloam_row)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        prefs.searchEngine = value
                        refreshActivePanel()
                    }
                }
                row.addView(GloamUi.text(this, name, 14f, GloamUi.TEXT, weight = 600).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(View(this).apply {
                    setBackgroundResource(R.drawable.gloam_radio_dot)
                    isSelected = selected
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                        marginStart = dp(12)
                    }
                })
                body.addView(row)
            }

            // Toggles — saved immediately.
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.settings_shields),
                    getString(R.string.settings_shields_desc), prefs.shieldsEnabled, priv
                ) { prefs.shieldsEnabled = it }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.update_settings_auto),
                    getString(R.string.update_settings_auto_desc), prefs.autoCheckUpdates, priv
                ) { prefs.autoCheckUpdates = it }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.force_dark),
                    getString(R.string.force_dark_desc), prefs.forceDark, priv
                ) {
                    prefs.forceDark = it
                    applyForceDarkToTabs()
                }
            )

            // Data & updates.
            body.addView(sheetSection(getString(R.string.settings_data)))
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_import, getString(R.string.import_from_browser),
                    accentHex = accent, chevron = true) { showImportHub() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_vault, getString(R.string.settings_vault),
                    accentHex = if (priv) GloamUi.PRIVATE else GloamUi.VIOLET, chevron = true) { showVault() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_update, getString(R.string.check_updates),
                    accentHex = if (priv) GloamUi.PRIVATE else GloamUi.SIGNAL, chevron = true) {
                    checkForUpdates(silent = false)
                }
            )
            scroll
        }
    }

    private fun showAbout() {
        openPanelTab(getString(R.string.about), "gloam://about") {
            val (scroll, body) = panelScroll()
            body.addView(panelHeader("Gloam", getString(R.string.tagline)))

            // Version pill.
            val versionPill = GloamUi.text(
                this, "v$versionNameValue", 11f,
                if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT,
                GloamUi.MONO_FAMILY, 700
            ).apply {
                setBackgroundResource(R.drawable.gloam_pill_private)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }
            body.addView(versionPill)

            body.addView(sheetNote(getString(R.string.about_body), R.drawable.ic_info))
            body.addView(sheetNote(getString(R.string.about_privacy_desc), R.drawable.ic_shield, GloamUi.SIGNAL))
            body.addView(sheetNote(getString(R.string.about_sync_desc), R.drawable.ic_sync))
            body.addView(sheetNote(getString(R.string.about_architecture_desc), R.drawable.ic_bookmark, GloamUi.WARNING))

            body.addView(
                GloamUi.text(
                    this, getString(R.string.credit) + " · © 2026", 11.5f,
                    GloamUi.TEXT_MUTED, gravity = Gravity.CENTER
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(16) }
                }
            )
            scroll
        }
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
        val priv = privateWindow
        openSheet(
            title = getString(R.string.update_available),
            subtitle = getString(R.string.update_message, info.version),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.update_now), priv, iconRes = R.drawable.ic_update) {
                        closeSheet()
                        downloadAndInstall(info)
                    }
                )
                footer.addView(
                    GloamUi.outlineButton(this, getString(R.string.update_later), priv) {
                        prefs.dismissedUpdateTag = info.tag
                        closeSheet()
                    }
                )
            }
        ) { body ->
            val hero = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = GloamUi.dp(this@MainActivity, 14) }
            }
            hero.addView(
                GloamUi.iconBubble(
                    this, R.drawable.ic_update,
                    if (priv) GloamUi.PRIVATE else GloamUi.SIGNAL, 46, 22, 16
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = GloamUi.dp(this@MainActivity, 13) }
                }
            )
            hero.addView(
                GloamUi.text(this, "v${info.version}", 18f, GloamUi.TEXT, GloamUi.DISPLAY_FAMILY, 700).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            body.addView(hero)
            val notes = info.notes.trim()
            if (notes.isNotBlank()) {
                body.addView(sheetSection(getString(R.string.update_whats_new)))
                body.addView(sheetNote(notes, R.drawable.ic_info))
            } else {
                body.addView(sheetNote(getString(R.string.update_note_missing), R.drawable.ic_info))
            }
        }
    }

    private fun downloadAndInstall(info: UpdateClient.UpdateInfo) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply { topMargin = dp(10); bottomMargin = dp(6) }
        }
        val label = GloamUi.text(this, getString(R.string.update_downloading, 0), 13f, GloamUi.TEXT_SECONDARY)
        openSheet(
            title = getString(R.string.update_available),
            subtitle = getString(R.string.update_message, info.version),
            footer = { footer ->
                footer.addView(
                    GloamUi.outlineButton(this, getString(R.string.update_cancel), privateWindow) {
                        cancelled.set(true)
                        closeSheet()
                    }
                )
            }
        ) { body ->
            body.addView(label)
            body.addView(progressBar)
        }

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
                    closeSheet()
                    installApk(file)
                }
            } catch (e: UpdateClient.UpdateException) {
                runOnUiThread {
                    closeSheet()
                    if (e.message != "cancelled") toast(e.message ?: "Update failed.")
                }
            } catch (_: Exception) {
                runOnUiThread {
                    closeSheet()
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

    // ---------------------------------------------------------- sheet system

    private fun dp(value: Int): Int = GloamUi.dp(this, value)

    /**
     * Opens the shared bottom sheet. [body] fills the scrollable content,
     * [footer] (optional) adds pinned action buttons. The sheet is capped at
     * ~72% of the screen height, centres on wide screens and rides above the
     * keyboard because the root already applies IME insets.
     */
    private fun openSheet(
        title: String,
        subtitle: String? = null,
        footer: ((LinearLayout) -> Unit)? = null,
        body: (LinearLayout) -> Unit
    ) {
        sheetTitle.text = title
        if (subtitle.isNullOrBlank()) {
            sheetSubtitle.visibility = View.GONE
            sheetSubtitle.text = ""
        } else {
            sheetSubtitle.visibility = View.VISIBLE
            sheetSubtitle.text = subtitle
        }

        sheetBody.removeAllViews()
        body(sheetBody)
        sheetFooter.removeAllViews()
        if (footer == null) {
            sheetFooter.visibility = View.GONE
        } else {
            sheetFooter.visibility = View.VISIBLE
            footer(sheetFooter)
        }

        // Centre and width-cap the panel on tablets / wide windows.
        val avail = if (root.width > 0) root.width else resources.displayMetrics.widthPixels
        val maxW = minOf(avail, GloamUi.dp(this, 560))
        val panelLp = sheetPanel.layoutParams as FrameLayout.LayoutParams
        panelLp.width = maxW
        panelLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        sheetPanel.layoutParams = panelLp

        // Reset the scroll height, then cap it once the body has been measured.
        val scrollLp = sheetScroll.layoutParams
        scrollLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        sheetScroll.layoutParams = scrollLp

        sheetOpen = true
        sheetRoot.visibility = View.VISIBLE
        sheetRoot.isClickable = true
        sheetScrim.animate().cancel()
        sheetPanel.animate().cancel()
        sheetScrim.alpha = 0f
        sheetPanel.alpha = 0f
        sheetPanel.translationY = GloamUi.dp(this, 56).toFloat()
        sheetScrim.animate().alpha(1f).setDuration(160).start()
        sheetPanel.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(210)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        sheetScroll.post {
            val bodyHeight = sheetBody.height
            val maxScroll = (resources.displayMetrics.heightPixels * 0.72f).toInt()
            if (bodyHeight > maxScroll && maxScroll > 0) {
                val lp = sheetScroll.layoutParams
                lp.height = maxScroll
                sheetScroll.layoutParams = lp
            }
        }
    }

    private fun closeSheet() {
        if (!sheetOpen) return
        sheetOpen = false
        hideKeyboard()
        sheetScrim.animate().cancel()
        sheetPanel.animate().cancel()
        sheetScrim.animate().alpha(0f).setDuration(130).start()
        sheetPanel.animate()
            .alpha(0f)
            .translationY(GloamUi.dp(this, 56).toFloat())
            .setDuration(150)
            .withEndAction {
                if (!sheetOpen) {
                    sheetRoot.visibility = View.GONE
                    sheetRoot.isClickable = false
                    sheetPanel.alpha = 1f
                    sheetPanel.translationY = 0f
                    sheetScrim.alpha = 1f
                }
            }
            .start()
    }

    /** Uppercase micro-section label inside a sheet body. */
    private fun sheetSection(text: String): TextView =
        GloamUi.eyebrow(this, text, if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = GloamUi.dp(this@MainActivity, 6)
                bottomMargin = GloamUi.dp(this@MainActivity, 8)
            }
        }

    /** Soft explainer note inside a sheet body. */
    private fun sheetNote(text: String, iconRes: Int = 0, accent: String? = null): View =
        GloamUi.note(
            this, text,
            accent ?: if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT,
            iconRes
        )

    // ----------------------------------------------------------------- utils

    /** Custom snackbar pill (replaces the stock Toast). */
    private fun toast(message: String) = runOnUiThread {
        snackText.text = message
        snack.visibility = View.VISIBLE
        snack.animate().cancel()
        snack.alpha = 0f
        snack.translationY = GloamUi.dp(this, 12).toFloat()
        snack.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(170)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        snackHide?.let { snackHandler.removeCallbacks(it) }
        val hide = Runnable {
            snack.animate().cancel()
            snack.animate()
                .alpha(0f)
                .translationY(GloamUi.dp(this, 8).toFloat())
                .setDuration(190)
                .withEndAction { if (!sheetOpen || snack.alpha == 0f) snack.visibility = View.GONE }
                .start()
        }
        snackHide = hide
        snackHandler.postDelayed(hide, 2400)
    }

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

    // ------------------------------------------------- legacy dialog helpers
    // These back the flows that have not yet been migrated to the bottom-sheet
    // / panel-tab system. They are being replaced incrementally; new UI should
    // use openSheet / openPanelTab and the GloamUi factories.

    @Suppress("DEPRECATION")
    private fun dialogBody(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(4))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    @Suppress("DEPRECATION")
    private fun scrollDialogView(view: View): ScrollView = ScrollView(this).apply {
        isFillViewport = false
        addView(view, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    @Suppress("DEPRECATION")
    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor(GloamUi.TEXT_SECONDARY))
        textSize = 13f
        setLineSpacing(0f, 1.2f)
        setPadding(0, dp(2), 0, dp(10))
    }

    @Suppress("DEPRECATION")
    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor(GloamUi.TEXT_SECONDARY))
        textSize = 12f
        setPadding(0, dp(8), 0, dp(4))
    }

    @Suppress("DEPRECATION")
    private fun field(
        hint: String,
        value: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        this.inputType = inputType
        isSingleLine = true
        setTextColor(Color.parseColor(GloamUi.TEXT))
        setHintTextColor(Color.parseColor(GloamUi.TEXT_MUTED))
        textSize = 14f
        setBackgroundResource(R.drawable.gloam_field)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }

    @Suppress("DEPRECATION")
    private fun actionRowButton(text: String): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextColor(Color.parseColor(GloamUi.TEXT))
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

    @Suppress("DEPRECATION")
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
                text1.setTextColor(Color.parseColor(GloamUi.TEXT))
                text1.textSize = 15f
                text1.maxLines = 2
                text1.ellipsize = TextUtils.TruncateAt.END
                text2.text = rows[position].second
                text2.setTextColor(Color.parseColor(GloamUi.TEXT_SECONDARY))
                text2.textSize = 12f
                text2.maxLines = 2
                text2.ellipsize = TextUtils.TruncateAt.END
                return view
            }
        }
    }

    companion object {
        private const val REQUEST_IMPORT_FILE = 4101
        private val NORMAL_BG = Color.parseColor(GloamUi.BG)
        private val PRIVATE_BG = Color.parseColor(GloamUi.PRIVATE_BG)
        private val PRIVATE_SURFACE = Color.parseColor(GloamUi.PRIVATE_SURFACE)

        /**
         * Reader-mode script: picks the densest text container on the page and
         * re-renders it as a clean, single-column reading view. Text-only by
         * design so it is safe across sites; exiting reloads the original URL.
         */
        private val READER_JS = """
(function () {
  try {
    function esc(s){ return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;'); }
    function textLen(el){ return (el.innerText || '').trim().length; }
    var best = null, bestScore = 0;
    var nodes = document.querySelectorAll('article, main, [role="main"], section, div');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var len = textLen(el);
      if (len < 300) continue;
      var links = el.querySelectorAll('a').length;
      var density = len / (links + 1);
      if (density > bestScore) { bestScore = density; best = el; }
    }
    var content = best || document.body;
    var raw = content.innerText || '';
    var paras = raw.split(/\n+/).map(function(p){ return p.trim(); })
                   .filter(function(p){ return p.length > 30; });
    if (paras.length === 0) paras = [raw.trim()];
    var title = document.title || '';
    var bodyHtml = paras.map(function(p){ return '<p>' + esc(p) + '</p>'; }).join('');
    document.body.innerHTML =
      '<style>body{margin:0;background:#0F1620;color:#E8EDF3;font:17px/1.75 Georgia,serif;}' +
      'main{max-width:680px;margin:0 auto;padding:30px 20px 70px;}' +
      'h1{font-size:26px;line-height:1.25;margin:0 0 20px;letter-spacing:-0.02em;}' +
      'p{margin:0 0 18px;}</style>' +
      '<main><h1>' + esc(title) + '</h1>' + bodyHtml + '</main>';
    window.scrollTo(0, 0);
  } catch (e) {}
})();
"""
    }
}
