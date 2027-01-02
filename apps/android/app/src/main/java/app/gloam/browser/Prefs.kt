package app.gloam.browser

import android.content.Context

/**
 * Private key–value storage for Gloam settings and the paired-device token.
 *
 * Stored in the app's internal `SharedPreferences` (private to this app on the
 * device). The long-lived device token issued after one-time pairing lives only
 * here and is never logged, exported or shown in the UI.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class Prefs private constructor(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("gloam-prefs", Context.MODE_PRIVATE)

    var serverHost: String
        get() = sp.getString(KEY_HOST, "") ?: ""
        set(value) = sp.edit().putString(KEY_HOST, value.trim()).apply()

    var serverPort: Int
        get() = sp.getInt(KEY_PORT, DEFAULT_PORT)
        set(value) = sp.edit().putInt(KEY_PORT, value).apply()

    /** Long-lived per-device token returned by `POST /api/v1/pair`. */
    var deviceToken: String
        get() = sp.getString(KEY_TOKEN, "") ?: ""
        set(value) = sp.edit().putString(KEY_TOKEN, value.trim()).apply()

    /** Stable per-install device id sent with every sync. */
    var deviceId: String
        get() {
            val existing = sp.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val fresh = "android-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            sp.edit().putString(KEY_DEVICE_ID, fresh).apply()
            return fresh
        }
        set(value) = sp.edit().putString(KEY_DEVICE_ID, value).apply()

    var deviceName: String
        get() = sp.getString(KEY_DEVICE_NAME, "") ?: ""
        set(value) = sp.edit().putString(KEY_DEVICE_NAME, value).apply()

    var serverName: String
        get() = sp.getString(KEY_SERVER_NAME, "") ?: ""
        set(value) = sp.edit().putString(KEY_SERVER_NAME, value).apply()

    var lastSyncAt: Long
        get() = sp.getLong(KEY_LAST_SYNC, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_SYNC, value).apply()

    var lastSentBookmarks: Int
        get() = sp.getInt(KEY_LAST_SENT_BM, 0)
        set(value) = sp.edit().putInt(KEY_LAST_SENT_BM, value).apply()

    var lastSentHistory: Int
        get() = sp.getInt(KEY_LAST_SENT_H, 0)
        set(value) = sp.edit().putInt(KEY_LAST_SENT_H, value).apply()

    var lastReceivedBookmarks: Int
        get() = sp.getInt(KEY_LAST_RECV_BM, 0)
        set(value) = sp.edit().putInt(KEY_LAST_RECV_BM, value).apply()

    var lastReceivedHistory: Int
        get() = sp.getInt(KEY_LAST_RECV_H, 0)
        set(value) = sp.edit().putInt(KEY_LAST_RECV_H, value).apply()

    // ------------------------------------------------- clipboard & shares

    /** Latest clipboard text mirrored over the paired sync link (opt-in). */
    var clipboardText: String
        get() = sp.getString(KEY_CLIPBOARD_TEXT, "") ?: ""
        set(value) = sp.edit().putString(KEY_CLIPBOARD_TEXT, value.take(16_000)).apply()

    /** Epoch milliseconds when the shared clipboard text last changed. */
    var clipboardAt: Long
        get() = sp.getLong(KEY_CLIPBOARD_AT, 0L)
        set(value) = sp.edit().putLong(KEY_CLIPBOARD_AT, value).apply()

    /** Shares received from / sent to paired devices, newest first. */
    fun shares(): List<SyncClient.ShareItem> {
        val raw = sp.getString(KEY_SHARES, null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val out = ArrayList<SyncClient.ShareItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val share = SyncClient.ShareItem.fromJson(o)
                if (share.text.isNotEmpty() || share.url.isNotEmpty()) out.add(share)
            }
            out
        }.getOrDefault(emptyList())
    }

    /**
     * Record a share authored on this phone (share-sheet target, sync panel).
     * Returns the stored item, or null when there was nothing to share.
     */
    fun addShare(text: String, url: String = "", title: String = ""): SyncClient.ShareItem? {
        val cleanText = text.trim().take(SyncClient.ShareItem.MAX_TEXT)
        var cleanUrl = url.trim().take(SyncClient.ShareItem.MAX_URL)
        if (cleanUrl.isEmpty() && (cleanText.startsWith("http://") || cleanText.startsWith("https://")) && !cleanText.contains(' ')) {
            cleanUrl = cleanText
        }
        if (cleanText.isEmpty() && cleanUrl.isEmpty()) return null
        val now = System.currentTimeMillis()
        val random = (0 until 4).joinToString("") { "0123456789abcdef"[java.util.Random().nextInt(16)].toString() }
        val share = SyncClient.ShareItem(
            id = "a" + java.lang.Long.toHexString(now) + random,
            text = cleanText,
            url = cleanUrl,
            title = title.trim().take(SyncClient.ShareItem.MAX_TITLE),
            createdAt = now
        )
        mergeShares(listOf(share))
        return share
    }

    fun removeShare(id: String) {
        val next = shares().filterNot { it.id == id }
        persistShares(next)
    }

    /**
     * Merge shares pulled from Windows: additive by id, newest createdAt
     * wins, capped newest-first. Returns the number of new items.
     */
    fun mergeShares(remote: List<SyncClient.ShareItem>): Int {
        val byId = LinkedHashMap<String, SyncClient.ShareItem>()
        for (raw in shares() + remote) {
            val share = raw
            if (share.text.isEmpty() && share.url.isEmpty()) continue
            val existing = byId[share.id]
            if (existing == null || existing.createdAt <= share.createdAt) {
                byId[share.id] = share
            }
        }
        val before = shares().map { it.id }.toSet()
        val merged = byId.values.sortedByDescending { it.createdAt }.take(MAX_SHARES)
        persistShares(merged)
        return merged.count { it.id !in before }
    }

    private fun persistShares(list: List<SyncClient.ShareItem>) {
        val arr = org.json.JSONArray()
        for (share in list) arr.put(share.toJson())
        sp.edit().putString(KEY_SHARES, arr.toString()).apply()
    }

    var homePage: String
        get() = sp.getString(KEY_HOME, "") ?: ""
        set(value) = sp.edit().putString(KEY_HOME, value.trim()).apply()

    var searchEngine: String
        get() = sp.getString(KEY_SEARCH, "google") ?: "google"
        set(value) = sp.edit().putString(KEY_SEARCH, value).apply()

    var shieldsEnabled: Boolean
        get() = sp.getBoolean(KEY_SHIELDS, true)
        set(value) = sp.edit().putBoolean(KEY_SHIELDS, value).apply()

    /** Whether Gloam checks for a newer version when it starts. */
    var autoCheckUpdates: Boolean
        get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    /** Release tag the user chose to dismiss ("Later"); a newer tag re-prompts. */
    var dismissedUpdateTag: String
        get() = sp.getString(KEY_DISMISSED_UPDATE, "") ?: ""
        set(value) = sp.edit().putString(KEY_DISMISSED_UPDATE, value).apply()

    /** Algorithmically darken sites that do not offer a dark theme. */
    var forceDark: Boolean
        get() = sp.getBoolean(KEY_FORCE_DARK, false)
        set(value) = sp.edit().putBoolean(KEY_FORCE_DARK, value).apply()

    /** Per-website zoom level (1.0 = default). Stored as a small JSON map. */
    fun siteZoom(host: String): Float {
        if (host.isBlank()) return 1f
        return runCatching {
            val obj = org.json.JSONObject(sp.getString(KEY_SITE_ZOOM, "{}") ?: "{}")
            obj.optDouble(host, 1.0).toFloat()
        }.getOrDefault(1f)
    }

    fun setSiteZoom(host: String, scale: Float) {
        if (host.isBlank()) return
        runCatching {
            val obj = org.json.JSONObject(sp.getString(KEY_SITE_ZOOM, "{}") ?: "{}")
            obj.put(host, scale.toDouble().coerceIn(0.25, 5.0))
            sp.edit().putString(KEY_SITE_ZOOM, obj.toString()).apply()
        }
    }

    /** Records a download Gloam started (newest first, capped at 50). */
    fun addDownload(id: Long, title: String, url: String) {
        runCatching {
            val prev = org.json.JSONArray(sp.getString(KEY_DOWNLOADS, "[]") ?: "[]")
            val entry = org.json.JSONObject()
                .put("id", id)
                .put("title", title)
                .put("url", url)
            val next = org.json.JSONArray()
            next.put(entry)
            for (i in 0 until minOf(prev.length(), 49)) next.put(prev.get(i))
            sp.edit().putString(KEY_DOWNLOADS, next.toString()).apply()
        }
    }

    /** Downloads Gloam started, newest first, as (id, title, url). */
    fun downloads(): List<Triple<Long, String, String>> {
        val out = ArrayList<Triple<Long, String, String>>()
        runCatching {
            val arr = org.json.JSONArray(sp.getString(KEY_DOWNLOADS, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Triple(o.optLong("id"), o.optString("title"), o.optString("url")))
            }
        }
        return out
    }

    val isPaired: Boolean get() = deviceToken.length == DEVICE_TOKEN_LEN && serverHost.isNotBlank()

    fun clearPairing() {
        sp.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_SERVER_NAME)
            .putLong(KEY_LAST_SYNC, 0L)
            .apply()
    }

    companion object {
        const val DEFAULT_PORT = 47_823
        const val DEVICE_TOKEN_LEN = 32
        const val MAX_SHARES = 200

        private const val KEY_HOST = "server_host"
        private const val KEY_PORT = "server_port"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_SERVER_NAME = "server_name"
        private const val KEY_LAST_SYNC = "last_sync_at"
        private const val KEY_LAST_SENT_BM = "last_sent_bm"
        private const val KEY_LAST_SENT_H = "last_sent_h"
        private const val KEY_LAST_RECV_BM = "last_recv_bm"
        private const val KEY_LAST_RECV_H = "last_recv_h"
        private const val KEY_HOME = "home_page"
        private const val KEY_SEARCH = "search_engine"
        private const val KEY_SHIELDS = "shields_enabled"
        private const val KEY_AUTO_UPDATE = "auto_check_updates"
        private const val KEY_DISMISSED_UPDATE = "dismissed_update_tag"
        private const val KEY_FORCE_DARK = "force_dark"
        private const val KEY_SITE_ZOOM = "site_zoom"
        private const val KEY_DOWNLOADS = "downloads"
        private const val KEY_CLIPBOARD_TEXT = "clipboard_text"
        private const val KEY_CLIPBOARD_AT = "clipboard_at"
        private const val KEY_SHARES = "shares"

        @Volatile
        private var instance: Prefs? = null

        fun get(context: Context): Prefs =
            instance ?: synchronized(this) {
                instance ?: Prefs(context).also { instance = it }
            }
    }
}
