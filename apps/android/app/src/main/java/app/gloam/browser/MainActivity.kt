package app.gloam.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Message
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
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
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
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
    private lateinit var featureStore: FeatureStore
    private val vault: Vault by lazy { Vault.get(this) }
    private val downloads: GloamDownloads by lazy { GloamDownloads.get(this) }
    private val versionNameValue: String by lazy { currentVersionName() }

    // Pending in-app update install (see installApk/onResume).
    private var pendingInstallFile: File? = null
    private var awaitingInstallPermission = false

    private lateinit var root: FrameLayout
    private lateinit var chromeRoot: View
    private lateinit var toolbar: View
    private lateinit var content: FrameLayout
    private lateinit var omnibox: EditText
    private lateinit var omniboxIcon: ImageView
    private lateinit var suggestPanel: LinearLayout
    private var omniboxSuggestions: List<OmniboxSuggestion> = emptyList()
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
    /** Win32-style clipboard mirror listener (opt-in clipboard sync). */
    private var clipboardListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var backgroundSyncPending: Runnable? = null
    private var snackHide: Runnable? = null

    // Fullscreen (video / Fullscreen API) — hides all chrome + system bars.
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var autofillPromptActive = false

    // Auto-hide bottom toolbar while scrolling down.
    private var toolbarHidden = false

    // Find-in-page
    private var findActive = false
    private var findMatches = 0
    private var findIndex = -1
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView

    // Reader mode (v1.4): the extracted article JSON per tab + text-to-speech.
    private val tabArticles = HashMap<Int, String>()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speaking = false

    // In-memory private session history — never persisted, never synced.
    private val sessionHistory = ArrayList<Pair<String, String>>()

    // Geolocation prompt held open while the runtime permission dialog shows.
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    // Keeps the downloads panel fresh while anything is still downloading.
    private val downloadsRefresh = object : Runnable {
        override fun run() {
            if (!downloads.hasActive()) return
            val tab = activeTab() ?: return
            if (tab.isPanel && tab.url == "gloam://downloads") refreshActivePanel()
            snackHandler.postDelayed(this, 500)
        }
    }

    /**
     * A browser tab. [view] is the view actually shown in the content area — a
     * [WebView] for ordinary web tabs, or a native panel container for panel
     * tabs (Settings, History, Bookmarks, …). [webView] is null for panel tabs,
     * so every web-only operation guards on it.
     */
    internal data class Tab(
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
    private val shieldFallback =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<WebView, Boolean>())

    /** Builders that (re)create the native content of each panel tab. */
    private val panelBuilders = HashMap<Int, () -> View>()

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        store = BrowserStore.get(this)
        featureStore = FeatureStore.get(this)
        // A completed self-update starts a new version: remove the APK that
        // was downloaded for it (the broadcast receiver covers this too).
        UpdateCleanup.cleanupIfInstalled(this, versionNameValue)
        Shield.updateEnabled(prefs.shieldsEnabled)
        Shield.init(this)
        // Per-site Shield overrides and custom filters load before any page.
        Shield.updateSiteShields(featureStore.siteShields())
        Shield.updateCustomRules(featureStore.customRules())
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        chromeRoot = findViewById(R.id.chrome_root)
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        omnibox = findViewById(R.id.omnibox)
        omniboxIcon = findViewById(R.id.omnibox_icon)
        suggestPanel = findViewById(R.id.suggest_panel)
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

        // The four bottom toolbar buttons are remapped by the user's
        // toolbar-actions preference (Settings → Bottom toolbar buttons).
        applyToolbarConfig()
        tabDock.setOnClickListener { showTabSwitcher() }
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
                refreshOmniboxSuggestions()
            }
        })
        omnibox.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                refreshOmniboxSuggestions()
            } else {
                omnibox.postDelayed({ if (!omnibox.hasFocus()) hideOmniboxSuggestions() }, 180)
            }
        }

        if (privateWindow) applyPrivateChrome()
        applyPrivateSecureFlag()

        val intentUrl = intent?.data?.toString()?.takeIf { it.isNotBlank() }
        if (tabs.isEmpty()) {
            addTab(target = intentUrl, private = privateWindow)
            // A fresh normal launch can restore a saved workspace preset.
            if (intentUrl.isNullOrBlank() && savedInstanceState == null && !privateWindow) {
                applyWorkspacePreset()
            }
        }

        if (!privateWindow) {
            // Warm the encrypted vault off the main thread so page autofill is fast.
            Thread { runCatching { vault.logins(); vault.profiles() } }.start()
            maybeCheckForUpdates()
            startClipboardWatch()
        }
        // Share-sheet target: record shared text/plain items and offer sync.
        handleSendIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleSendIntent(intent)) {
            return
        }
        val url = intent.data?.toString()
        if (!url.isNullOrBlank()) {
            addTab(target = url)
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from "Install unknown apps": once the user allowed it,
        // carry on handing the downloaded update to the system installer.
        // Keep waiting while the permission is still off (the prompt was
        // closed, so this is the user's only path back to the installer).
        if (awaitingInstallPermission) {
            val file = pendingInstallFile
            if (file == null || !file.exists()) {
                awaitingInstallPermission = false
            } else if (canInstallPackages()) {
                awaitingInstallPermission = false
                launchUpdateInstaller(file)
            }
        }
        if (!privateWindow) {
            // Mirror any clipboard change that happened while Gloam was away.
            recordCurrentClipboard(false)
            // Hands-off transfer: quietly sync when the last sync is older
            // than five minutes so vault/clipboard/shares stay current.
            val now = System.currentTimeMillis() / 1000
            if (prefs.isPaired && prefs.lastSyncAt in 1..(now - 300)) {
                requestBackgroundSync()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root.requestApplyInsets()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_IMPORT_FILE -> data?.data?.let { importFromUri(it) }
            REQUEST_IMPORT_RULES -> data?.data?.let { importCustomRules(it) }
            REQUEST_EXPORT_RULES -> data?.data?.let { exportCustomRules(it) }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) {
            val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
            val origin = pendingGeoOrigin
            val callback = pendingGeoCallback
            pendingGeoOrigin = null
            pendingGeoCallback = null
            if (origin != null && callback != null) callback.invoke(origin, granted, granted)
        }
    }

    override fun onDestroy() {
        backgroundSyncPending?.let { snackHandler.removeCallbacks(it) }
        backgroundSyncPending = null
        clipboardListener?.let { listener ->
            runCatching {
                getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(listener)
            }
        }
        clipboardListener = null
        snackHandler.removeCallbacks(downloadsRefresh)
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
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
        if (suggestPanel.visibility == View.VISIBLE) {
            hideOmniboxSuggestions()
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

    /**
     * Optional FLAG_SECURE for private windows: blanks the screen in Recents
     * and blocks screenshots while the window is open (Settings toggle).
     */
    private fun applyPrivateSecureFlag() {
        runCatching {
            if (privateWindow && featureStore.privateSecureRecents) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    // --------------------------------------------------------- toolbar layout

    /** Remaps the four bottom toolbar buttons to the user's chosen actions. */
    private fun applyToolbarConfig() {
        val actions = featureStore.toolbarActions
        val buttons = listOf(btnBack, btnForward, btnReload, btnMenu)
        for (i in buttons.indices) {
            val id = actions.getOrNull(i) ?: ToolbarActions.DEFAULT[i]
            buttons[i].setImageResource(toolbarIcon(id))
            buttons[i].setOnClickListener { runToolbarAction(id) }
            buttons[i].contentDescription = ToolbarActions.LABELS[id] ?: id
        }
    }

    private fun toolbarIcon(id: String): Int = when (id) {
        ToolbarActions.FORWARD -> R.drawable.ic_forward
        ToolbarActions.RELOAD -> R.drawable.ic_reload
        ToolbarActions.HOME -> R.drawable.ic_home
        ToolbarActions.NEWTAB -> R.drawable.ic_plus
        ToolbarActions.TABS -> R.drawable.ic_tabs
        ToolbarActions.READER -> R.drawable.ic_reader
        ToolbarActions.DOWNLOADS -> R.drawable.ic_download
        ToolbarActions.NOTES -> R.drawable.ic_notes
        ToolbarActions.SHIELDS -> R.drawable.ic_shield
        ToolbarActions.WORKSPACES -> R.drawable.ic_workspaces
        ToolbarActions.SEARCH -> R.drawable.ic_search
        else -> R.drawable.ic_back
    }

    private fun runToolbarAction(id: String) {
        when (id) {
            ToolbarActions.BACK -> activeTab()?.webView?.goBack()
            ToolbarActions.FORWARD -> activeTab()?.webView?.goForward()
            ToolbarActions.RELOAD -> {
                val tab = activeTab() ?: return
                if (tab.isPanel) return
                if (tab.isHome) showHome(tab) else tab.webView?.reload()
            }
            ToolbarActions.MENU -> showMenu()
            ToolbarActions.HOME -> showHomeInActiveTab()
            ToolbarActions.NEWTAB -> addTab()
            ToolbarActions.TABS -> showTabSwitcher()
            ToolbarActions.READER -> toggleReaderMode()
            ToolbarActions.DOWNLOADS -> showDownloads()
            ToolbarActions.NOTES -> showNotes()
            ToolbarActions.SHIELDS -> showShieldSheet()
            ToolbarActions.WORKSPACES -> showWorkspaces()
            ToolbarActions.SEARCH -> {
                omnibox.requestFocus()
                runCatching {
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(omnibox, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }

    /** Restores the saved start-page workspace on a fresh normal launch. */
    private fun applyWorkspacePreset() {
        val id = featureStore.workspacePresetId
        if (id.isBlank()) return
        val workspace = featureStore.workspace(id) ?: return
        openWorkspace(workspace, announce = false)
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
        hideOmniboxSuggestions()
        if (sheetOpen) closeSheet()
        sheetRoot.visibility = View.GONE
        findBar.visibility = View.GONE
        snack.visibility = View.GONE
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
        if (findActive) findBar.visibility = View.VISIBLE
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
        val web = WebView(this).apply web@ {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(if (isPrivate) PRIVATE_BG else NORMAL_BG)
            webViewClient = makeClient()
            settings.javaScriptEnabled = true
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

                /**
                 * Per-site pop-up permission: window.open requests only become
                 * new tabs when the user enabled pop-ups for that site.
                 */
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    userGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val host = Shield.hostOf(view?.url.orEmpty())
                    if (!featureStore.permissionsFor(host, isPrivate).popups) return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popupWeb = WebView(this@MainActivity).apply {
                        webViewClient = makeClient()
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.cacheMode =
                            if (isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                    }
                    if (!Shield.attach(this@MainActivity, popupWeb)) shieldFallback[popupWeb] = true
                    val popupTab = Tab(nextTabId++, popupWeb, popupWeb, private = isPrivate)
                    transport.webView = popupWeb
                    tabs.add(popupTab)
                    showTab(tabs.lastIndex)
                    return true
                }

                /**
                 * Per-site location permission: the site must have Location
                 * enabled, and Android still shows its own runtime prompt.
                 */
                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    if (origin.isNullOrBlank() || callback == null) return
                    val host = runCatching { Uri.parse(origin).host }.getOrNull().orEmpty()
                        .lowercase()
                    if (!featureStore.permissionsFor(host, isPrivate).location) {
                        callback.invoke(origin, false, false)
                        return
                    }
                    val granted =
                        ContextCompat.checkSelfPermission(
                            this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(
                                this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION
                            ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        callback.invoke(origin, true, false)
                    } else {
                        pendingGeoOrigin = origin
                        pendingGeoCallback = callback
                        ActivityCompat.requestPermissions(
                            this@MainActivity,
                            arrayOf(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ),
                            REQUEST_LOCATION
                        )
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
            // Normal tabs download through Gloam's own manager (pause/resume/
            // folders); private tabs confirm first and use the untracked
            // system downloader so nothing enters the list or history.
            setDownloadListener { url, _, _, mimeType, _ ->
                if (isPrivate) {
                    confirmPrivateDownload(url, mimeType)
                } else {
                    startGloamDownload(
                        url, mimeType, settings.userAgentString,
                        runCatching { this@web.url }.getOrNull().orEmpty()
                    )
                }
            }
        }
        if (!Shield.attach(this, web)) shieldFallback[web] = true
        // Edge swipes navigate back/forward; a downward drag at the top of the
        // page pull-to-refreshes (or focuses the address bar, per Settings).
        // Mid-screen horizontal flings can switch tabs when enabled.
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
                    if (featureStore.swipeTabs && tabs.size > 1 &&
                        abs(dx) > dp(48) && abs(velocityX) > 260
                    ) {
                        val next = if (dx < 0) activeIndex + 1 else activeIndex - 1
                        if (next in tabs.indices) {
                            showTab(next)
                            return true
                        }
                    }
                }
                return false
            }
        })
        var downY = 0f
        var downX = 0f
        var pulledFromTop = false
        // Per-site zoom: capture a two-finger pinch and remember the scale for
        // this host; applySiteZoom() restores it on the next load.
        var pinching = false
        var pinchBaseDist = 0f
        var pinchBaseScale = 1f
        fun pointerDistance(e: MotionEvent): Float {
            if (e.pointerCount < 2) return 0f
            val dx = e.getX(0) - e.getX(1)
            val dy = e.getY(0) - e.getY(1)
            return kotlin.math.hypot(dx, dy)
        }
        web.setOnTouchListener { _, event ->
            edgeSwipe.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    downX = event.x
                    pulledFromTop = web.scrollY <= 0
                    pinching = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        pinching = true
                        pinchBaseDist = pointerDistance(event)
                        pinchBaseScale = prefs.siteZoom(Shield.hostOf(web.url.orEmpty()))
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (pinching) {
                        val d = pointerDistance(event)
                        if (pinchBaseDist > 0 && d > 0) {
                            val scale =
                                (pinchBaseScale * d / pinchBaseDist).coerceIn(0.4f, 4f)
                            val host = Shield.hostOf(web.url.orEmpty())
                            if (host.isNotBlank()) prefs.setSiteZoom(host, scale)
                        }
                        pinching = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (pulledFromTop && event.y - downY > dp(130) &&
                        abs(event.x - downX) < dp(90)
                    ) {
                        if (featureStore.pullToFocus) {
                            omnibox.requestFocus()
                            runCatching {
                                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                                imm.showSoftInput(omnibox, InputMethodManager.SHOW_IMPLICIT)
                            }
                        } else {
                            web.reload()
                        }
                    }
                    pinching = false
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
        val previousScroll = (container.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        container.removeAllViews()
        panelBuilders[tab.id]?.invoke()?.let { built ->
            container.addView(
                built,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            (built as? ScrollView)?.post { built.scrollY = previousScroll }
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
        val home = featureStore.homeConfig
        val bangs = Bangs.all(featureStore.customBangs())
        // Offline sun/blue-hour strip for the configured city — pure maths.
        val sun: SunTimes? = if (tab.private) null else runCatching {
            val city = SunCalc.CITIES.getOrElse(home.cityIndex) { SunCalc.CITIES[0] }
            val now = System.currentTimeMillis()
            SunCalc.compute(city.lat, city.lon, now, SunCalc.timeZoneOffsetMinutes(now))
        }.getOrNull()
        val sunCity = SunCalc.CITIES.getOrElse(home.cityIndex) { SunCalc.CITIES[0] }.name
        val html = HomePage.html(
            tab.private, engineLabel(), prefs.shieldsEnabled, versionNameValue,
            home, bangs, sun, sunCity
        )
        Shield.setPageUrl(web, "")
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

        /** Suggestions for the home search field: history + a continue row. */
        @JavascriptInterface
        fun suggest(query: String?): String {
            if (!tab.isHome) return "[]"
            val q = query?.trim().orEmpty()
            if (q.isEmpty()) return "[]"
            val privateTab = tab.private || privateWindow
            val history = if (privateTab) emptyList() else {
                runCatching { store.history() }.getOrDefault(emptyList())
            }
            val items = runCatching { Suggestions.build(q, engineLabel(), history, 6) }
                .getOrDefault(emptyList())
            val arr = JSONArray()
            for (item in items) {
                arr.put(
                    JSONObject()
                        .put("label", item.label)
                        .put("detail", item.detail)
                        .put("value", item.value)
                        .put("search", item.isSearch)
                )
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun openInput(value: String?) {
            if (!tab.isHome) return
            val text = value?.trim().orEmpty()
            if (text.isEmpty()) return
            runOnUiThread {
                if (tab.isHome) {
                    hideKeyboard()
                    hideOmniboxSuggestions()
                    omnibox.clearFocus()
                    loadInTab(tab, resolveInput(text))
                }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String?) {
            if (!tab.isHome) return
            val target = url?.trim().orEmpty()
            if (!target.startsWith("http://", ignoreCase = true) &&
                !target.startsWith("https://", ignoreCase = true)
            ) return
            runOnUiThread {
                if (tab.isHome) {
                    hideKeyboard()
                    hideOmniboxSuggestions()
                    omnibox.clearFocus()
                    loadInTab(tab, target)
                }
            }
        }

        @JavascriptInterface
        fun action(name: String?) {
            if (!tab.isHome) return
            runOnUiThread {
                if (!tab.isHome) return@runOnUiThread
                hideKeyboard()
                when (name) {
                    "bookmarks" -> showBookmarks()
                    "history" -> showHistory()
                    "reading" -> showReadingList()
                    "workspaces" -> showWorkspaces()
                    "downloads" -> showDownloads()
                    "notes" -> showNotes()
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

        /** Quick notes for the home pinboard (normal tabs only). */
        @JavascriptInterface
        fun notes(): String {
            if (!tab.isHome || tab.private) return "[]"
            val arr = JSONArray()
            for (n in featureStore.notes().take(12)) {
                arr.put(
                    JSONObject()
                        .put("id", n.id)
                        .put("text", n.text)
                        .put("updatedAt", n.updatedAt)
                        .put("url", n.url)
                )
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun addNote(text: String?) {
            if (!tab.isHome || tab.private) return
            val clean = NoteItem.cleanText(text.orEmpty())
            if (clean.isEmpty()) return
            runOnUiThread { featureStore.addNote(clean) }
        }

        @JavascriptInterface
        fun deleteNote(id: String?) {
            if (!tab.isHome || tab.private) return
            val clean = id?.trim().orEmpty()
            if (clean.isEmpty()) return
            runOnUiThread { featureStore.deleteNote(clean) }
        }

        /** Reading-list preview for the home widget (normal tabs only). */
        @JavascriptInterface
        fun reading(): String {
            if (!tab.isHome || tab.private) return "[]"
            val arr = JSONArray()
            for (item in featureStore.readingList().take(5)) {
                arr.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("title", item.title)
                        .put("url", item.url)
                        .put("excerpt", item.excerpt)
                        .put("savedAt", item.savedAt)
                        .put("wordCount", item.wordCount)
                )
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun openReading(id: String?) {
            if (!tab.isHome || tab.private) return
            val clean = id?.trim().orEmpty()
            if (clean.isEmpty()) return
            val item = featureStore.readingItem(clean) ?: return
            runOnUiThread { openReadingItem(item) }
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
        hideOmniboxSuggestions()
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

    /**
     * Toggles the v1.4 reader: extracts the article once, re-renders it as a
     * clean document (keeping the tab's original URL) with typography, theme,
     * read-aloud, highlight and save-offline controls.
     */
    private fun toggleReaderMode() {
        val tab = activeTab() ?: return
        val web = tab.webView ?: return
        if (tab.url.isBlank() || isHomeUrl(tab.url)) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        if (tab.isReader) {
            exitReader(tab)
            return
        }
        toast("Preparing reader…")
        runCatching {
            web.evaluateJavascript("JSON.parse(" + FeatureWeb.EXTRACT_JS + ")", { result ->
                val article = parseArticleJson(result)
                if (article == null || article.optString("content").isBlank()) {
                    toast("Could not extract a readable article from this page")
                    return@evaluateJavascript
                }
                tabArticles[tab.id] = result
                renderReader(tab, article, featureStore.readerConfig)
            })
        }.onFailure { toast("Could not extract a readable article from this page") }
    }

    private fun parseArticleJson(result: String?): JSONObject? {
        if (result.isNullOrBlank() || result == "null") return null
        return runCatching { JSONObject(result) }.getOrNull()
    }

    private fun renderReader(tab: Tab, article: JSONObject, cfg: ReaderConfig) {
        val web = tab.webView ?: return
        val item = ReadingItem(
            id = "",
            url = tab.url,
            title = article.optString("title"),
            byline = article.optString("byline"),
            excerpt = article.optString("excerpt"),
            content = article.optString("content"),
            savedAt = System.currentTimeMillis(),
            wordCount = article.optInt("wordCount")
        )
        tab.isReader = true
        stopSpeaking()
        runCatching {
            web.removeJavascriptInterface("GloamReader")
            web.addJavascriptInterface(ReaderBridge(tab), "GloamReader")
            // document.write keeps the tab's original URL in the omnibox.
            web.evaluateJavascript(
                "document.open();document.write(" + FeatureWeb.quote(
                    FeatureWeb.readerHtml(item, cfg, tab.private)
                ) + ");document.close();",
                null
            )
        }
        toast(getString(R.string.reader_on))
    }

    private fun exitReader(tab: Tab) {
        val web = tab.webView ?: return
        tab.isReader = false
        stopSpeaking()
        runCatching { web.removeJavascriptInterface("GloamReader") }
        tabArticles.remove(tab.id)
        web.loadUrl(tab.url)
        toast(getString(R.string.reader_off))
    }

    /** Bridge for the in-page reader toolbar (only attached in reader mode). */
    private inner class ReaderBridge(private val tab: Tab) {

        @JavascriptInterface
        fun action(name: String?) {
            runOnUiThread {
                when (name) {
                    "exit" -> exitReader(tab)
                    "smaller" -> updateReaderCfg { it.copy(size = (it.size - 1).coerceAtLeast(13)) }
                    "bigger" -> updateReaderCfg { it.copy(size = (it.size + 1).coerceAtMost(28)) }
                    "font" -> updateReaderCfg { it.copy(font = nextIn(ReaderConfig.FONTS, it.font)) }
                    "theme" -> updateReaderCfg { it.copy(theme = nextIn(ReaderConfig.THEMES, it.theme)) }
                    "speed" -> updateReaderCfg { it.copy(ttsSpeed = nextSpeed(it.ttsSpeed)) }
                    "speak" -> toggleSpeaking(tab)
                    "highlight" -> highlightSelection(tab)
                    "archive" -> archiveReaderToReading(tab)
                }
            }
        }

        /** Saves the reader page's selected text as a quick note. */
        @JavascriptInterface
        fun highlight(text: String?) {
            runOnUiThread { highlightSelection(tab, text?.trim().orEmpty()) }
        }
    }

    private fun nextIn(values: List<String>, current: String): String {
        val index = values.indexOf(current)
        return values[(index + 1) % values.size]
    }

    private val SPEED_STEPS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    private fun nextSpeed(current: Float): Float {
        for (step in SPEED_STEPS) if (step > current + 0.01f) return step
        return SPEED_STEPS.first()
    }

    /** Persists a reader config change and restyles the open reader live. */
    private fun updateReaderCfg(transform: (ReaderConfig) -> ReaderConfig) {
        val cfg = transform(featureStore.readerConfig)
        featureStore.readerConfig = cfg
        if (speaking) runCatching { tts?.setSpeechRate(cfg.ttsSpeed) }
        val tab = activeTab() ?: return
        if (!tab.isReader) return
        runCatching {
            tab.webView?.evaluateJavascript(
                FeatureWeb.readerApplyJs(cfg, canSave = !tab.private), null
            )
        }
    }

    private fun ensureTts(): TextToSpeech? {
        if (tts != null) return tts
        runCatching {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    runCatching { tts?.setLanguage(java.util.Locale.US) }
                }
            }
        }
        return tts
    }

    private fun toggleSpeaking(tab: Tab) {
        if (speaking) {
            stopSpeaking()
            return
        }
        val article = parseArticleJson(tabArticles[tab.id]) ?: return
        val content = article.optString("content")
        if (content.isBlank()) return
        val engine = ensureTts() ?: return
        if (!ttsReady) {
            toast("Voice data is still loading — try again in a moment")
            return
        }
        speaking = true
        runCatching {
            engine.setSpeechRate(featureStore.readerConfig.ttsSpeed)
            engine.speak(
                content.replace('\n', ' ').take(20_000),
                TextToSpeech.QUEUE_FLUSH, null, "gloam-reader"
            )
        }
        runCatching {
            tab.webView?.evaluateJavascript(
                "window.__gloamReaderSpeak && window.__gloamReaderSpeak(true)", null
            )
        }
        toast("Reading aloud…")
    }

    private fun stopSpeaking() {
        if (!speaking && tts == null) return
        speaking = false
        runCatching { tts?.stop() }
        val tab = activeTab()
        if (tab?.isReader == true) {
            runCatching {
                tab.webView?.evaluateJavascript(
                    "window.__gloamReaderSpeak && window.__gloamReaderSpeak(false)", null
                )
            }
        }
    }

    /** Highlights saved as a quick note; private pages never leave a trace. */
    private fun highlightSelection(tab: Tab, provided: String = "") {
        if (tab.private) {
            toast("Private pages never leave a highlight behind")
            return
        }
        if (provided.isEmpty()) {
            toast("Select some text first, then tap Highlight")
            return
        }
        val source = tab.title.ifBlank { Shield.hostOf(tab.url) }
        val note = if (provided.length > NoteItem.MAX_TEXT - 80) {
            provided.take(NoteItem.MAX_TEXT - 80) + "…"
        } else {
            provided
        }
        featureStore.addNote("“$note”\n— $source", tab.url)
        toast("Saved to notes")
    }

    /** Archives the open reader article into the offline reading list. */
    private fun archiveReaderToReading(tab: Tab) {
        if (tab.private) {
            toast("Private pages are never saved to the reading list")
            return
        }
        val article = parseArticleJson(tabArticles[tab.id]) ?: return
        if (article.optString("content").isBlank()) {
            toast("Nothing to archive from this page")
            return
        }
        val item = featureStore.saveReading(
            ReadingItem(
                id = "",
                url = tab.url,
                title = article.optString("title"),
                byline = article.optString("byline"),
                excerpt = article.optString("excerpt"),
                content = article.optString("content"),
                savedAt = System.currentTimeMillis(),
                wordCount = article.optInt("wordCount")
            )
        )
        toast("Saved offline — ${item.title}")
    }

    /** Saves the current page's readable text for later, fully offline. */
    private fun saveCurrentPageToReading() {
        val tab = activeTab() ?: return
        val web = tab.webView
        if (web == null || tab.url.isBlank() || isHomeUrl(tab.url)) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        if (tab.private) {
            toast("Private pages are never saved to the reading list")
            return
        }
        toast("Extracting article…")
        runCatching {
            web.evaluateJavascript("JSON.parse(" + FeatureWeb.EXTRACT_JS + ")", { result ->
                val article = parseArticleJson(result)
                if (article == null || article.optString("content").isBlank()) {
                    toast("Could not extract a readable article from this page")
                    return@evaluateJavascript
                }
                val item = featureStore.saveReading(
                    ReadingItem(
                        id = "",
                        url = tab.url,
                        title = article.optString("title"),
                        byline = article.optString("byline"),
                        excerpt = article.optString("excerpt"),
                        content = article.optString("content"),
                        savedAt = System.currentTimeMillis(),
                        wordCount = article.optInt("wordCount")
                    )
                )
                toast("Saved for later — ${item.title}")
            })
        }.onFailure { toast("Could not extract a readable article from this page") }
    }

    // ------------------------------------------------------------ downloads

    /** Hands a download to the system DownloadManager (private tabs only). */
    private fun startSystemDownload(url: String, mimeType: String?) {
        runCatching {
            val fileName = DownloadNaming.fileNameFrom(url)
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
            dm.enqueue(request)
            toast(getString(R.string.download_started))
        }.onFailure { toast(getString(R.string.download_failed)) }
    }

    /** Confirms a private-tab download, then uses the untracked system flow. */
    private fun confirmPrivateDownload(url: String, mimeType: String?) {
        val name = DownloadNaming.fileNameFrom(url)
        openSheet(
            title = getString(R.string.private_download_title),
            subtitle = name,
            footer = { footer ->
                footer.addView(
                    GloamUi.dangerButton(this, getString(R.string.private_download_confirm)) {
                        closeSheet()
                        startSystemDownload(url, mimeType)
                    }
                )
                footer.addView(
                    GloamUi.outlineButton(this, getString(R.string.sheet_cancel), privateWindow) {
                        closeSheet()
                    }
                )
            }
        ) { body ->
            body.addView(
                sheetNote(
                    getString(R.string.private_download_note),
                    R.drawable.ic_lock, GloamUi.PRIVATE
                )
            )
        }
    }

    /** Normal-tab downloads go through Gloam's own resumable manager. */
    private fun startGloamDownload(
        url: String,
        mimeType: String?,
        userAgent: String?,
        pageUrl: String = ""
    ) {
        // Download Guard: executable/script/installer types and the
        // double-extension trick need an explicit yes first. The check is
        // local and offline; declining downloads nothing and records nothing.
        val name = DownloadNaming.fileNameFrom(url)
        if (DownloadNaming.riskFor(name) == "dangerous") {
            confirmRiskyDownload(name, DownloadNaming.isDoubleExtension(name)) {
                enqueueGloamDownload(url, mimeType, userAgent, pageUrl)
            }
            return
        }
        enqueueGloamDownload(url, mimeType, userAgent, pageUrl)
    }

    /** Confirmation sheet shown before a risky (dangerous-type) download. */
    private fun confirmRiskyDownload(
        name: String,
        doubleExtension: Boolean,
        onProceed: () -> Unit
    ) {
        val note = if (doubleExtension) {
            getString(R.string.risky_download_note_double, name)
        } else {
            getString(R.string.risky_download_note, name)
        }
        openSheet(
            title = getString(R.string.risky_download_title),
            subtitle = name,
            footer = { footer ->
                footer.addView(
                    GloamUi.dangerButton(this, getString(R.string.risky_download_confirm)) {
                        closeSheet()
                        onProceed()
                    }
                )
                footer.addView(
                    GloamUi.outlineButton(this, getString(R.string.sheet_cancel), privateWindow) {
                        closeSheet()
                    }
                )
            }
        ) { body ->
            body.addView(sheetNote(note, R.drawable.ic_shield, GloamUi.DANGER))
        }
    }

    /** Hands an accepted download to Gloam's own resumable manager. */
    private fun enqueueGloamDownload(
        url: String,
        mimeType: String?,
        userAgent: String?,
        pageUrl: String
    ) {
        val task = downloads.enqueue(
            url, null, mimeType, userAgent, featureStore.downloadAutoSort, pageUrl
        )
        if (task == null) {
            toast(getString(R.string.download_failed))
            return
        }
        toast("Downloading ${task.fileName}")
    }

    /** Gloam download manager: progress, pause/resume, cancel, open, remove. */
    private fun showDownloads() {
        openPanelTab(getString(R.string.downloads), "gloam://downloads") {
            val (scroll, body) = panelScroll()
            val items = downloads.tasks()
            body.addView(
                panelHeader(
                    getString(R.string.downloads),
                    if (items.isEmpty()) null else pluralRows(items.size, "download")
                )
            )
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_download, getString(R.string.no_downloads)))
            } else {
                for (task in items) body.addView(downloadRow(task))
            }
            if (items.any { it.active }) {
                body.addView(sheetNote(getString(R.string.downloads_active_note), R.drawable.ic_download))
                snackHandler.removeCallbacks(downloadsRefresh)
                snackHandler.postDelayed(downloadsRefresh, 500)
            }
            scroll
        }
    }

    private fun downloadRow(task: GloamDownloads.Task): View {
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.gloam_row)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(GloamUi.iconBubble(this, R.drawable.ic_download, accent, 40, 19, 14).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(GloamUi.text(this, task.fileName, 13.5f, GloamUi.TEXT, GloamUi.BODY_FAMILY, 600, 2))
        val percent = if (task.total > 0) {
            (task.received * 100 / task.total).coerceIn(0, 100)
        } else -1
        val eta = DownloadNaming.etaSeconds(task.received, task.total, task.speed)
        val statusText = when (task.status) {
            GloamDownloads.Status.RUNNING -> {
                val bits = ArrayList<String>()
                bits.add("Downloading")
                if (percent >= 0) bits.add("$percent%")
                if (task.speed > 0) bits.add("${downloadSize(task.speed)}/s")
                if (eta >= 0) bits.add("${downloadEta(eta)} left")
                if (task.connections > 1) bits.add("${task.connections} connections")
                bits.joinToString(" · ")
            }
            GloamDownloads.Status.QUEUED -> "Queued…"
            GloamDownloads.Status.PAUSED -> {
                val pct = if (percent >= 0) " · $percent%" else ""
                "Paused · ${downloadSize(task.received)}$pct"
            }
            GloamDownloads.Status.DONE -> "Done · ${downloadSize(task.received)}"
            GloamDownloads.Status.FAILED ->
                "Failed · ${task.error.ifBlank { "check the connection" }}"
        }
        val statusColor = when (task.status) {
            GloamDownloads.Status.RUNNING -> accent
            GloamDownloads.Status.DONE -> GloamUi.SIGNAL
            GloamDownloads.Status.FAILED -> GloamUi.DANGER
            GloamDownloads.Status.PAUSED -> GloamUi.WARNING
            GloamDownloads.Status.QUEUED -> GloamUi.TEXT_MUTED
        }
        titles.addView(
            GloamUi.text(
                this, statusText, 11f, statusColor, GloamUi.BODY_FAMILY, 600, 2
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            }
        )
        val sizeLine = if (task.total > 0) {
            "${downloadSize(task.received)} of ${downloadSize(task.total)} · ${downloads.folderLabel(task)}"
        } else {
            "${downloadSize(task.received)} downloaded · ${downloads.folderLabel(task)}"
        }
        titles.addView(
            GloamUi.text(
                this, sizeLine, 10.5f, GloamUi.TEXT_MUTED, GloamUi.BODY_FAMILY, 400, 2
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }
        )
        val sourcePage = task.pageUrl.ifBlank { task.url }
        val sourceHost = Shield.hostOf(sourcePage).ifBlank { "unknown source" }
        titles.addView(
            GloamUi.text(
                this, "From $sourceHost · $sourcePage", 10.5f, GloamUi.TEXT_MUTED,
                GloamUi.BODY_FAMILY, 400, 2
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }
        )
        if (task.pageUrl.isNotBlank() && task.pageUrl != task.url) {
            val fileHost = Shield.hostOf(task.url).ifBlank { "unknown host" }
            titles.addView(
                GloamUi.text(
                    this, "File · $fileHost · ${task.url}", 10f, GloamUi.TEXT_MUTED,
                    GloamUi.BODY_FAMILY, 400, 1
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(1) }
                }
            )
        }
        // Download Guard: keep risky file types visibly flagged in the list.
        val riskNote = when {
            task.risk == "dangerous" && task.doubleExtension ->
                getString(R.string.download_risk_double_note)
            task.risk == "dangerous" ->
                getString(R.string.download_risk_dangerous_note)
            task.risk == "caution" ->
                getString(R.string.download_risk_caution_note)
            else -> null
        }
        if (riskNote != null) {
            val riskColor = if (task.risk == "dangerous") GloamUi.DANGER else GloamUi.WARNING
            titles.addView(
                GloamUi.text(
                    this, "⚠ $riskNote", 10f, riskColor,
                    GloamUi.BODY_FAMILY, 500, 2
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(3) }
                }
            )
        }
        top.addView(titles)
        row.addView(top)
        if ((task.status == GloamDownloads.Status.RUNNING ||
                task.status == GloamDownloads.Status.PAUSED) && task.total > 0
        ) {
            row.addView(
                ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = percent.coerceIn(0L, 100L).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(4)
                    ).apply { topMargin = dp(8) }
                }
            )
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        fun action(label: String, accentHex: String, onClick: () -> Unit) {
            actions.addView(smallButton(label, accentHex, onClick))
        }
        when (task.status) {
            GloamDownloads.Status.RUNNING, GloamDownloads.Status.QUEUED -> {
                action("Pause", GloamUi.WARNING) {
                    downloads.pause(task.id)
                    refreshActivePanel()
                }
                action("Cancel", GloamUi.DANGER) {
                    downloads.cancel(task.id)
                    refreshActivePanel()
                }
            }
            GloamDownloads.Status.PAUSED -> {
                action("Resume", GloamUi.SIGNAL) {
                    downloads.resume(task.id)
                    refreshActivePanel()
                }
                action("Cancel", GloamUi.DANGER) {
                    downloads.cancel(task.id)
                    refreshActivePanel()
                }
            }
            GloamDownloads.Status.DONE -> {
                action("Open", GloamUi.BLUEPRINT) { openGloamDownload(task) }
                action("Remove", GloamUi.DANGER) {
                    downloads.remove(task.id)
                    refreshActivePanel()
                }
            }
            GloamDownloads.Status.FAILED -> {
                action("Retry", GloamUi.SIGNAL) {
                    downloads.resume(task.id)
                    refreshActivePanel()
                }
                action("Remove", GloamUi.DANGER) {
                    downloads.remove(task.id)
                    refreshActivePanel()
                }
            }
        }
        row.addView(actions)
        return row
    }

    private fun smallButton(label: String, accentHex: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(38)
            setPadding(dp(14), 0, dp(14), 0)
            setTypeface(GloamUi.typeface(this@MainActivity, GloamUi.DISPLAY_FAMILY, 600), Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(accentHex))
            setBackgroundResource(R.drawable.gloam_button_outline)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { marginEnd = dp(8) }
            setOnClickListener { onClick() }
        }

    private fun downloadSize(bytes: Long): String = when {
        bytes <= 0 -> "0 KB"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0)
    }

    private fun downloadEta(seconds: Long): String = when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }

    private fun openGloamDownload(task: GloamDownloads.Task) {
        val file = downloads.fileFor(task)
        if (!file.exists()) {
            toast(getString(R.string.download_not_ready))
            return
        }
        val uri = runCatching {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        }.getOrNull()
        if (uri == null) {
            toast(getString(R.string.download_open_failed))
            return
        }
        runCatching {
            startActivity(DocumentViewerActivity.intent(this, uri.toString(), task.fileName))
        }.onFailure { toast(getString(R.string.download_open_failed)) }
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
            val url = request.url?.toString() ?: return null
            if (url.startsWith(HomePage.BASE_URL)) {
                if (url.startsWith(HomePage.BASE_URL + "fonts/")) return fontResponse(url)
                return null
            }
            if (!prefs.shieldsEnabled) return null
            val mainFrame = request.isForMainFrame
            val page = if (mainFrame) "" else Shield.pageUrl(view)
            val headers = runCatching { request.requestHeaders }.getOrNull()
            if (Shield.shouldBlock(url, page, mainFrame, headers)) {
                return Shield.blockedResponse(url, mainFrame)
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
            runCatching { view.removeJavascriptInterface("GloamAutofill") }
            if (isHomeUrl(u)) {
                tab.isHome = true
                tab.url = ""
                Shield.setPageUrl(view, "")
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
                Shield.setPageUrl(view, u)
                Shield.beginPage(u)
                applySitePermissions(view, u, tab.private)
                injectShieldScripts(view, u)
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
                Shield.setPageUrl(view, "")
                tab.title = if (tab.private) privateLabel() else getString(R.string.new_tab)
            } else {
                if (tab.isHome) {
                    tab.isHome = false
                    runCatching { view.removeJavascriptInterface("Gloam") }
                }
                tab.url = u
                Shield.setPageUrl(view, u)
                injectShieldScripts(view, u)
                tab.title = view.title.orEmpty()
                if (!tab.private && u.startsWith("http", ignoreCase = true)) {
                    store.recordVisit(u, tab.title)
                }
                if (tab.private && u.startsWith("http", ignoreCase = true)) {
                    // Private session history stays in memory for this session.
                    sessionHistory.add(u to tab.title.ifBlank { Shield.hostOf(u) })
                    if (sessionHistory.size > 200) sessionHistory.removeAt(0)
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

    /**
     * Applies the per-site permission set for [url] to [view]: JavaScript,
     * images, cookies and third-party cookies. Pop-ups are enforced in
     * `onCreateWindow` and location in `onGeolocationPermissionsShowPrompt`.
     */
    private fun applySitePermissions(view: WebView, url: String, isPrivate: Boolean) {
        val host = Shield.hostOf(url)
        if (host.isBlank() || !url.startsWith("http", ignoreCase = true)) return
        val perms = featureStore.permissionsFor(host, isPrivate)
        runCatching {
            view.settings.javaScriptEnabled = perms.js
            view.settings.blockNetworkImage = !perms.images
        }
        runCatching {
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(perms.cookies)
            cookies.setAcceptThirdPartyCookies(view, perms.cookies && perms.thirdPartyCookies)
        }
    }

    /** Fallback Shield injection for WebViews without document-start support. */
    private fun injectShieldScripts(view: WebView, url: String) {
        if (!prefs.shieldsEnabled) return
        if (shieldFallback[view] != true) return
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().lowercase()
        if (host.isBlank() || host == "gloam.local") return
        val agent = Shield.agentScript(this)
        if (agent.isNotEmpty()) runCatching { view.evaluateJavascript(agent, null) }
        if (host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
        ) {
            val yt = Shield.youtubeScript(this)
            if (yt.isNotEmpty()) runCatching { view.evaluateJavascript(yt, null) }
        }
    }

    /** Serve bundled Blue Hour fonts to the local new-tab document. */
    private fun fontResponse(url: String): WebResourceResponse? {
        val name = url.substringAfter("fonts/").substringBefore('?').substringBefore('#')
        if (name != "sora.ttf" && name != "inter.ttf" && name != "jetbrains_mono.ttf") return null
        return runCatching {
            WebResourceResponse(
                "font/ttf", null, 200, "OK",
                mapOf(
                    "Cache-Control" to "public, max-age=31536000, immutable",
                    "Access-Control-Allow-Origin" to "*"
                ),
                assets.open("fonts/$name")
            )
        }.getOrNull()
    }

    private fun injectAutofill(tab: Tab, url: String) {
        val view = tab.webView ?: return
        if (tab.isPanel || tab.private || privateWindow) {
            runCatching { view.removeJavascriptInterface("GloamAutofill") }
            return
        }
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            runCatching { view.removeJavascriptInterface("GloamAutofill") }
            return
        }
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        if (host.isBlank()) return
        val logins = runCatching { vault.matchingLogins(host) }.getOrDefault(emptyList())
        val profiles = runCatching { vault.profiles() }.getOrDefault(emptyList())
        if (logins.isEmpty() && profiles.isEmpty()) {
            runCatching { view.removeJavascriptInterface("GloamAutofill") }
            return
        }
        // Only labels/option ids go into the page. The credential payload stays
        // native until biometric verification succeeds in handleAutofillRequest.
        val script = Autofill.scriptFor(url, logins, profiles) ?: return
        runCatching {
            view.removeJavascriptInterface("GloamAutofill")
            view.addJavascriptInterface(
                Autofill.Bridge(this, tab, url, logins, profiles),
                "GloamAutofill"
            )
            view.evaluateJavascript(script, null)
        }
    }

    /**
     * Called from the page's `GloamAutofill` bridge when the user taps a fill
     * suggestion. Re-validates the tab/host, requires Android biometric
     * confirmation, and only then evaluates the fill script with the selected
     * credential. Fails closed when no biometric is enrolled/available.
     */
    internal fun handleAutofillRequest(
        tab: Tab,
        pageUrl: String,
        logins: List<Vault.Login>,
        profiles: List<Vault.Profile>,
        optionId: String
    ) {
        if (privateWindow || tab.private || tab.isPanel) return
        if (tabs.none { it === tab }) return
        val view = tab.webView ?: return
        val current = view.url.orEmpty()
        if (!current.startsWith("http://", ignoreCase = true) &&
            !current.startsWith("https://", ignoreCase = true)
        ) return
        val expectedHost = Shield.hostOf(pageUrl).lowercase().removePrefix("www.")
        val currentHost = Shield.hostOf(current).lowercase().removePrefix("www.")
        if (expectedHost.isBlank() || currentHost.isBlank()) return
        if (!(currentHost == expectedHost || currentHost.endsWith(".$expectedHost") ||
                expectedHost.endsWith(".$currentHost"))
        ) return
        val option = Autofill.resolve(optionId, logins, profiles) ?: return
        if (autofillPromptActive) return
        val status = biometricStatus()
        if (status != BiometricManager.BIOMETRIC_SUCCESS) {
            val message = when (status) {
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    "Set up a biometric (fingerprint or face) in Android Settings to autofill."
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                    "This device has no biometric sensor; autofill verification is unavailable."
                1001 ->
                    "This device does not support biometric verification; autofill was not filled."
                BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                    "Biometric verification is temporarily unavailable. Try again."
                else -> "Biometric verification is unavailable. Autofill was not filled."
            }
            toast(message)
            runCatching { view.evaluateJavascript("(function(){try{var h=document.getElementById('__gloam_autofill_host__');h&&h.parentNode&&h.parentNode.removeChild(h);}catch(e){}})();", null) }
            return
        }
        autofillPromptActive = true
        val host = currentHost
        try {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Verify to autofill")
                .setSubtitle("Confirm your identity to fill \"${option.label}\" on $host")
                .setNegativeButton("Cancel", mainExecutor) { _, _ ->
                    autofillPromptActive = false
                }
                .build()
            prompt.authenticate(
                CancellationSignal(),
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        autofillPromptActive = false
                        // Re-check the tab is still on the same site before filling.
                        val latest = view.url.orEmpty()
                        val latestHost = Shield.hostOf(latest).lowercase().removePrefix("www.")
                        if (privateWindow || tab.private || tab.isPanel || tabs.none { it === tab }) return
                        if (latestHost != currentHost && !latestHost.endsWith(".$currentHost")) return
                        val script = Autofill.fillScript(optionId, logins, profiles) ?: return
                        runCatching { view.evaluateJavascript(script, null) }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        autofillPromptActive = false
                        runCatching {
                            view.evaluateJavascript(
                                "(function(){try{var h=document.getElementById('__gloam_autofill_host__');h&&h.parentNode&&h.parentNode.removeChild(h);}catch(e){}})();",
                                null
                            )
                        }
                        if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        ) {
                            toast("Autofill was not filled: ${errString ?: "verification failed"}")
                        }
                    }

                    override fun onAuthenticationFailed() {
                        // Keep the prompt open for another attempt; the system UI
                        // already reports the failure inline.
                    }
                }
            )
        } catch (e: Exception) {
            autofillPromptActive = false
            toast("Biometric verification is unavailable. Autofill was not filled.")
        }
    }

    private fun biometricStatus(): Int {
        return runCatching {
            val manager = getSystemService(BiometricManager::class.java)
                ?: return 1001
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            } else {
                @Suppress("DEPRECATION")
                manager.canAuthenticate()
            }
        }.getOrDefault(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)
    }

    private fun tabForView(view: WebView): Tab? = tabs.firstOrNull { it.webView === view }

    private fun navigateFromOmnibox() {
        val text = omnibox.text.toString().trim()
        if (text.isEmpty()) return
        hideOmniboxSuggestions()
        hideKeyboard()
        omnibox.clearFocus()
        loadInActiveTab(resolveInput(text))
    }

    // ---------------------------------------------------- omnibox suggestions

    /** Rebuilds the suggestion popup for the current omnibox text. */
    private fun refreshOmniboxSuggestions() {
        if (!::suggestPanel.isInitialized) return
        if (customView != null || !omnibox.hasFocus() || omnibox.text.isNullOrBlank()) {
            hideOmniboxSuggestions()
            return
        }
        val query = omnibox.text.toString()
        val tab = activeTab()
        val privateTab = privateWindow || tab?.private == true
        val history = if (privateTab) emptyList() else {
            runCatching { store.history() }.getOrDefault(emptyList())
        }
        val items = runCatching { Suggestions.build(query, engineLabel(), history, 7) }
            .getOrDefault(emptyList())
        if (items.isEmpty()) {
            hideOmniboxSuggestions()
            return
        }
        omniboxSuggestions = items
        suggestPanel.removeAllViews()
        val accent = if (privateTab) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        for (item in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = false
                setBackgroundResource(R.drawable.gloam_row)
                setPadding(dp(14), dp(9), dp(14), dp(9))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6); marginEnd = dp(6) }
                setOnClickListener {
                    omnibox.setText(item.value)
                    omnibox.setSelection(omnibox.text.length)
                    navigateFromOmnibox()
                }
            }
            row.addView(GloamUi.text(this, item.label, 13.5f, GloamUi.TEXT, weight = 600, maxLines = 1))
            row.addView(GloamUi.text(this, item.detail, 11f, if (item.isSearch) accent else GloamUi.TEXT_MUTED, maxLines = 1))
            suggestPanel.addView(row)
        }
        suggestPanel.visibility = View.VISIBLE
    }

    private fun hideOmniboxSuggestions() {
        if (::suggestPanel.isInitialized) {
            suggestPanel.visibility = View.GONE
            suggestPanel.removeAllViews()
        }
        omniboxSuggestions = emptyList()
    }

    private fun resolveInput(text: String): String {
        // `!keyword query` runs against built-in + custom search bangs first.
        Bangs.resolve(text, featureStore.customBangs())?.let { return it }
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
        Shield.setPageUrl(web, target)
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
            fun rowText(iconRes: Int, label: String, action: () -> Unit) {
                body.addView(
                    GloamUi.rowCard(this, iconRes, label, accentHex = accent, chevron = true) {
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
                rowText(R.drawable.ic_picker, "Media on this page") { showMediaSheet() }
                rowText(R.drawable.ic_shield, "Gloam Shield") { showShieldSheet() }
                row(R.drawable.ic_print, R.string.print_page) { printCurrentPage() }
                row(R.drawable.ic_bookmark, R.string.add_bookmark) { bookmarkCurrent() }
                row(R.drawable.ic_bookmark, R.string.bookmarks) { showBookmarks() }
                rowText(R.drawable.ic_history, getString(R.string.session_history)) { showPrivateHistory() }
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
                rowText(R.drawable.ic_bookmark, getString(R.string.reading_save)) { saveCurrentPageToReading() }
                rowText(R.drawable.ic_workspaces, getString(R.string.workspaces)) { showWorkspaces() }
                rowText(R.drawable.ic_notes, getString(R.string.notes)) { showNotes() }
                rowText(R.drawable.ic_picker, "Media on this page") { showMediaSheet() }
                rowText(R.drawable.ic_shield, "Gloam Shield") { showShieldSheet() }
                row(R.drawable.ic_print, R.string.print_page) { printCurrentPage() }
                row(R.drawable.ic_bookmark, R.string.add_bookmark) { bookmarkCurrent() }
                row(R.drawable.ic_bookmark, R.string.bookmarks) { showBookmarks() }
                row(R.drawable.ic_history, R.string.history) { showHistory() }
                row(R.drawable.ic_download, R.string.downloads) { showDownloads() }
                rowText(R.drawable.ic_settings, getString(R.string.site_permissions)) { showSitePermissions() }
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
                GloamUi.rowCard(this, R.drawable.ic_file, "${getString(R.string.import_from_file)} (CSV, XLSX, JSON, HTML)",
                    accentHex = accent, chevron = true) { pickImportFile() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_key, getString(R.string.system_autofill_settings),
                    accentHex = accent, chevron = true) { openAutofillSettings() }
            )
            body.addView(sheetSection("Sync (opt-in)"))
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.sync_vault_title),
                    getString(R.string.sync_vault_desc),
                    featureStore.vaultSyncEnabled, priv
                ) { featureStore.vaultSyncEnabled = it }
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

    // -------------------------------------------------- share target & clipboard sync

    /**
     * Share-sheet target (Settings > share > Gloam): record text/plain shares
     * in the local share inbox and, when paired with share sync on, push them
     * to Gloam on Windows at the next sync. Private windows never share.
     */
    private fun handleSendIntent(sendIntent: Intent?): Boolean {
        if (sendIntent == null || sendIntent.action != Intent.ACTION_SEND) return false
        if (sendIntent.type != "text/plain") return false
        val text = sendIntent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val subject = sendIntent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        if (text.isEmpty() && subject.isEmpty()) return false
        val share = prefs.addShare(if (text.isNotEmpty()) text else subject, title = subject)
        val canSync = prefs.isPaired && featureStore.shareSyncEnabled && !privateWindow
        if (canSync) {
            requestBackgroundSync()
        }
        val message = buildString {
            append("Shared with Gloam")
            if (share != null) {
                val label = share.text.ifBlank { share.url }
                if (label.isNotBlank()) append(": ").append(label.take(120))
            }
            if (canSync) {
                append("\n\nSyncing with Gloam on Windows\u2026")
            } else if (prefs.isPaired) {
                append("\n\nTurn on Share sync in Settings > Sync to send it to your PC.")
            }
        }
        sheetRoot.post {
            openSheet(title = getString(R.string.share_received_title)) { body ->
                body.addView(sheetNote(message.trim(), R.drawable.ic_check, GloamUi.SIGNAL))
                val target = share?.url?.takeIf { it.isNotBlank() }
                if (target != null) {
                    body.addView(
                        GloamUi.primaryButton(this, getString(R.string.share_open_link), privateWindow) {
                            closeSheet()
                            addTab(target = target)
                        }
                    )
                }
            }
        }
        return true
    }

    /** Register the clipboard listener (normal windows only). */
    private fun startClipboardWatch() {
        if (privateWindow || clipboardListener != null) return
        runCatching {
            val manager = getSystemService(ClipboardManager::class.java) ?: return
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                recordCurrentClipboard(true)
            }
            clipboardListener = listener
            manager.addPrimaryClipChangedListener(listener)
        }
    }

    /**
     * Mirror the current clipboard into the sync payload (opt-in). Echoes of
     * text applied from the phone are ignored because it already equals the
     * stored text. Android only lets a focused app read the clipboard, so
     * this runs while Gloam is in the foreground.
     */
    private fun recordCurrentClipboard(triggerSync: Boolean) {
        if (privateWindow || !featureStore.clipboardSyncEnabled) return
        val manager = runCatching { getSystemService(ClipboardManager::class.java) }.getOrNull() ?: return
        val text = runCatching {
            val clip = manager.primaryClip
            clip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        }.getOrDefault("")
        val clean = text.take(16_000)
        if (clean.isEmpty() || clean == prefs.clipboardText) return
        prefs.clipboardText = clean
        prefs.clipboardAt = System.currentTimeMillis()
        if (triggerSync) requestBackgroundSync()
    }

    /**
     * Apply clipboard text received from Windows: store it and put it on the
     * device clipboard (the listener ignores the echo). Returns true when the
     * clipboard was updated. Private windows are never involved.
     */
    private fun applyRemoteClipboard(text: String, updatedAt: Long, sourceName: String): Boolean {
        if (privateWindow || !featureStore.clipboardSyncEnabled) return false
        val clean = text.take(16_000)
        if (clean.isEmpty() || clean == prefs.clipboardText) return false
        if (updatedAt in 1..prefs.clipboardAt) return false
        prefs.clipboardText = clean
        prefs.clipboardAt = updatedAt
        runOnUiThread {
            runCatching {
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Gloam", clean))
            }
            toast("Clipboard updated from $sourceName")
        }
        return true
    }

    /**
     * Quietly sync with the paired Windows PC after a local change (clipboard
     * copy, share, resume). Debounced so bursts coalesce into one request;
     * manual "Sync now" stays available in the sync panel.
     */
    private fun requestBackgroundSync() {
        if (privateWindow || !prefs.isPaired) return
        val host = prefs.serverHost
        if (host.isBlank()) return
        backgroundSyncPending?.let { snackHandler.removeCallbacks(it) }
        val pending = Runnable {
            backgroundSyncPending = null
            syncNow(host, prefs.serverPort.toString(), silent = true)
        }
        backgroundSyncPending = pending
        snackHandler.postDelayed(pending, 1500)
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
                body.addView(
                    GloamUi.switchRow(
                        this, getString(R.string.sync_vault_title),
                        getString(R.string.sync_vault_desc),
                        featureStore.vaultSyncEnabled, priv
                    ) { featureStore.vaultSyncEnabled = it }
                )
                body.addView(
                    GloamUi.switchRow(
                        this, getString(R.string.sync_clipboard_title),
                        getString(R.string.sync_clipboard_desc),
                        featureStore.clipboardSyncEnabled, priv
                    ) {
                        featureStore.clipboardSyncEnabled = it
                        if (it) recordCurrentClipboard(false)
                    }
                )
                body.addView(
                    GloamUi.switchRow(
                        this, getString(R.string.sync_shares_title),
                        getString(R.string.sync_shares_desc),
                        featureStore.shareSyncEnabled, priv
                    ) { featureStore.shareSyncEnabled = it }
                )
                // Shared links/text inbox (additive by id, newest first).
                body.addView(sheetSection(getString(R.string.shares_title)))
                val shares = prefs.shares()
                if (shares.isEmpty()) {
                    body.addView(sheetNote(getString(R.string.shares_empty), R.drawable.ic_info))
                } else {
                    val shareAccent = if (priv) GloamUi.PRIVATE else GloamUi.BLUEPRINT
                    for (share in shares.take(20)) {
                        val title = share.title.ifBlank { share.text.ifBlank { share.url } }
                        val rawDetail = if (share.url.isNotEmpty() && share.url != share.text) share.url else share.text
                        val detail = if (rawDetail.length > 90) rawDetail.take(87) + "\u2026" else rawDetail
                        body.addView(
                            GloamUi.listRow(
                                this, R.drawable.ic_external,
                                title, detail,
                                accentHex = shareAccent,
                                trailingIconRes = R.drawable.ic_trash,
                                onTrailingClick = {
                                    prefs.removeShare(share.id)
                                    refreshActivePanel()
                                }
                            ) {
                                val target = share.url.ifBlank { share.text }
                                if (target.startsWith("http://") || target.startsWith("https://")) {
                                    addTab(target = target)
                                } else {
                                    runCatching {
                                        getSystemService(ClipboardManager::class.java)
                                            ?.setPrimaryClip(ClipData.newPlainText("Gloam", target))
                                    }
                                    toast(getString(R.string.share_copied_toast))
                                }
                            }
                        )
                    }
                }
                val (_, shareField) = GloamUi.labeledField(
                    this, getString(R.string.share_hint), getString(R.string.share_hint),
                    "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, priv
                )
                body.addView(shareField.parent as View)
                body.addView(
                    GloamUi.primaryButton(this, getString(R.string.share_send), priv) {
                        val text = shareField.text.toString().trim()
                        if (text.isEmpty()) {
                            toast("Type something to share first")
                        } else {
                            prefs.addShare(text)
                            shareField.setText("")
                            val queued = prefs.isPaired && featureStore.shareSyncEnabled
                            toast(if (queued) "Queued for the next sync" else "Saved to your shares")
                            refreshActivePanel()
                            if (queued) requestBackgroundSync()
                        }
                    }
                )
                body.addView(
                    sheetNote(
                        "Notes sync too: the pinboard merges with Gloam on Windows " +
                            "newer-note-wins. Private pages are never part of it.",
                        R.drawable.ic_notes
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
                // Pull the existing Windows bookmarks/history/notes once.
                val snapshot = SyncClient.snapshot(host, port, result.deviceToken)
                val (addedBm, addedH) = store.mergeRemote(snapshot.bookmarks, snapshot.history)
                val noteResult = featureStore.mergeNotes(snapshot.notes)
                prefs.lastSyncAt = System.currentTimeMillis() / 1000
                prefs.lastReceivedBookmarks = addedBm
                prefs.lastReceivedHistory = addedH
                var vaultMessage = ""
                if (snapshot.vaultBlob.isNotBlank() && featureStore.vaultSyncEnabled) {
                    vaultMessage = mergeVaultBlob(snapshot.vaultBlob)
                }
                val addedShares = if (featureStore.shareSyncEnabled) prefs.mergeShares(snapshot.shares) else 0
                applyRemoteClipboard(
                    snapshot.clipboardText, snapshot.clipboardAt,
                    result.serverName.ifBlank { host }
                )
                runOnUiThread {
                    toast("Paired with ${result.serverName.ifBlank { host }}")
                    if (addedBm + addedH > 0) {
                        toast("Pulled $addedBm bookmarks · $addedH history items")
                    }
                    if (noteResult.added + noteResult.updated > 0) {
                        toast("Notes: ${noteResult.added} new · ${noteResult.updated} updated")
                    }
                    if (vaultMessage.isNotEmpty()) toast(vaultMessage)
                    if (addedShares > 0) toast("$addedShares shares pulled from Windows")
                    refreshActivePanel()
                }
            } catch (e: SyncClient.SyncException) {
                runOnUiThread { toast(e.message ?: "Pairing failed") }
            }
        }.start()
    }

    private fun syncNow(host: String, portText: String, silent: Boolean = false) {
        val port = portText.toIntOrNull() ?: prefs.serverPort
        if (!prefs.isPaired) {
            if (!silent) toast("Pair first with the code shown in Gloam on Windows")
            return
        }
        val deviceName = prefs.deviceName.ifBlank { Build.MODEL ?: "Android device" }
        val bookmarks = store.syncBookmarks()
        val history = store.syncHistory()
        Thread {
            try {
                // Opt-in v2 payloads: notes always (when non-empty), the vault
                // only when the user enabled encrypted vault sync.
                val notes = featureStore.notes()
                val vaultBlob = if (featureStore.vaultSyncEnabled && prefs.isPaired) {
                    runCatching {
                        VaultCrypto.encrypt(vault.exportJson(), prefs.deviceToken)
                    }.getOrNull()
                } else null
                val clipboardText = if (featureStore.clipboardSyncEnabled) prefs.clipboardText else null
                val sharesToSend = if (featureStore.shareSyncEnabled) prefs.shares().take(100) else emptyList()
                val result = SyncClient.sync(
                    host, port, prefs.deviceToken, prefs.deviceId, deviceName,
                    bookmarks, history, notes, vaultBlob, clipboardText, prefs.clipboardAt, sharesToSend
                )
                val (addedBm, addedH) = store.mergeRemote(result.bookmarks, result.history)
                val noteResult = featureStore.mergeNotes(result.notes)
                prefs.serverHost = host.trim()
                prefs.serverPort = port
                prefs.serverName = result.deviceName
                prefs.lastSyncAt = System.currentTimeMillis() / 1000
                prefs.lastSentBookmarks = bookmarks.size
                prefs.lastSentHistory = history.size
                prefs.lastReceivedBookmarks = result.receivedBookmarks
                prefs.lastReceivedHistory = result.receivedHistory
                var vaultMessage = ""
                if (result.vaultBlob.isNotBlank() && featureStore.vaultSyncEnabled) {
                    vaultMessage = mergeVaultBlob(result.vaultBlob)
                }
                val addedShares = if (featureStore.shareSyncEnabled) prefs.mergeShares(result.shares) else 0
                val clipboardApplied = applyRemoteClipboard(
                    result.clipboardText, result.clipboardAt,
                    result.deviceName.ifBlank { "Windows" }
                )
                runOnUiThread {
                    if (!silent || addedShares > 0 || vaultMessage.isNotEmpty() ||
                        clipboardApplied || result.addedVaultLogins > 0
                    ) {
                    toast(
                        getString(
                            R.string.sync_result,
                            bookmarks.size, history.size,
                            result.receivedBookmarks, result.receivedHistory
                        )
                    )
                    }
                    if (noteResult.added + noteResult.updated > 0) {
                        toast("Notes: ${noteResult.added} new · ${noteResult.updated} updated")
                    }
                    if (vaultMessage.isNotEmpty()) toast(vaultMessage)
                    if (addedShares > 0) {
                        toast("$addedShares new share" + (if (addedShares == 1) "" else "s") + " from Windows")
                    }
                    refreshActivePanel()
                }
            } catch (e: SyncClient.SyncException) {
                if (!silent) runOnUiThread { toast(e.message ?: "Sync failed") }
            }
        }.start()
    }

    /**
     * Decrypts an opaque vault envelope with this device's pairing secret and
     * merges it additively. Returns a short status message ("" when there is
     * nothing to report). Runs on a background thread.
     */
    private fun mergeVaultBlob(blob: String): String {
        val plain = VaultCrypto.decrypt(blob, prefs.deviceToken)
        if (plain == null) {
            return "Vault sync: received an envelope this device could not open"
        }
        val (logins, profiles) = vault.mergeJson(plain)
        return if (logins + profiles > 0) {
            "Vault sync added $logins logins · $profiles details"
        } else {
            ""
        }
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
                ) {
                    prefs.shieldsEnabled = it
                    Shield.updateEnabled(it)
                }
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

            // Features — reading list, notes, workspaces, permissions, bangs.
            body.addView(sheetSection(getString(R.string.settings_features)))
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_workspaces, getString(R.string.workspaces),
                    accentHex = accent, chevron = true) { showWorkspaces() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_notes, getString(R.string.notes),
                    accentHex = accent, chevron = true) { showNotes() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_reader, getString(R.string.reading_list),
                    accentHex = accent, chevron = true) { showReadingList() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_lock, getString(R.string.site_permissions),
                    accentHex = accent, chevron = true) { showSitePermissions() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_search, getString(R.string.bangs_title),
                    accentHex = accent, chevron = true) { showBangsEditor() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_home, getString(R.string.home_customize),
                    accentHex = accent, chevron = true) { showHomeCustomize() }
            )
            body.addView(
                GloamUi.rowCard(this, R.drawable.ic_tabs, getString(R.string.toolbar_title),
                    accentHex = accent, chevron = true) { showToolbarEditor() }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.gesture_pull_focus),
                    getString(R.string.gesture_pull_focus_desc), featureStore.pullToFocus, priv
                ) { featureStore.pullToFocus = it }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.gesture_swipe_tabs),
                    getString(R.string.gesture_swipe_tabs_desc), featureStore.swipeTabs, priv
                ) { featureStore.swipeTabs = it }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.download_sort),
                    getString(R.string.download_sort_desc), featureStore.downloadAutoSort, priv
                ) { featureStore.downloadAutoSort = it }
            )
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.private_secure),
                    getString(R.string.private_secure_desc), featureStore.privateSecureRecents, priv
                ) {
                    featureStore.privateSecureRecents = it
                    applyPrivateSecureFlag()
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

    // ------------------------------------------------------------ shield sheet

    /** Per-page Shield stats, per-site overrides, element zapper, filters. */
    private fun showShieldSheet() {
        val tab = activeTab()
        val web = tab?.webView
        if (web == null || tab.isHome || tab.url.isBlank()) {
            openSheet(
                title = "Gloam Shield",
                subtitle = "Ads, trackers and elements"
            ) { body ->
                body.addView(
                    sheetNote(
                        "Gloam Shield blocks ads, trackers and known malicious " +
                            "requests with local filter lists, and hides ad " +
                            "elements on pages. Open a site to manage it here.",
                        R.drawable.ic_shield
                    )
                )
                body.addView(
                    GloamUi.switchRow(
                        this, getString(R.string.settings_shields),
                        getString(R.string.settings_shields_desc),
                        prefs.shieldsEnabled, privateWindow
                    ) {
                        prefs.shieldsEnabled = it
                        Shield.updateEnabled(it)
                    }
                )
            }
            return
        }
        val stats = Shield.statsFor(web)
        val host = stats.host
        val site = featureStore.siteShield(host)
        openSheet(
            title = if (host.isBlank()) "Gloam Shield" else host,
            subtitle = pluralRows(stats.blocked, "request blocked on this page"),
            footer = { footer ->
                footer.addView(
                    GloamUi.outlineButton(
                        this, getString(R.string.shields_zapper), privateWindow,
                        R.drawable.ic_picker
                    ) {
                        closeSheet()
                        startZapper(web, host)
                    }
                )
                footer.addView(
                    GloamUi.outlineButton(
                        this, getString(R.string.shields_custom_rules), privateWindow,
                        R.drawable.ic_file
                    ) {
                        closeSheet()
                        showCustomRules()
                    }
                )
            }
        ) { body ->
            body.addView(
                sheetNote(
                    if (stats.blocked > 0 || stats.hiddenRules > 0) {
                        "${stats.blocked} requests blocked and ${stats.hiddenRules} " +
                            "element-hiding rules applied on this page."
                    } else {
                        "Nothing blocked on this page yet. Scroll or reload to let " +
                            "Shield count requests."
                    },
                    R.drawable.ic_shield,
                    if (stats.blocked > 0) GloamUi.SIGNAL else GloamUi.BLUEPRINT
                )
            )
            body.addView(sheetSection("This site"))
            body.addView(
                GloamUi.switchRow(
                    this, "Block ads & trackers here",
                    if (site?.blocking != null) "Site override" else "Follows the global Shields setting",
                    site?.blocking ?: true, privateWindow
                ) { on ->
                    setSiteShieldField(host, (site ?: SiteShield()).copy(blocking = on))
                }
            )
            body.addView(
                GloamUi.switchRow(
                    this, "Hide ad elements here",
                    if (site?.cosmetic != null) "Site override" else "Follows the global Shields setting",
                    site?.cosmetic ?: true, privateWindow
                ) { on ->
                    setSiteShieldField(host, (site ?: SiteShield()).copy(cosmetic = on))
                }
            )
            if (stats.hasSiteOverride) {
                body.addView(
                    GloamUi.outlineButton(this, "Reset this site to the global setting", privateWindow) {
                        featureStore.setSiteShield(host, null)
                        Shield.updateSiteShields(featureStore.siteShields())
                        closeSheet()
                        toast("Site Shields reset")
                    }
                )
            }
            body.addView(sheetSection("Global"))
            body.addView(
                GloamUi.switchRow(
                    this, getString(R.string.settings_shields),
                    getString(R.string.settings_shields_desc),
                    prefs.shieldsEnabled, privateWindow
                ) {
                    prefs.shieldsEnabled = it
                    Shield.updateEnabled(it)
                }
            )
        }
    }

    private fun setSiteShieldField(host: String, config: SiteShield?) {
        featureStore.setSiteShield(host, config)
        Shield.updateSiteShields(featureStore.siteShields())
        // Reload the page so the new per-site setting takes effect at once.
        activeTab()?.webView?.reload()
    }

    /** Element picker: tap an element to hide it and store a custom filter. */
    private fun startZapper(web: WebView, host: String) {
        if (host.isBlank()) {
            toast("Open a site first")
            return
        }
        runCatching {
            web.removeJavascriptInterface("__GloamZapper")
            web.addJavascriptInterface(object {
                @JavascriptInterface
                fun pick(selector: String?) {
                    runOnUiThread {
                        runCatching { web.removeJavascriptInterface("__GloamZapper") }
                        val rule = CustomRulesCodec.zapperRule(host, selector.orEmpty())
                        if (rule == null) {
                            toast("Could not save that element")
                            return@runOnUiThread
                        }
                        featureStore.addCustomRule(rule)
                        Shield.updateCustomRules(featureStore.customRules())
                        toast("Element hidden — filter saved for $host")
                    }
                }

                @JavascriptInterface
                fun cancel() {
                    runCatching { web.removeJavascriptInterface("__GloamZapper") }
                }
            }, "__GloamZapper")
        }
        runCatching { web.evaluateJavascript(FeatureWeb.ZAPPER_JS, null) }
        toast("Tap an element to hide it on this site")
    }

    /** Custom filters: add/remove lines, import a file, export uBlock text. */
    private fun showCustomRules() {
        openPanelTab(getString(R.string.shields_custom_rules), "gloam://rules") {
            val (scroll, body) = panelScroll()
            val rules = featureStore.customRules()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(
                panelHeader(
                    getString(R.string.shields_custom_rules),
                    if (rules.isEmpty()) null else pluralRows(rules.size, "custom filter")
                )
            )
            body.addView(
                sheetNote(
                    "Element-hiding lines (example.com##.ad) and network rules " +
                        "(||tracker.com^). Gloam's zapper writes these for you; " +
                        "exports are uBlock Origin compatible.",
                    R.drawable.ic_shield
                )
            )
            val (_, field) = GloamUi.labeledField(
                this, "Add a filter line", "example.com##.ad-class  ·  ||tracker.com^",
                "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
                privateWindow, mono = true
            )
            body.addView(field.parent as View)
            body.addView(
                GloamUi.primaryButton(this, getString(R.string.save), privateWindow) {
                    val rule = featureStore.addCustomRule(field.text.toString())
                    if (rule == null) {
                        toast("That filter line was not recognised")
                    } else {
                        field.setText("")
                        Shield.updateCustomRules(featureStore.customRules())
                        toast("Filter saved — open tabs pick it up after a reload")
                    }
                    refreshActivePanel()
                }
            )
            if (rules.isEmpty()) {
                body.addView(
                    emptyState(this, R.drawable.ic_shield, "No custom filters yet.")
                )
            } else {
                for (rule in rules) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_shield, rule, null,
                            accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            onTrailingClick = {
                                featureStore.removeCustomRule(rule)
                                Shield.updateCustomRules(featureStore.customRules())
                                refreshActivePanel()
                            }
                        ) { }
                    )
                }
            }
            body.addView(
                GloamUi.rowCard(
                    this, R.drawable.ic_import, "Import filters from a file…",
                    "One filter per line; comments and invalid lines are skipped.",
                    accentHex = accent, chevron = true
                ) { pickRulesFile() }
            )
            body.addView(
                GloamUi.rowCard(
                    this, R.drawable.ic_external, "Export as uBlock-style text…",
                    "Saves every custom filter as a .txt list.",
                    accentHex = accent, chevron = true
                ) { exportRulesFile() }
            )
            scroll
        }
    }

    private fun pickRulesFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, REQUEST_IMPORT_RULES) }
            .onFailure { toast("No file picker is available.") }
    }

    private fun exportRulesFile() {
        val rules = featureStore.customRules()
        if (rules.isEmpty()) {
            toast("There are no custom filters to export yet")
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "gloam-filters.txt")
        }
        runCatching { startActivityForResult(intent, REQUEST_EXPORT_RULES) }
            .onFailure { toast("No file picker is available.") }
    }

    private fun importCustomRules(uri: Uri) {
        val added = runCatching {
            var count = 0
            contentResolver.openInputStream(uri)?.bufferedReader()?.useLines { lines ->
                for (line in lines) {
                    if (featureStore.addCustomRule(line) != null) count++
                }
            }
            count
        }.getOrDefault(0)
        Shield.updateCustomRules(featureStore.customRules())
        toast(if (added > 0) "Imported $added custom filters" else "No new filters in that file")
        refreshActivePanel()
    }

    private fun exportCustomRules(uri: Uri) {
        val text = CustomRulesCodec.exportText(featureStore.customRules())
        val ok = runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            true
        }.getOrDefault(false)
        toast(if (ok) "Filters exported" else "Could not write that file")
    }

    // ------------------------------------------------------------ reading list

    private fun showReadingList() {
        openPanelTab(getString(R.string.reading_list), "gloam://reading") {
            val (scroll, body) = panelScroll()
            val items = featureStore.readingList()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.SIGNAL
            body.addView(
                panelHeader(
                    getString(R.string.reading_list),
                    if (items.isEmpty()) null else pluralRows(items.size, "saved article")
                )
            )
            if (items.isEmpty()) {
                body.addView(
                    emptyState(this, R.drawable.ic_reader, getString(R.string.reading_empty))
                )
            } else {
                for (item in items) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_reader, item.title,
                            listOf(
                                ShieldDisplay.hostOf(item.url),
                                "${item.wordCount} words",
                                timeAgo(item.savedAt / 1000)
                            ).joinToString(" · "),
                            accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            onTrailingClick = {
                                featureStore.removeReading(item.id)
                                refreshActivePanel()
                            }
                        ) { openReadingItem(item) }
                    )
                }
            }
            body.addView(sheetNote(getString(R.string.reading_note), R.drawable.ic_reader))
            scroll
        }
    }

    /** Renders a saved article offline in its own panel tab. */
    private fun openReadingItem(item: ReadingItem) {
        openPanelTab(
            item.title.ifBlank { ShieldDisplay.hostOf(item.url) },
            "gloam://reading/${item.id}"
        ) {
            val web = WebView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(if (privateWindow) PRIVATE_BG else NORMAL_BG)
                settings.javaScriptEnabled = false
                loadDataWithBaseURL(
                    HomePage.BASE_URL + "reading/",
                    ReaderPage.html(item, featureStore.readerConfig),
                    "text/html", "utf-8", null
                )
            }
            web
        }
    }

    // -------------------------------------------------------------- workspaces

    private fun showWorkspaces() {
        openPanelTab(getString(R.string.workspaces), "gloam://workspaces") {
            val (scroll, body) = panelScroll()
            val items = featureStore.workspaces()
            val preset = featureStore.workspacePresetId
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.WARNING
            body.addView(panelHeader(getString(R.string.workspaces), getString(R.string.workspaces_sub)))
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_workspaces, getString(R.string.workspaces_empty)))
            } else {
                for (ws in items) {
                    val subtitle = buildString {
                        append(pluralRows(ws.tabs.size, "tab"))
                        if (ws.id == preset) append(" · start preset")
                    }
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_workspaces, ws.name, subtitle,
                            accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            onTrailingClick = {
                                featureStore.removeWorkspace(ws.id)
                                refreshActivePanel()
                            }
                        ) {
                            openWorkspace(ws)
                            // Offer to make it the start preset right away.
                            setWorkspacePresetSheet(ws)
                        }
                    )
                }
            }
            body.addView(
                GloamUi.primaryButton(this, getString(R.string.workspaces_save_current), privateWindow) {
                    saveWorkspaceSheet()
                }
            )
            body.addView(sheetNote(getString(R.string.workspaces_note), R.drawable.ic_workspaces))
            scroll
        }
    }

    private fun saveWorkspaceSheet() {
        val (_, field) = GloamUi.labeledField(
            this, "Workspace name", "Studio · Thesis · Client work",
            "", InputType.TYPE_CLASS_TEXT, privateWindow
        )
        openSheet(
            title = getString(R.string.workspaces_save_current),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.save), privateWindow) {
                        val name = field.text.toString().trim()
                        if (name.isEmpty()) {
                            toast("Name the workspace first")
                            return@primaryButton
                        }
                        val webTabs = tabs.filter {
                            !it.isPanel && it.webView != null &&
                                it.url.startsWith("http", ignoreCase = true)
                        }
                        if (webTabs.isEmpty()) {
                            toast("Open a few pages first")
                            return@primaryButton
                        }
                        val now = System.currentTimeMillis()
                        val ws = featureStore.saveWorkspace(
                            Workspace(
                                "", name,
                                webTabs.map {
                                    WorkspaceTab(it.url, it.title.ifBlank { Shield.hostOf(it.url) })
                                },
                                now, now
                            )
                        )
                        closeSheet()
                        toast("Workspace “${ws.name}” saved with ${ws.tabs.size} tabs")
                        refreshActivePanel()
                    }
                )
            }
        ) { body ->
            body.addView(field.parent as View)
            body.addView(
                sheetNote(
                    "Saves the open web tabs (titles + links). Panels and the home " +
                        "screen are not part of a workspace.",
                    R.drawable.ic_info
                )
            )
        }
    }

    private fun setWorkspacePresetSheet(ws: Workspace) {
        openSheet(
            title = ws.name,
            subtitle = "Use as start preset?"
        ) { body ->
            body.addView(
                sheetNote(
                    "Open this workspace automatically each time Gloam starts fresh " +
                        "on this device?",
                    R.drawable.ic_workspaces
                )
            )
            body.addView(
                GloamUi.primaryButton(this, "Yes, open it on launch", privateWindow) {
                    featureStore.workspacePresetId = ws.id
                    closeSheet()
                    toast("“${ws.name}” will open on launch")
                    refreshActivePanel()
                }
            )
            body.addView(
                GloamUi.outlineButton(this, "No, just this time", privateWindow) { closeSheet() }
            )
        }
    }

    /** Opens a workspace: new tabs first, then the previous web tabs close. */
    private fun openWorkspace(ws: Workspace, announce: Boolean = true) {
        if (ws.tabs.isEmpty()) {
            if (announce) toast("That workspace has no saved tabs")
            return
        }
        val oldWebTabs = tabs.count { !it.isPanel }
        for (t in ws.tabs) addTab(target = t.url)
        var closed = 0
        var i = 0
        while (i < tabs.size && closed < oldWebTabs) {
            if (!tabs[i].isPanel) {
                closeTab(i)
                closed++
            } else {
                i++
            }
        }
        if (announce) toast("Opened workspace “${ws.name}”")
    }

    // ------------------------------------------------------------------- notes

    private fun showNotes() {
        openPanelTab(getString(R.string.notes), "gloam://notes") {
            val (scroll, body) = panelScroll()
            val items = featureStore.notes()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.VIOLET
            body.addView(panelHeader(getString(R.string.notes), getString(R.string.notes_sub)))
            val (_, field) = GloamUi.labeledField(
                this, "New note", "Quick thought, link, address…",
                "", InputType.TYPE_CLASS_TEXT, privateWindow
            )
            body.addView(field.parent as View)
            body.addView(
                GloamUi.primaryButton(this, getString(R.string.notes_add), privateWindow) {
                    val text = field.text.toString()
                    if (NoteItem.cleanText(text).isEmpty()) {
                        toast("Write something first")
                    } else {
                        featureStore.addNote(text, activeTab()?.url.orEmpty())
                        field.setText("")
                        toast("Note saved")
                    }
                    refreshActivePanel()
                }
            )
            if (items.isEmpty()) {
                body.addView(emptyState(this, R.drawable.ic_notes, getString(R.string.notes_empty)))
            } else {
                for (n in items) {
                    val subtitle = listOf(
                        ShieldDisplay.hostOf(n.url).ifBlank { "Note" },
                        timeAgo(n.updatedAt / 1000)
                    ).joinToString(" · ")
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_notes, n.text, subtitle,
                            accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            onTrailingClick = {
                                featureStore.deleteNote(n.id)
                                refreshActivePanel()
                            }
                        ) {
                            if (n.url.isNotBlank()) {
                                addTab(target = n.url)
                            } else {
                                editNoteSheet(n)
                            }
                        }
                    )
                }
            }
            body.addView(sheetNote(getString(R.string.notes_sync_note), R.drawable.ic_sync))
            scroll
        }
    }

    private fun editNoteSheet(note: NoteItem) {
        val (_, field) = GloamUi.labeledField(
            this, "Edit note", "", note.text,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, privateWindow
        )
        field.isSingleLine = false
        field.minLines = 3
        openSheet(
            title = "Edit note",
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.save), privateWindow) {
                        val text = field.text.toString()
                        if (NoteItem.cleanText(text).isEmpty()) {
                            toast("A note needs some text")
                        } else if (featureStore.updateNote(note.id, text, note.url) != null) {
                            closeSheet()
                            toast("Note updated")
                        }
                        refreshActivePanel()
                    }
                )
            }
        ) { body ->
            body.addView(field.parent as View)
        }
    }

    // --------------------------------------------------------- site permissions

    private fun showSitePermissions() {
        openPanelTab(getString(R.string.site_permissions), "gloam://permissions") {
            val (scroll, body) = panelScroll()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(
                panelHeader(
                    getString(R.string.site_permissions),
                    getString(R.string.site_permissions_sub)
                )
            )
            val tab = activeTab()
            val current = tab?.takeIf {
                !it.isPanel && !it.isHome && it.url.startsWith("http", true)
            }
            val host = current?.let { Shield.hostOf(it.url) }.orEmpty()
            if (host.isNotBlank() && current != null) {
                body.addView(sheetSection("This site"))
                body.addView(permissionEditor(host, featureStore.permissionsFor(host, current.private)))
            } else {
                body.addView(sheetNote("Open a page to manage its permissions.", R.drawable.ic_info))
            }
            val overrides = featureStore.sitePermissions()
            if (overrides.isNotEmpty()) {
                body.addView(sheetSection("Saved sites"))
                for ((savedHost, perms) in overrides) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_settings, savedHost,
                            permissionSummary(perms), accentHex = accent,
                            trailingIconRes = R.drawable.ic_trash,
                            onTrailingClick = {
                                featureStore.clearSitePermissions(savedHost)
                                refreshActivePanel()
                            }
                        ) { sitePermissionSheet(savedHost, perms) }
                    )
                }
            }
            body.addView(sheetSection("Private defaults"))
            body.addView(
                sheetNote(
                    "Private tabs start from these stricter defaults unless a site " +
                        "has its own override.",
                    R.drawable.ic_lock
                )
            )
            body.addView(permissionEditor(PRIVATE_PERM_KEY, featureStore.privateDefaults))
            scroll
        }
    }

    private fun sitePermissionSheet(host: String, perms: SitePermissions) {
        openSheet(title = host, subtitle = permissionSummary(perms)) { body ->
            body.addView(permissionEditor(host, perms))
            body.addView(
                GloamUi.outlineButton(this, "Reset this site to defaults", privateWindow) {
                    featureStore.clearSitePermissions(host)
                    closeSheet()
                    toast("Permissions reset for $host")
                    refreshActivePanel()
                }
            )
        }
    }

    /**
     * Six per-site switches. [host] `__private__` edits the private defaults;
     * any other host stores an override and applies live where possible.
     */
    private fun permissionEditor(host: String, perms: SitePermissions): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        fun add(title: String, desc: String, value: Boolean, apply: (Boolean) -> Unit) {
            col.addView(
                GloamUi.switchRow(this, title, desc, value, privateWindow) { apply(it) }
            )
        }
        fun save(next: SitePermissions) {
            if (host == PRIVATE_PERM_KEY) {
                featureStore.privateDefaults = next
            } else {
                featureStore.setSitePermissions(host, next)
                val tab = activeTab()
                val web = tab?.webView
                if (web != null && Shield.hostOf(tab.url).equals(host, ignoreCase = true)) {
                    applySitePermissions(web, tab.url, tab.private)
                }
            }
        }
        add("JavaScript", "Run the site's scripts", perms.js) { save(perms.copy(js = it)) }
        add("Images", "Load images and media", perms.images) { save(perms.copy(images = it)) }
        add("Cookies", "Let the site store cookies", perms.cookies) { save(perms.copy(cookies = it)) }
        add("Third-party cookies", "Cross-site tracking cookies", perms.thirdPartyCookies) {
            save(perms.copy(thirdPartyCookies = it))
        }
        add("Pop-ups", "Allow new windows from this site", perms.popups) {
            save(perms.copy(popups = it))
        }
        add("Location", "Ask before sharing your location", perms.location) {
            save(perms.copy(location = it))
        }
        return col
    }

    private fun permissionSummary(p: SitePermissions): String {
        val parts = ArrayList<String>()
        parts.add(if (p.js) "JS on" else "JS off")
        parts.add(if (p.images) "images on" else "images off")
        parts.add(if (p.cookies) "cookies on" else "cookies off")
        if (!p.thirdPartyCookies) parts.add("3rd-party off")
        if (p.popups) parts.add("pop-ups on")
        if (p.location) parts.add("location on")
        return parts.joinToString(" · ")
    }

    // ----------------------------------------------------------- media sniffer

    private fun showMediaSheet() {
        val tab = activeTab()
        val web = tab?.webView
        if (web == null || tab.url.isBlank() || isHomeUrl(tab.url)) {
            toast(getString(R.string.open_a_page_first))
            return
        }
        toast("Scanning page for media…")
        runCatching {
            web.evaluateJavascript("JSON.parse(" + FeatureWeb.MEDIA_JS + ")", { result ->
                val items = ArrayList<JSONObject>()
                runCatching {
                    val arr = JSONArray(result ?: "[]")
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
                }
                if (items.isEmpty()) {
                    openSheet(title = getString(R.string.media_title)) { body ->
                        body.addView(sheetNote(getString(R.string.media_none), R.drawable.ic_info))
                    }
                    return@evaluateJavascript
                }
                val isPrivate = tab.private
                openSheet(
                    title = getString(R.string.media_title),
                    subtitle = pluralRows(items.size, "item found")
                ) { body ->
                    for (item in items.take(30)) {
                        val url = item.optString("url")
                        val kind = item.optString("kind").ifBlank { "media" }
                        val name = url.substringAfterLast('/').substringBefore('?')
                            .ifBlank { Shield.hostOf(url) }
                        body.addView(
                            GloamUi.listRow(
                                this, R.drawable.ic_download, name.take(60),
                                "$kind · ${Shield.hostOf(url)}",
                                accentHex = if (isPrivate) GloamUi.PRIVATE else GloamUi.BLUEPRINT
                            ) { mediaActionSheet(url, name, isPrivate) }
                        )
                    }
                }
            })
        }.onFailure { toast("Could not scan this page") }
    }

    private fun mediaActionSheet(url: String, name: String, isPrivate: Boolean) {
        val accent = if (isPrivate) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        openSheet(title = name.take(48), subtitle = url) { body ->
            if (!isPrivate) {
                body.addView(
                    GloamUi.rowCard(
                        this, R.drawable.ic_download, "Download with Gloam",
                        "Pause, resume and sort into folders.",
                        accentHex = accent, chevron = true
                    ) {
                        closeSheet()
                        val proceed: () -> Unit = {
                            val task = downloads.enqueue(url, null, null, null, featureStore.downloadAutoSort)
                            if (task == null) {
                                toast("That link can't be downloaded directly")
                            } else {
                                toast("Downloading ${task.fileName}")
                            }
                        }
                        // Download Guard: media is usually safe, but the same
                        // local type check protects unusual sniffer results.
                        val name = DownloadNaming.fileNameFrom(url)
                        if (DownloadNaming.riskFor(name) == "dangerous") {
                            confirmRiskyDownload(name, DownloadNaming.isDoubleExtension(name), proceed)
                        } else {
                            proceed()
                        }
                    }
                )
            }
            body.addView(
                GloamUi.rowCard(
                    this, R.drawable.ic_external, "Open in a new tab", null,
                    accentHex = accent, chevron = true
                ) {
                    closeSheet()
                    addTab(target = url, private = isPrivate)
                }
            )
            if (isPrivate) {
                body.addView(
                    sheetNote(
                        "Private media opens in a new private tab and is never " +
                            "added to the download list.",
                        R.drawable.ic_lock
                    )
                )
            }
        }
    }

    // ------------------------------------------------------- home customization

    private fun showHomeCustomize() {
        openPanelTab(getString(R.string.home_customize), "gloam://home") {
            val (scroll, body) = panelScroll()
            val cfg = featureStore.homeConfig
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(
                panelHeader(
                    getString(R.string.home_customize),
                    getString(R.string.home_customize_sub)
                )
            )
            body.addView(sheetSection("Widgets — reorder, show or hide"))
            for ((index, id) in cfg.widgets.withIndex()) {
                body.addView(widgetRow(id, index, cfg))
            }
            body.addView(sheetSection("Quick actions on the home screen"))
            for (id in HomeConfig.ALL_ACTIONS) {
                val checked = id in cfg.actions
                body.addView(
                    GloamUi.switchRow(
                        this, HomeConfig.ACTION_LABELS[id] ?: id, null,
                        checked, privateWindow
                    ) { on ->
                        val next = cfg.actions.toMutableList()
                        if (on) {
                            if (id !in next) next.add(id)
                        } else {
                            next.remove(id)
                        }
                        featureStore.homeConfig = cfg.copy(actions = next)
                    }
                )
            }
            body.addView(sheetSection("Sun & blue-hour strip"))
            val city = SunCalc.CITIES.getOrElse(cfg.cityIndex) { SunCalc.CITIES[0] }
            body.addView(
                GloamUi.rowCard(
                    this, R.drawable.ic_home, city.name,
                    "Offline sunrise, sunset and blue-hour times — no network.",
                    accentHex = accent, chevron = true
                ) { citySheet(cfg) }
            )
            scroll
        }
    }

    private fun widgetRow(id: String, index: Int, cfg: HomeConfig): View {
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        val hidden = id in cfg.hidden
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.gloam_row)
            setPadding(dp(12), dp(10), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            alpha = if (hidden) 0.55f else 1f
        }
        row.addView(GloamUi.iconBubble(this, R.drawable.ic_home, accent, 40, 19, 14).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
        })
        row.addView(
            GloamUi.text(
                this, HomeConfig.WIDGET_LABELS[id] ?: id, 13.5f, GloamUi.TEXT,
                GloamUi.BODY_FAMILY, 600, 2
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        row.addView(smallButton("↑", GloamUi.TEXT_SECONDARY) {
            if (index == 0) return@smallButton
            val next = cfg.widgets.toMutableList()
            java.util.Collections.swap(next, index, index - 1)
            featureStore.homeConfig = cfg.copy(widgets = next)
            refreshActivePanel()
        })
        row.addView(smallButton("↓", GloamUi.TEXT_SECONDARY) {
            if (index == cfg.widgets.lastIndex) return@smallButton
            val next = cfg.widgets.toMutableList()
            java.util.Collections.swap(next, index, index + 1)
            featureStore.homeConfig = cfg.copy(widgets = next)
            refreshActivePanel()
        })
        row.addView(
            smallButton(if (hidden) "Show" else "Hide", if (hidden) GloamUi.SIGNAL else GloamUi.WARNING) {
                val hiddenSet = cfg.hidden.toMutableSet()
                if (hidden) hiddenSet.remove(id) else hiddenSet.add(id)
                featureStore.homeConfig = cfg.copy(hidden = hiddenSet)
                refreshActivePanel()
            }
        )
        return row
    }

    private fun citySheet(cfg: HomeConfig) {
        openSheet(
            title = "Sun & blue-hour city",
            subtitle = "Times are computed offline from latitude and longitude"
        ) { body ->
            for ((index, city) in SunCalc.CITIES.withIndex()) {
                body.addView(
                    radioRow(
                        city.name, index == cfg.cityIndex
                    ) {
                        featureStore.homeConfig = cfg.copy(cityIndex = index)
                        closeSheet()
                        toast("Sun strip now shows ${city.name}")
                        refreshActivePanel()
                    }
                )
            }
        }
    }

    /** Selected/unselected row used by settings and pickers. */
    private fun radioRow(name: String, selected: Boolean, onClick: () -> Unit): View {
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
            setOnClickListener { onClick() }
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
        return row
    }

    // ------------------------------------------------------- toolbar & bangs

    private fun showToolbarEditor() {
        val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
        openSheet(
            title = getString(R.string.toolbar_title),
            subtitle = getString(R.string.toolbar_sub)
        ) { body ->
            val actions = featureStore.toolbarActions
            for (i in 0 until 4) {
                val id = actions.getOrNull(i) ?: ToolbarActions.DEFAULT[i]
                body.addView(
                    GloamUi.rowCard(
                        this, toolbarIcon(id),
                        "Button ${i + 1} · ${ToolbarActions.LABELS[id] ?: id}",
                        accentHex = accent, chevron = true
                    ) {
                        closeSheet()
                        pickToolbarSlot(i)
                    }
                )
            }
        }
    }

    private fun pickToolbarSlot(slot: Int) {
        openSheet(title = "Button ${slot + 1} action") { body ->
            val current = featureStore.toolbarActions.getOrNull(slot)
                ?: ToolbarActions.DEFAULT[slot]
            for (id in ToolbarActions.ALL) {
                body.addView(
                    radioRow(ToolbarActions.LABELS[id] ?: id, id == current) {
                        val next = featureStore.toolbarActions.toMutableList()
                        while (next.size <= slot) next.add(ToolbarActions.DEFAULT[next.size])
                        next[slot] = id
                        featureStore.toolbarActions = next
                        applyToolbarConfig()
                        closeSheet()
                        toast("Toolbar updated")
                    }
                )
            }
        }
    }

    private fun showBangsEditor() {
        openPanelTab(getString(R.string.bangs_title), "gloam://bangs") {
            val (scroll, body) = panelScroll()
            val accent = if (privateWindow) GloamUi.PRIVATE else GloamUi.BLUEPRINT
            body.addView(panelHeader(getString(R.string.bangs_title), getString(R.string.bangs_sub)))
            body.addView(sheetSection("Built-in"))
            for (b in Bangs.BUILT_IN) body.addView(bangRow(b, false, accent))
            val customs = featureStore.customBangs()
            body.addView(sheetSection("Custom"))
            if (customs.isEmpty()) {
                body.addView(
                    sheetNote(
                        "Add your own bangs — then type !keyword query in the " +
                            "address bar or the home search box.",
                        R.drawable.ic_info
                    )
                )
            }
            for (b in customs) body.addView(bangRow(b, true, accent))
            body.addView(
                GloamUi.primaryButton(this, getString(R.string.bangs_add), privateWindow) {
                    addBangSheet()
                }
            )
            scroll
        }
    }

    private fun bangRow(b: Bang, custom: Boolean, accent: String): View =
        GloamUi.listRow(
            this, R.drawable.ic_search, "!${b.keyword} · ${b.label}", b.search,
            accentHex = accent,
            trailingIconRes = if (custom) R.drawable.ic_trash else null,
            onTrailingClick = if (custom) ({
                featureStore.removeCustomBang(b.keyword)
                refreshActivePanel()
            }) else null,
            onRowClick = { }
        )

    private fun addBangSheet() {
        val (_, kwField) = GloamUi.labeledField(
            this, "Keyword", "archdaily (typed as !archdaily)",
            "", InputType.TYPE_CLASS_TEXT, privateWindow
        )
        val (_, labelField) = GloamUi.labeledField(
            this, "Label", "ArchDaily search",
            "", InputType.TYPE_CLASS_TEXT, privateWindow
        )
        val (_, searchField) = GloamUi.labeledField(
            this, "Search URL", "https://example.com/search?q={q}",
            "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            privateWindow, mono = true
        )
        openSheet(
            title = getString(R.string.bangs_add),
            footer = { footer ->
                footer.addView(
                    GloamUi.primaryButton(this, getString(R.string.save), privateWindow) {
                        val bang = featureStore.addCustomBang(
                            kwField.text.toString(),
                            labelField.text.toString(),
                            searchField.text.toString()
                        )
                        if (bang == null) {
                            toast("Use !keyword and a search URL containing {q} or %s")
                        } else {
                            closeSheet()
                            toast("!${bang.keyword} added")
                            refreshActivePanel()
                        }
                    }
                )
            }
        ) { body ->
            body.addView(kwField.parent as View)
            body.addView(labelField.parent as View)
            body.addView(searchField.parent as View)
            body.addView(
                sheetNote(
                    "Use {q} (or %s) where the query goes. Gloam resolves " +
                        "!keyword query from the address bar and home search.",
                    R.drawable.ic_info
                )
            )
        }
    }

    // ---------------------------------------------------- private session history

    private fun showPrivateHistory() {
        openPanelTab(
            getString(R.string.session_history), "gloam://session"
        ) {
            val (scroll, body) = panelScroll()
            body.addView(
                panelHeader(
                    getString(R.string.session_history),
                    getString(R.string.session_history_sub)
                )
            )
            if (sessionHistory.isEmpty()) {
                body.addView(
                    emptyState(this, R.drawable.ic_history, "Nothing visited in this session yet.")
                )
            } else {
                for ((url, title) in sessionHistory.asReversed()) {
                    body.addView(
                        GloamUi.listRow(
                            this, R.drawable.ic_history,
                            title.ifBlank { Shield.hostOf(url) }, Shield.hostOf(url),
                            accentHex = GloamUi.PRIVATE
                        ) { addTab(target = url, private = true) }
                    )
                }
                body.addView(
                    GloamUi.dangerButton(this, "Clear session history") {
                        sessionHistory.clear()
                        refreshActivePanel()
                    }
                )
            }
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
        // Keep only the package being downloaded now: stale installers and
        // partial files from earlier attempts never pile up in app storage.
        UpdateCleanup.clearDownloads(this)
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

    /** True when Gloam may hand an APK to the system package installer. */
    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun installApk(file: File) {
        pendingInstallFile = file
        if (!canInstallPackages()) {
            awaitingInstallPermission = true
            toast(getString(R.string.update_allow_install))
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }.onFailure {
                awaitingInstallPermission = false
                toast("Could not open the installer settings.")
            }
            return
        }
        launchUpdateInstaller(file)
    }

    private fun launchUpdateInstaller(file: File) {
        // Remember which version opened the installer. Once the system has
        // installed the new version, the MY_PACKAGE_REPLACED receiver (or the
        // next app start) deletes this APK automatically.
        UpdateCleanup.markPendingInstall(this, versionNameValue, file)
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

    companion object {
        private const val REQUEST_IMPORT_FILE = 4101
        private const val REQUEST_LOCATION = 4102
        private const val REQUEST_IMPORT_RULES = 4103
        private const val REQUEST_EXPORT_RULES = 4104

        /** Sentinel host key used by the private-defaults permission editor. */
        private const val PRIVATE_PERM_KEY = "__private__"
        private val NORMAL_BG = Color.parseColor(GloamUi.BG)
        private val PRIVATE_BG = Color.parseColor(GloamUi.PRIVATE_BG)
        private val PRIVATE_SURFACE = Color.parseColor(GloamUi.PRIVATE_SURFACE)
    }
}
