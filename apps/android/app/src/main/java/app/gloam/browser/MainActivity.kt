package app.gloam.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Gloam for Android — the quiet browser. Built for architecture.
 *
 * A dependency-free WebView browser with a Blue Hour chrome, tab strip,
 * omnibox, interim shield (tracker blocking + URL cleaning), local bookmarks
 * and history, private tabs, and one-time-pairing local-network sync to Gloam
 * on Windows.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var store: BrowserStore

    private lateinit var content: FrameLayout
    private lateinit var omnibox: EditText
    private lateinit var tabStrip: LinearLayout
    private lateinit var tabCount: Button
    private lateinit var progress: ProgressBar
    private lateinit var privateBanner: TextView
    private lateinit var btnBack: Button
    private lateinit var btnForward: Button
    private lateinit var btnReload: Button

    private data class Tab(
        val id: Int,
        val view: WebView,
        var url: String = "",
        var title: String = "",
        val private: Boolean = false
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

        content = findViewById(R.id.content)
        omnibox = findViewById(R.id.omnibox)
        tabStrip = findViewById(R.id.tab_strip)
        tabCount = findViewById(R.id.btn_tabs)
        progress = findViewById(R.id.progress)
        privateBanner = findViewById(R.id.private_banner)
        btnBack = findViewById(R.id.btn_back)
        btnForward = findViewById(R.id.btn_forward)
        btnReload = findViewById(R.id.btn_reload)

        btnBack.setOnClickListener { activeTab()?.view?.goBack() }
        btnForward.setOnClickListener { activeTab()?.view?.goForward() }
        btnReload.setOnClickListener { activeTab()?.view?.reload() }
        tabCount.setOnClickListener { showTabsOverview() }
        findViewById<Button>(R.id.btn_menu).setOnClickListener { showMenu() }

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
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                btnBack.isEnabled = activeTab()?.view?.canGoBack() == true
                btnForward.isEnabled = activeTab()?.view?.canGoForward() == true
            }
        })

        val intentUrl = intent?.data?.toString()
        if (tabs.isEmpty()) {
            addTab(startUrl = intentUrl)
        }
        if (!intentUrl.isNullOrBlank()) loadInActiveTab(intentUrl)

        maybeCheckForUpdates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = intent.data?.toString()
        if (!url.isNullOrBlank()) {
            addTab(startUrl = url)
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

    override fun onBackPressed() {
        val tab = activeTab()
        if (tab != null && tab.view.canGoBack()) {
            tab.view.goBack()
            return
        }
        if (tabs.size > 1) {
            closeTab(activeIndex)
        } else {
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------- tabs

    private fun activeTab(): Tab? = tabs.getOrNull(activeIndex)

    private fun startUrl(): String {
        val home = prefs.homePage
        return if (home.isNotBlank()) home else "https://www.google.com"
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun addTab(url: String? = null, startUrl: String? = null, private: Boolean = false) {
        val web = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#070A0F"))
            webViewClient = makeClient()
            webChromeClient = WebChromeClient()
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                setSupportZoom(false)
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                if (private) {
                    // Private tabs keep no on-disk cache and no form data.
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                userAgentString = userAgentString?.replace("Chrome/", "Gloam/1.1 Chrome/")
            }
        }
        val tab = Tab(nextTabId++, web, private = private)
        tabs.add(tab)
        showTab(tabs.lastIndex)
        renderTabStrip()
        val target = url ?: startUrl
        loadInActiveTab(target ?: startUrl())
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        content.removeView(tab.view)
        tab.view.stopLoading()
        tab.view.destroy()
        if (tabs.isEmpty()) {
            addTab()
            return
        }
        activeIndex = index.coerceIn(0, tabs.lastIndex)
        showTab(activeIndex)
        renderTabStrip()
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
        btnBack.isEnabled = tab.view.canGoBack()
        btnForward.isEnabled = tab.view.canGoForward()
        updatePrivateBanner()
    }

    private fun updatePrivateBanner() {
        val isPrivate = activeTab()?.private == true
        privateBanner.visibility = if (isPrivate) View.VISIBLE else View.GONE
    }

    private fun renderTabStrip() {
        tabStrip.removeAllViews()
        val dp = resources.displayMetrics.density
        for ((index, tab) in tabs.withIndex()) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.gloam_tab)
                isSelected = index == activeIndex
                val padH = (10 * dp).toInt()
                setPadding(padH, 0, padH / 2, 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (32 * dp).toInt()
                ).apply { marginEnd = (6 * dp).toInt() }

                addView(TextView(this@MainActivity).apply {
                    text = if (tab.private) "🔒 " + tabLabel(tab) else tabLabel(tab)
                    setTextColor(if (index == activeIndex)
                        Color.parseColor("#E8EDF3") else Color.parseColor("#A9B6C5"))
                    textSize = 12f
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(
                        (110 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                })
                addView(Button(this@MainActivity).apply {
                    text = "✕"
                    textSize = 11f
                    minWidth = 0
                    setBackgroundColor(Color.TRANSPARENT)
                    setTextColor(Color.parseColor("#7D8A99"))
                    layoutParams = LinearLayout.LayoutParams(
                        (24 * dp).toInt(), (24 * dp).toInt()
                    )
                    setOnClickListener { closeTab(index) }
                })
            }
            chip.setOnClickListener { showTab(index) }
            tabStrip.addView(chip)
        }
        // "+" new tab chip
        tabStrip.addView(Button(this).apply {
            text = "+"
            textSize = 16f
            minWidth = 0
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#5BA8FF"))
            layoutParams = LinearLayout.LayoutParams(
                (32 * resources.displayMetrics.density).toInt(),
                (32 * resources.displayMetrics.density).toInt()
            )
            setOnClickListener { addTab() }
        })
        tabCount.text = tabs.size.toString()
    }

    private fun tabLabel(tab: Tab): String {
        val t = tab.title.trim()
        if (t.isNotEmpty()) return t
        val h = Shield.hostOf(tab.url)
        return if (h.isNotBlank()) h else getString(R.string.new_tab)
    }

    private fun displayUrl(tab: Tab): String =
        if (tab.url.startsWith("http", ignoreCase = true)) tab.url else ""

    private fun showTabsOverview() {
        val labels = tabs.mapIndexed { i, t ->
            (if (i == activeIndex) "● " else "    ") + tabLabel(t) +
                if (t.private) "  (private)" else ""
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.tabs)
            .setItems(labels) { _, which -> showTab(which) }
            .setPositiveButton(R.string.new_tab) { _, _ -> addTab() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
            tab.url = url.orEmpty()
            progress.visibility = View.VISIBLE
            if (activeTab()?.id == tab.id) omnibox.setText(displayUrl(tab))
        }

        override fun onPageFinished(view: WebView, url: String?) {
            val tab = tabForView(view) ?: return
            tab.url = url.orEmpty()
            tab.title = view.title.orEmpty()
            progress.visibility = View.GONE
            if (activeTab()?.id == tab.id) {
                omnibox.setText(displayUrl(tab))
                btnBack.isEnabled = view.canGoBack()
                btnForward.isEnabled = view.canGoForward()
            }
            if (!tab.private && url != null && url.startsWith("http", ignoreCase = true)) {
                store.recordVisit(url, view.title.orEmpty())
            }
            renderTabStrip()
        }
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
        val target = if (prefs.shieldsEnabled) Shield.cleanUrl(url) else url
        tab.url = target
        tab.view.loadUrl(target)
        if (tab.private) {
            // Private tabs never touch history; nothing to record.
        }
    }

    // ------------------------------------------------------------------- menu

    private fun showMenu() {
        val items = arrayOf(
            getString(R.string.add_bookmark),
            getString(R.string.bookmarks),
            getString(R.string.history),
            getString(R.string.sync_with_windows),
            getString(R.string.private_tab),
            getString(R.string.settings),
            getString(R.string.about)
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> bookmarkCurrent()
                    1 -> showBookmarks()
                    2 -> showHistory()
                    3 -> showSync()
                    4 -> { addTab(private = true); renderTabStrip() }
                    5 -> showSettings()
                    6 -> showAbout()
                }
            }
            .show()
    }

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
        val labels = items.map { (title, url) ->
            (title.ifBlank { Shield.hostOf(url) }) + "\n" + url
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.bookmarks)
            .setItems(labels) { _, which ->
                val (title, url) = items[which]
                addTab(url = url)
            }
            .setNeutralButton(R.string.remove_bookmark) { _, _ -> removeBookmarkDialog(items) }
            .show()
    }

    private fun removeBookmarkDialog(items: List<Pair<String, String>>) {
        val labels = items.map { it.first.ifBlank { Shield.hostOf(it.second) } }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.remove_bookmark)
            .setItems(labels) { _, which ->
                store.removeBookmark(items[which].second)
                toast("Bookmark removed")
            }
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
        val labels = items.take(200).map { (url, title, at) ->
            (title.ifBlank { Shield.hostOf(url) }) + "\n" + url + "  ·  " + timeAgo(at)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.history)
            .setItems(labels) { _, which ->
                val (url, _, _) = items[which]
                addTab(url = url)
            }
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

    // ------------------------------------------------------------------ sync

    private fun showSync() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 8)
        }
        val intro = TextView(this).apply {
            text = getString(R.string.sync_intro)
            setTextColor(Color.parseColor("#A9B6C5"))
            textSize = 13f
        }
        layout.addView(intro)

        if (prefs.isPaired) {
            val status = TextView(this).apply {
                text = getString(R.string.sync_paired, prefs.serverName.ifBlank { prefs.serverHost }) +
                    "\n" + getString(R.string.sync_last, if (prefs.lastSyncAt > 0) timeAgo(prefs.lastSyncAt) else "never")
                setTextColor(Color.parseColor("#3DDC97"))
                textSize = 13f
                setPadding(0, 24, 0, 8)
            }
            layout.addView(status)
        }

        val host = EditText(this).apply {
            hint = getString(R.string.sync_host_hint)
            setText(prefs.serverHost)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val port = EditText(this).apply {
            hint = getString(R.string.sync_port_hint)
            setText(prefs.serverPort.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        val code = EditText(this).apply {
            hint = getString(R.string.sync_code_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            isSingleLine = true
            visibility = if (prefs.isPaired) View.GONE else View.VISIBLE
        }
        layout.addView(host)
        layout.addView(port)
        layout.addView(code)

        val scroll = ScrollView(this).apply { addView(layout) }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.sync_title)
            .setView(scroll)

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
        val deviceName = android.os.Build.MODEL ?: "Android device"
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
        val deviceName = prefs.deviceName.ifBlank { android.os.Build.MODEL ?: "Android device" }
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
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 8)
        }
        val home = EditText(this).apply {
            hint = "Homepage (optional)"
            setText(prefs.homePage)
            isSingleLine = true
        }
        layout.addView(TextView(this).apply {
            text = "Homepage"
            setTextColor(Color.parseColor("#A9B6C5"))
            textSize = 12f
        })
        layout.addView(home)
        layout.addView(TextView(this).apply {
            text = "Search engine"
            setTextColor(Color.parseColor("#A9B6C5"))
            textSize = 12f
            setPadding(0, 24, 0, 4)
        })
        val engines = arrayOf("Google", "DuckDuckGo", "Brave Search", "Bing", "Startpage", "Wikipedia")
        val engineValues = arrayOf("google", "duckduckgo", "brave", "bing", "startpage", "wikipedia")
        val current = engineValues.indexOf(prefs.searchEngine).coerceAtLeast(0)
        val engineGroup = android.widget.RadioGroup(this)
        engines.forEachIndexed { i, name ->
            engineGroup.addView(android.widget.RadioButton(this).apply {
                text = name
                id = i
                isChecked = i == current
                setTextColor(Color.parseColor("#E8EDF3"))
            })
        }
        layout.addView(engineGroup)
        val shields = android.widget.Switch(this).apply {
            text = "Block ads & trackers"
            isChecked = prefs.shieldsEnabled
            setTextColor(Color.parseColor("#E8EDF3"))
            setPadding(0, 24, 0, 0)
        }
        layout.addView(shields)
        val autoUpdate = android.widget.Switch(this).apply {
            text = getString(R.string.update_settings_auto)
            isChecked = prefs.autoCheckUpdates
            setTextColor(Color.parseColor("#E8EDF3"))
            setPadding(0, 16, 0, 0)
        }
        layout.addView(autoUpdate)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.homePage = home.text.toString()
                prefs.shieldsEnabled = shields.isChecked
                prefs.autoCheckUpdates = autoUpdate.isChecked
                val sel = engineGroup.checkedRadioButtonId
                if (sel >= 0) prefs.searchEngine = engineValues[sel]
                toast("Settings saved")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
        val current = currentVersionName()
        Thread {
            val result = try {
                UpdateClient.check(current)
            } catch (_: UpdateClient.UpdateException) {
                null
            }
            runOnUiThread {
                when {
                    result == null -> if (!silent) toast("Could not check for updates right now.")
                    result.available && result.tag.isNotBlank() &&
                        result.tag != prefs.dismissedUpdateTag -> showUpdatePrompt(result)
                    !silent -> toast("Gloam is up to date.")
                }
            }
        }.start()
    }

    private fun showUpdatePrompt(info: UpdateClient.UpdateInfo) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 8)
        }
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
                setPadding(0, 20, 0, 4)
            })
            container.addView(TextView(this).apply {
                text = notes
                setTextColor(Color.parseColor("#A9B6C5"))
                textSize = 13f
            })
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.update_available)
            .setView(ScrollView(this).apply { addView(container) })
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
            ).apply { setMargins(48, 16, 48, 8) }
        }
        val label = TextView(this).apply {
            text = getString(R.string.update_downloading, 0)
            setTextColor(Color.parseColor("#A9B6C5"))
            textSize = 13f
            setPadding(48, 24, 48, 0)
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
                val file = UpdateClient.downloadApk(info.apkUrl, dest, info.apkSize, { pct ->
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
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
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
}
