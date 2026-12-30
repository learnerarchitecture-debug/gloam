package app.gloam.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local bookmarks and browsing history for Gloam on Android, persisted as JSON
 * in the app's private files directory.
 *
 * Sync contract (mirrors Gloam for Windows `sync.rs`):
 *  - bookmark  = `{ "title": String, "url": String }`
 *  - history   = `{ "url": String, "title": String, "visitedAt": Long }`
 *
 * Merging is additive: incoming items are appended when their URL is not
 * already present (bookmarks) or the URL is new (history); existing local
 * entries are never deleted by a sync. Private-mode visits are never recorded.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class BrowserStore private constructor(context: Context) {

    private val dir: File = File(context.applicationContext.filesDir, "gloam")
    private val bookmarkFile = File(dir, "bookmarks.json")
    private val historyFile = File(dir, "history.json")
    private val lock = Any()

    private val bookmarks = ArrayDeque<Pair<String, String>>() // title to url, newest first
    private val history = ArrayDeque<Triple<String, String, Long>>() // url, title, visitedAt (newest first)

    init {
        dir.mkdirs()
        load()
    }

    // ------------------------------------------------------------------ load

    private fun load() {
        synchronized(lock) {
            bookmarks.clear()
            history.clear()
            runCatching {
                if (bookmarkFile.exists()) {
                    val arr = JSONArray(bookmarkFile.readText())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val url = o.optString("url")
                        if (url.isNotBlank()) bookmarks.addLast(o.optString("title") to url)
                    }
                }
            }
            runCatching {
                if (historyFile.exists()) {
                    val arr = JSONArray(historyFile.readText())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val url = o.optString("url")
                        if (url.isNotBlank()) {
                            history.addLast(Triple(url, o.optString("title"), o.optLong("visitedAt")))
                        }
                    }
                }
            }
        }
    }

    private fun saveBookmarks() {
        val arr = JSONArray()
        synchronized(lock) {
            for ((title, url) in bookmarks) {
                arr.put(JSONObject().put("title", title).put("url", url))
            }
        }
        runCatching { bookmarkFile.writeText(arr.toString()) }
    }

    private fun saveHistory() {
        val arr = JSONArray()
        synchronized(lock) {
            for ((url, title, at) in history) {
                arr.put(
                    JSONObject()
                        .put("url", url)
                        .put("title", title)
                        .put("visitedAt", at)
                )
            }
        }
        runCatching { historyFile.writeText(arr.toString()) }
    }

    // ------------------------------------------------------------- bookmarks

    fun bookmarks(): List<Pair<String, String>> = synchronized(lock) { bookmarks.toList() }

    fun isBookmarked(url: String): Boolean = synchronized(lock) {
        bookmarks.any { it.second.equals(url, ignoreCase = true) }
    }

    fun addBookmark(title: String, url: String): Boolean = synchronized(lock) {
        if (url.isBlank()) return false
        if (bookmarks.any { it.second.equals(url, ignoreCase = true) }) return false
        bookmarks.addFirst(cleanTitle(title) to url)
        trimBookmarks()
        saveBookmarks()
        true
    }

    fun removeBookmark(url: String): Boolean = synchronized(lock) {
        val before = bookmarks.size
        bookmarks.removeAll { it.second.equals(url, ignoreCase = true) }
        if (bookmarks.size != before) saveBookmarks()
        bookmarks.size != before
    }

    private fun trimBookmarks() {
        while (bookmarks.size > MAX_BOOKMARKS) bookmarks.removeLast()
    }

    /**
     * Bulk-import bookmarks from another browser. Existing URLs are kept and
     * duplicates skipped. Returns the number of new bookmarks added.
     */
    fun importBookmarks(items: List<Pair<String, String>>): Int {
        var added = 0
        synchronized(lock) {
            for ((title, url) in items) {
                val cleanUrl = url.trim()
                if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                    !cleanUrl.startsWith("https://", ignoreCase = true)
                ) continue
                if (bookmarks.any { it.second.equals(cleanUrl, ignoreCase = true) }) continue
                bookmarks.addLast(cleanTitle(title) to cleanUrl)
                added++
                if (bookmarks.size >= MAX_BOOKMARKS) break
            }
            if (added > 0) saveBookmarks()
        }
        return added
    }

    // --------------------------------------------------------------- history

    fun history(): List<Triple<String, String, Long>> = synchronized(lock) { history.toList() }

    fun recordVisit(url: String, title: String) {
        if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) return
        synchronized(lock) {
            history.removeAll { it.first.equals(url, ignoreCase = true) }
            history.addFirst(Triple(url, cleanTitle(title), System.currentTimeMillis() / 1000))
            while (history.size > MAX_HISTORY) history.removeLast()
        }
        saveHistory()
    }

    fun clearHistory() {
        synchronized(lock) { history.clear() }
        saveHistory()
    }

    fun removeHistory(url: String): Boolean = synchronized(lock) {
        val before = history.size
        history.removeAll { it.first.equals(url, ignoreCase = true) }
        if (history.size != before) saveHistory()
        history.size != before
    }

    /**
     * Bulk-import history entries. Existing URLs are skipped, the merged list
     * stays newest-first by visit time and is capped at [MAX_HISTORY]. Returns
     * the number of new history entries added.
     */
    fun importHistory(items: List<Triple<String, String, Long>>): Int {
        var added = 0
        synchronized(lock) {
            val now = System.currentTimeMillis() / 1000
            for ((url, title, at) in items) {
                val cleanUrl = url.trim()
                if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                    !cleanUrl.startsWith("https://", ignoreCase = true)
                ) continue
                if (history.any { it.first.equals(cleanUrl, ignoreCase = true) }) continue
                history.addLast(Triple(cleanUrl, cleanTitle(title), if (at > 0) at else now))
                added++
            }
            if (added > 0) {
                val sorted = history.sortedByDescending { it.third }
                history.clear()
                history.addAll(sorted)
                while (history.size > MAX_HISTORY) history.removeLast()
                saveHistory()
            }
        }
        return added
    }

    // ----------------------------------------------------------------- sync

    /** Bookmarks to push to Windows (capped). */
    fun syncBookmarks(): List<Pair<String, String>> = synchronized(lock) {
        bookmarks.take(MAX_SYNC_BOOKMARKS)
    }

    /** History to push to Windows (capped). */
    fun syncHistory(): List<Triple<String, String, Long>> = synchronized(lock) {
        history.take(MAX_SYNC_HISTORY)
    }

    /**
     * Merge a snapshot / sync response from Windows. Returns the number of new
     * bookmarks and history entries added locally. Additive only — nothing
     * local is removed.
     */
    fun mergeRemote(
        remoteBookmarks: List<Pair<String, String>>,
        remoteHistory: List<Triple<String, String, Long>>
    ): Pair<Int, Int> {
        var addedBookmarks = 0
        var addedHistory = 0
        synchronized(lock) {
            for ((title, url) in remoteBookmarks) {
                if (url.isBlank()) continue
                if (bookmarks.none { it.second.equals(url, ignoreCase = true) }) {
                    bookmarks.addLast(cleanTitle(title) to url)
                    addedBookmarks++
                }
            }
            trimBookmarks()
            for ((url, title, at) in remoteHistory) {
                if (url.isBlank()) continue
                if (history.none { it.first.equals(url, ignoreCase = true) }) {
                    history.addLast(Triple(url, cleanTitle(title), at))
                    addedHistory++
                }
            }
            // Keep newest-first ordering by visitedAt after merges.
            val sorted = history.sortedByDescending { it.third }
            history.clear()
            history.addAll(sorted)
            while (history.size > MAX_HISTORY) history.removeLast()
        }
        if (addedBookmarks > 0) saveBookmarks()
        if (addedHistory > 0) saveHistory()
        return addedBookmarks to addedHistory
    }

    private fun cleanTitle(title: String): String {
        val t = title.trim()
        return if (t.isEmpty()) "" else if (t.length > 200) t.take(200) else t
    }

    companion object {
        const val MAX_BOOKMARKS = 2_000
        const val MAX_HISTORY = 5_000
        const val MAX_SYNC_BOOKMARKS = 256
        const val MAX_SYNC_HISTORY = 2_000

        @Volatile
        private var instance: BrowserStore? = null

        fun get(context: Context): BrowserStore =
            instance ?: synchronized(this) {
                instance ?: BrowserStore(context).also { instance = it }
            }
    }
}
