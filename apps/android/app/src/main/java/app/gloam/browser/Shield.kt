package app.gloam.browser

import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gloam Shield for Android.
 *
 * Wraps the pure-Kotlin [ShieldEngine], which parses the same bundled filter
 * suite as Gloam for Windows (Gloam Base, EasyList, EasyPrivacy, uBlock Origin
 * filters + privacy filters and Peter Lowe's list). Network blocking runs in
 * `shouldInterceptRequest`; element hiding and the YouTube ad-blocking script
 * are injected at document start where the WebView supports it.
 *
 * Top-level navigations are never blocked by ordinary network rules — only
 * explicit `$document` rules, with `$document` exceptions honoured — so real
 * sites always load their content. Blocked subresources get an empty response
 * with a type-appropriate MIME type.
 *
 * Everything runs on-device: no network fetches for filter lists, no accounts,
 * no telemetry. Private tabs use the exact same request blocking and cosmetic
 * filtering as normal tabs.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object Shield {

    private const val LOCAL_HOST = "gloam.local"
    private const val BRIDGE_NAME = "__GloamShield"
    private const val AGENT_ASSET = "shield/agent.js"
    private const val YOUTUBE_ASSET = "shield/youtube.js"

    private val FILTER_ASSETS = arrayOf(
        "shield/gloam-base.txt",
        "shield/peter-lowe.txt",
        "shield/easylist.txt",
        "shield/easyprivacy.txt",
        "shield/ublock-filters.txt",
        "shield/ublock-privacy.txt"
    )

    private val YOUTUBE_ORIGINS = setOf(
        "https://youtube.com",
        "https://*.youtube.com",
        "https://youtube-nocookie.com",
        "https://*.youtube-nocookie.com"
    )

    @Volatile
    private var engine: ShieldEngine = ShieldEngine.empty()

    @Volatile
    private var engineReady = false
    private val readyLatch = CountDownLatch(1)
    private val loadStarted = AtomicBoolean(false)

    @Volatile
    private var agentScript: String? = null

    @Volatile
    private var youtubeScript: String? = null

    private val pageUrls: MutableMap<WebView, String> =
        Collections.synchronizedMap(WeakHashMap())

    /** Per-page network block counters, keyed by top-level document URL. */
    private class Counts { @Volatile var blocked: Int = 0 }
    private val counts = object : LinkedHashMap<String, Counts>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Counts>?): Boolean =
            size > 48
    }

    /** Per-site Shield overrides synced from FeatureStore. */
    @Volatile
    private var siteShields: Map<String, SiteShield> = emptyMap()

    @Volatile
    private var baseTexts: List<String>? = null
    @Volatile
    private var pendingCustomRules: List<String> = emptyList()
    private val rebuildLock = Any()

    data class PageStats(
        val host: String,
        val blocked: Int,
        val hiddenRules: Int,
        val globalEnabled: Boolean,
        val blockingEnabled: Boolean,
        val cosmeticEnabled: Boolean,
        val hasSiteOverride: Boolean
    )

    /** Number of network + cosmetic rules loaded from the bundled lists. */
    @Volatile
    var ruleCount: Int = 0
        private set

    /** Mirrors the user's Shields toggle; cosmetic blocking is skipped when off. */
    @Volatile
    var enabled: Boolean = true

    fun updateEnabled(value: Boolean) {
        enabled = value
    }

    fun updateSiteShields(value: Map<String, SiteShield>) {
        siteShields = HashMap(value)
        synchronized(counts) { counts.clear() }
    }

    private fun siteOverride(host: String): SiteShield? {
        val key = host.lowercase()
        if (key.isEmpty()) return null
        return siteShields[key]
    }

    fun isBlockingEnabledFor(host: String): Boolean {
        if (!enabled) return false
        val override = siteOverride(host)
        return override?.blocking ?: true
    }

    fun isCosmeticEnabledFor(host: String): Boolean {
        if (!enabled) return false
        val override = siteOverride(host)
        return override?.cosmetic ?: true
    }

    /** Reset the blocked counter when a new top-level document starts. */
    fun beginPage(url: String) {
        if (url.isBlank()) return
        synchronized(counts) { counts[url] = Counts() }
    }

    private fun recordBlock(pageUrl: String) {
        if (pageUrl.isBlank()) return
        synchronized(counts) { counts.getOrPut(pageUrl) { Counts() }.blocked++ }
    }

    fun statsFor(web: WebView): PageStats {
        val url = pageUrls[web].orEmpty()
        val host = hostOf(url)
        val override = siteOverride(host)
        val globalOn = enabled
        val blockingOn = globalOn && (override?.blocking ?: true)
        val cosmeticOn = globalOn && (override?.cosmetic ?: true)
        val blocked = synchronized(counts) { counts[url]?.blocked ?: 0 }
        var hidden = 0
        if (globalOn && cosmeticOn && host.isNotEmpty() && url.startsWith("http", true) &&
            url.lowercase().contains("gloam.local").not()
        ) {
            hidden = countCssRules(cosmeticCss(url, url))
        }
        return PageStats(
            host = host,
            blocked = blocked,
            hiddenRules = hidden,
            globalEnabled = globalOn,
            blockingEnabled = blockingOn,
            cosmeticEnabled = cosmeticOn,
            hasSiteOverride = override != null && !override.isEmpty
        )
    }

    private fun countCssRules(css: String): Int {
        if (css.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val at = css.indexOf("{display:none", idx)
            if (at < 0) break
            count++
            idx = at + 12
        }
        return count
    }

    /** Start loading the bundled filter lists in the background. Idempotent. */
    fun init(context: Context) {
        if (!loadStarted.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            try {
                val texts = ArrayList<String>(FILTER_ASSETS.size)
                for (path in FILTER_ASSETS) {
                    texts.add(
                        app.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    )
                }
                baseTexts = texts
                var attempts = 0
                while (attempts < 3) {
                    val rules = pendingCustomRules
                    synchronized(rebuildLock) {
                        val built = ShieldEngine.fromTexts(texts + rules)
                        engine = built
                        ruleCount = built.ruleCount
                    }
                    if (rules == pendingCustomRules) break
                    attempts++
                }
            } catch (_: Throwable) {
                // Leave the empty engine in place: request blocking fails open
                // rather than breaking page loads if an asset is missing.
                if (baseTexts == null) baseTexts = emptyList()
            } finally {
                engineReady = true
                readyLatch.countDown()
            }
        }, "gloam-shield-init").apply {
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    /**
     * Swap in user-authored filters (element-picker zappers, custom network
     * rules). Rebuilds off the main thread; existing blocking continues with
     * the previous engine until the new one is ready.
     */
    fun updateCustomRules(rules: List<String>) {
        val snapshot = rules.toList()
        if (snapshot == pendingCustomRules) return
        pendingCustomRules = snapshot
        if (!engineReady) return
        val base = baseTexts ?: return
        Thread({
            try {
                val applied = synchronized(rebuildLock) {
                    val current = pendingCustomRules
                    val built = ShieldEngine.fromTexts(base + current)
                    engine = built
                    ruleCount = built.ruleCount
                    current
                }
                // If another update arrived while building, run once more.
                if (applied != pendingCustomRules) {
                    val latest = pendingCustomRules
                    synchronized(rebuildLock) {
                        if (latest == pendingCustomRules) {
                            val built = ShieldEngine.fromTexts(base + latest)
                            engine = built
                            ruleCount = built.ruleCount
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }, "gloam-shield-custom").apply {
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    /** True once the bundled filter lists have finished loading. */
    val isReady: Boolean get() = engineReady

    private fun awaitReady(timeoutMs: Long): Boolean {
        if (engineReady) return true
        if (!loadStarted.get()) return false
        return try {
            readyLatch.await(timeoutMs, TimeUnit.MILLISECONDS) && engineReady
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    // ------------------------------------------------------------- per tab

    /**
     * Attach Shield to a fresh WebView: registers the read-only cosmetic CSS
     * bridge and, when supported, document-start scripts for cosmetic filtering
     * and YouTube ad blocking. Returns true when document-start scripts were
     * installed (so callers know whether a fallback injection is needed).
     */
    fun attach(context: Context, web: WebView): Boolean {
        init(context)
        ensureScripts(context)
        runCatching { web.addJavascriptInterface(ShieldBridge(web), BRIDGE_NAME) }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return false
        var installed = false
        val agent = agentScript
        if (!agent.isNullOrEmpty()) {
            installed = runCatching {
                WebViewCompat.addDocumentStartJavaScript(web, agent, setOf("*"))
            }.isSuccess
        }
        val youtube = youtubeScript
        if (!youtube.isNullOrEmpty()) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(web, youtube, YOUTUBE_ORIGINS)
            }
        }
        return installed
    }

    /** Remember the top-level page URL for a WebView (used by the CSS bridge). */
    fun setPageUrl(web: WebView, url: String?) {
        val value = url.orEmpty()
        if (value.isBlank()) pageUrls.remove(web) else pageUrls[web] = value
    }

    fun pageUrl(web: WebView): String = pageUrls[web].orEmpty()

    fun forget(web: WebView) {
        pageUrls.remove(web)
    }

    fun agentScript(context: Context): String {
        ensureScripts(context)
        return agentScript.orEmpty()
    }

    fun youtubeScript(context: Context): String {
        ensureScripts(context)
        return youtubeScript.orEmpty()
    }

    private fun ensureScripts(context: Context) {
        if (agentScript == null) {
            val app = context.applicationContext
            agentScript = runCatching {
                app.assets.open(AGENT_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrDefault("")
        }
        if (youtubeScript == null) {
            val app = context.applicationContext
            val raw = runCatching {
                app.assets.open(YOUTUBE_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrDefault("")
            youtubeScript = if (raw.isEmpty()) "" else
                "(function(){if(window.__GloamShield&&window.__GloamShield.enabled&&" +
                    "!window.__GloamShield.enabled())return;if(window.__gloamYtShield)return;" +
                    "window.__gloamYtShield=true;\n" + raw + "\n})();"
        }
    }

    private class ShieldBridge(private val web: WebView) {

        @JavascriptInterface
        fun enabled(): Boolean = Shield.enabled

        @JavascriptInterface
        fun css(url: String?): String = Shield.cosmeticCss(url.orEmpty(), pageUrls[web].orEmpty())

        @JavascriptInterface
        fun scriptlets(url: String?): String =
            Shield.scriptletsJson(url.orEmpty(), pageUrls[web].orEmpty())
    }

    // ------------------------------------------------------------- network

    /**
     * True when the request should be blocked. Main-frame navigations are only
     * blocked by explicit `$document` rules; subresources are matched against
     * the full bundled filter suite.
     */
    fun shouldBlock(
        url: String,
        pageUrl: String,
        isMainFrame: Boolean,
        headers: Map<String, String>?
    ): Boolean {
        if (!enabled) return false
        if (url.isBlank()) return false
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isLocalUrl(lower)) return false
        val pageHost = hostOf(if (isMainFrame) pageUrl.ifBlank { url } else pageUrl)
        if (!isBlockingEnabledFor(pageHost)) return false
        if (!awaitReady(3500)) return false
        return try {
            val blocked = engine.shouldBlockRequest(url, pageUrl, isMainFrame, headers)
            if (blocked && !isMainFrame) recordBlock(pageUrl)
            blocked
        } catch (_: Throwable) {
            false
        }
    }

    /** Build the response returned for a blocked request. */
    fun blockedResponse(url: String, isMainFrame: Boolean): WebResourceResponse {
        if (isMainFrame) {
            val host = hostOf(url).ifBlank { "this page" }
            val safeHost = host.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                "<meta name=\"color-scheme\" content=\"dark\"><title>Blocked by Gloam Shield</title>" +
                "<style>html,body{margin:0;height:100%;background:#070A0F;color:#E8EDF3;" +
                "font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif}" +
                "main{max-width:420px;margin:0 auto;padding:22vh 24px;text-align:left}" +
                ".badge{display:inline-block;padding:5px 11px;border-radius:999px;" +
                "border:1px solid #243041;background:#0F1620;color:#5BA8FF;font-size:11px;" +
                "font-weight:700;letter-spacing:.08em;text-transform:uppercase}" +
                "h1{font-size:26px;line-height:1.15;letter-spacing:-.03em;margin:16px 0 8px}" +
                "p{color:#A9B6C5;font-size:13.5px;line-height:1.6;margin:0}" +
                "code{color:#E8EDF3;font-family:ui-monospace,Menlo,Consolas,monospace}</style>" +
                "</head><body><main><span class=\"badge\">Gloam Shield</span>" +
                "<h1>This page is a known ad or tracker destination.</h1>" +
                "<p><code>$safeHost</code> is on the bundled block list. " +
                "Go back or open another address to keep browsing.</p></main></body></html>"
            return WebResourceResponse(
                "text/html", "utf-8", 200, "OK",
                mapOf(
                    "Cache-Control" to "no-store",
                    "Access-Control-Allow-Origin" to "*"
                ),
                ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
            )
        }
        val mime = when (extensionOf(url)) {
            "js", "mjs" -> "application/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "xml" -> "application/xml"
            else -> "text/plain"
        }
        return WebResourceResponse(
            mime, "utf-8", 200, "OK",
            mapOf(
                "Cache-Control" to "no-store",
                "Access-Control-Allow-Origin" to "*"
            ),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    // ------------------------------------------------------------ cosmetics

    /** Element-hiding CSS for [rawUrl] in the context of the top-level [topUrl]. */
    fun cosmeticCss(rawUrl: String, topUrl: String): String {
        if (!enabled) return ""
        if (rawUrl.isBlank()) return ""
        val lower = rawUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return ""
        if (isLocalUrl(lower)) return ""
        val topHost = hostOf(topUrl.ifBlank { rawUrl })
        if (!isCosmeticEnabledFor(topHost)) return ""
        if (!awaitReady(3000)) return ""
        return try {
            engine.cosmeticCss(rawUrl, topUrl.ifBlank { null })
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * JSON list of `{n, a}` scriptlet invocations for the given frame URL.
     * Exceptions (`#@#+js(...)`) and per-site/global cosmetic switches are
     * resolved inside [ShieldEngine].
     */
    fun scriptletsJson(rawUrl: String, topUrl: String): String {
        if (!enabled || rawUrl.isBlank()) return "[]"
        val lower = rawUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return "[]"
        if (isLocalUrl(lower)) return "[]"
        val topHost = hostOf(topUrl.ifBlank { rawUrl })
        if (!isCosmeticEnabledFor(topHost)) return "[]"
        if (!awaitReady(1800)) return "[]"
        return try {
            val calls = engine.scriptlets(rawUrl)
            if (calls.isEmpty()) return "[]"
            val arr = JSONArray()
            for (call in calls) {
                val args = JSONArray()
                for (a in call.args) args.put(a)
                arr.put(JSONObject().put("n", call.name).put("a", args))
            }
            arr.toString()
        } catch (_: Throwable) {
            "[]"
        }
    }

    // ----------------------------------------------------------------- utils

    private fun isLocalUrl(lowerUrl: String): Boolean {
        val parts = ShieldEngine.parseHttpUrl(lowerUrl) ?: return false
        return parts.host == LOCAL_HOST || parts.host.endsWith(".$LOCAL_HOST")
    }

    private fun extensionOf(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.')
        if (dot <= slash || dot >= path.length - 1) return ""
        return path.substring(dot + 1).lowercase()
    }

    /**
     * Strip tracking parameters from a URL using the same list as Gloam for
     * Windows, returning the original URL when nothing needs cleaning.
     */
    fun cleanUrl(url: String): String = try {
        engine.cleanUrlWith(url)
    } catch (_: Throwable) {
        ShieldEngine.cleanUrl(url)
    }

    /** Host of a URL, lowercased, for display. */
    fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host?.lowercase() ?: url }.getOrDefault(url)
}
