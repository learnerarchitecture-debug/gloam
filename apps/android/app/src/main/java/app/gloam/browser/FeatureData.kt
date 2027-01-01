package app.gloam.browser

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Pure-Kotlin models and codecs for Gloam's v1.4 features: per-site
 * permissions and Shield overrides, reader settings, reading list, tab
 * workspaces, quick notes (synced with Windows), custom filters and bangs,
 * home customization, local sun/blue-hour maths, download naming and the
 * portable encrypted vault envelope.
 *
 * No Android framework classes are referenced here so everything can be
 * exercised by JVM unit tests.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */

// ------------------------------------------------------------ site permissions

data class SitePermissions(
    val js: Boolean = true,
    val images: Boolean = true,
    val cookies: Boolean = true,
    val thirdPartyCookies: Boolean = true,
    val popups: Boolean = false,
    val location: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("js", js)
        .put("images", images)
        .put("cookies", cookies)
        .put("thirdPartyCookies", thirdPartyCookies)
        .put("popups", popups)
        .put("location", location)

    companion object {
        val DEFAULT = SitePermissions()

        /** Private tabs/windows start from stricter defaults; still per-site editable. */
        val PRIVATE_DEFAULT = SitePermissions(
            js = true, images = true, cookies = true,
            thirdPartyCookies = false, popups = false, location = false
        )

        fun fromJson(o: JSONObject?): SitePermissions {
            if (o == null) return DEFAULT
            return SitePermissions(
                js = o.optBoolean("js", true),
                images = o.optBoolean("images", true),
                cookies = o.optBoolean("cookies", true),
                thirdPartyCookies = o.optBoolean("thirdPartyCookies", true),
                popups = o.optBoolean("popups", false),
                location = o.optBoolean("location", false)
            )
        }
    }
}

object SiteSettingsCodec {

    fun decode(json: String): MutableMap<String, SitePermissions> {
        val out = LinkedHashMap<String, SitePermissions>()
        runCatching {
            val root = JSONObject(json)
            val keys = root.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val host = rawKey.lowercase(Locale.ROOT)
                if (host.isBlank()) continue
                val o = root.optJSONObject(rawKey) ?: continue
                out[host] = SitePermissions.fromJson(o)
            }
        }
        return out
    }

    fun encode(map: Map<String, SitePermissions>): String {
        val root = JSONObject()
        for ((host, perms) in map) root.put(host, perms.toJson())
        return root.toString()
    }

    fun decodePrivate(json: String): SitePermissions =
        SitePermissions.fromJson(runCatching { JSONObject(json) }.getOrNull())

    fun permissionsFor(
        host: String,
        overrides: Map<String, SitePermissions>,
        privateDefaults: SitePermissions,
        private: Boolean
    ): SitePermissions {
        val key = host.trim().lowercase(Locale.ROOT)
        if (key.isNotBlank()) overrides[key]?.let { return it }
        return if (private) privateDefaults else SitePermissions.DEFAULT
    }

    fun decodeSet(json: String): Set<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim().lowercase(Locale.ROOT)
                if (v.isNotEmpty()) out.add(v)
            }
        }
        return out
    }

    fun encodeSet(values: Set<String>): String {
        val arr = JSONArray()
        for (v in values) arr.put(v)
        return arr.toString()
    }
}

// ---------------------------------------------------------------- per-site shields

/** Per-site Shield overrides. `null` means "follow the global Shields setting". */
data class SiteShield(
    val blocking: Boolean? = null,
    val cosmetic: Boolean? = null
) {
    val isEmpty: Boolean get() = blocking == null && cosmetic == null

    fun toJson(): JSONObject = JSONObject().apply {
        if (blocking != null) put("blocking", blocking)
        if (cosmetic != null) put("cosmetic", cosmetic)
    }

    companion object {
        fun fromJson(o: JSONObject): SiteShield = SiteShield(
            blocking = if (o.has("blocking")) o.optBoolean("blocking", true) else null,
            cosmetic = if (o.has("cosmetic")) o.optBoolean("cosmetic", true) else null
        )
    }
}

object SiteShieldCodec {
    fun decode(json: String): MutableMap<String, SiteShield> {
        val out = LinkedHashMap<String, SiteShield>()
        runCatching {
            val root = JSONObject(json)
            val keys = root.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val host = rawKey.lowercase(Locale.ROOT)
                val o = root.optJSONObject(rawKey) ?: continue
                val cfg = SiteShield.fromJson(o)
                if (host.isNotBlank() && !cfg.isEmpty) out[host] = cfg
            }
        }
        return out
    }

    fun encode(map: Map<String, SiteShield>): String {
        val root = JSONObject()
        for ((host, cfg) in map) if (!cfg.isEmpty) root.put(host, cfg.toJson())
        return root.toString()
    }
}

// ------------------------------------------------------------ toolbar actions

object ToolbarActions {
    const val BACK = "back"
    const val FORWARD = "forward"
    const val RELOAD = "reload"
    const val MENU = "menu"
    const val HOME = "home"
    const val NEWTAB = "newtab"
    const val TABS = "tabs"
    const val READER = "reader"
    const val DOWNLOADS = "downloads"
    const val NOTES = "notes"
    const val SHIELDS = "shields"
    const val WORKSPACES = "workspaces"
    const val SEARCH = "search"

    val ALL = listOf(
        BACK, FORWARD, RELOAD, MENU, HOME, NEWTAB, TABS, READER,
        DOWNLOADS, NOTES, SHIELDS, WORKSPACES, SEARCH
    )
    val DEFAULT = listOf(BACK, FORWARD, RELOAD, MENU)
    val LABELS = mapOf(
        BACK to "Back", FORWARD to "Forward", RELOAD to "Reload", MENU to "Menu",
        HOME to "Home", NEWTAB to "New tab", TABS to "Tab switcher", READER to "Reader mode",
        DOWNLOADS to "Downloads", NOTES to "Notes", SHIELDS to "Shields",
        WORKSPACES to "Workspaces", SEARCH to "Focus address bar"
    )

    fun sanitize(raw: List<String>): List<String> {
        val out = ArrayList<String>()
        for (id in raw) if (id in ALL && id !in out) out.add(id)
        for (id in DEFAULT) if (out.size < 4 && id !in out) out.add(id)
        if (out.isEmpty()) out.addAll(DEFAULT)
        return out.take(4)
    }
}

// ------------------------------------------------------------ reader settings

data class ReaderConfig(
    val font: String = "serif",
    val size: Int = 17,
    val theme: String = "night",
    val ttsSpeed: Float = 1.0f
) {
    fun cssVars(): String {
        val bg: String
        val panel: String
        val fg: String
        val muted: String
        val accent: String
        val line: String
        when (theme) {
            "paper" -> {
                bg = "#F7F1E5"; panel = "#EFE6D3"; fg = "#1F2328"; muted = "#5B6470"
                accent = "#2F5D8A"; line = "#DCD2BE"
            }
            "sepia" -> {
                bg = "#F3E7CE"; panel = "#E9D9B8"; fg = "#3A2E1F"; muted = "#6E5D47"
                accent = "#8A5A2B"; line = "#D8C5A0"
            }
            "slate" -> {
                bg = "#101722"; panel = "#182231"; fg = "#E6EDF6"; muted = "#9FB0C5"
                accent = "#7FB6FF"; line = "#263449"
            }
            else -> {
                bg = "#0F1620"; panel = "#151F2C"; fg = "#E8EDF3"; muted = "#A9B6C5"
                accent = "#5BA8FF"; line = "#243041"
            }
        }
        val family = when (font) {
            "sans" -> "-apple-system,'Segoe UI',Roboto,Helvetica,Arial,sans-serif"
            "mono" -> "ui-monospace,'JetBrains Mono',Menlo,Consolas,monospace"
            else -> "Georgia,'Iowan Old Style','Times New Roman',serif"
        }
        val sizePx = size.coerceIn(13, 28)
        return "color-scheme:${if (theme == "night" || theme == "slate") "dark" else "light"};" +
            "--bg:$bg;--panel:$panel;--fg:$fg;--muted:$muted;--accent:$accent;--line:$line;" +
            "--size:${sizePx}px;--font:$family;"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("font", font)
        .put("size", size)
        .put("theme", theme)
        .put("ttsSpeed", ttsSpeed.toDouble())

    companion object {
        val FONTS = listOf("serif", "sans", "mono")
        val THEMES = listOf("night", "paper", "sepia", "slate")

        fun fromJson(json: String?): ReaderConfig {
            if (json.isNullOrBlank()) return ReaderConfig()
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return ReaderConfig()
            val font = o.optString("font", "serif").let { if (it in FONTS) it else "serif" }
            val theme = o.optString("theme", "night").let { if (it in THEMES) it else "night" }
            val size = o.optInt("size", 17).coerceIn(13, 28)
            val speed = o.optDouble("ttsSpeed", 1.0).toFloat().coerceIn(0.5f, 2.0f)
            return ReaderConfig(font, size, theme, speed)
        }
    }
}

// ---------------------------------------------------------------- reading list

data class ReadingItem(
    val id: String,
    val url: String,
    val title: String,
    val byline: String,
    val excerpt: String,
    val content: String,
    val savedAt: Long,
    val wordCount: Int
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("url", url)
        .put("title", title)
        .put("byline", byline)
        .put("excerpt", excerpt)
        .put("content", content)
        .put("savedAt", savedAt)
        .put("wordCount", wordCount)

    companion object {
        fun fromJson(o: JSONObject): ReadingItem = ReadingItem(
            id = o.optString("id"),
            url = o.optString("url"),
            title = o.optString("title"),
            byline = o.optString("byline"),
            excerpt = o.optString("excerpt"),
            content = o.optString("content"),
            savedAt = o.optLong("savedAt"),
            wordCount = o.optInt("wordCount")
        )
    }
}

object ReaderPage {

    fun escape(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    fun paragraphs(content: String): List<String> =
        content.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }

    /** Complete offline page for a saved reading-list item. */
    fun html(item: ReadingItem, cfg: ReaderConfig): String {
        val vars = cfg.cssVars()
        val paras = paragraphs(item.content).joinToString("\n") { "<p>" + escape(it) + "</p>" }
        val safeTitle = escape(item.title.ifBlank { ShieldDisplay.hostOf(item.url) })
        val meta = listOf(item.byline, ShieldDisplay.hostOf(item.url))
            .filter { it.isNotBlank() }.joinToString(" · ")
        return buildString(4096) {
            append("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">")
            append("<title>$safeTitle</title><style>")
            append(":root{$vars}")
            append("*{box-sizing:border-box}")
            append("body{margin:0;background:var(--bg);color:var(--fg);font-family:var(--font);}")
            append("main{max-width:720px;margin:0 auto;padding:34px 20px 80px;}")
            append(".kicker{font-family:ui-monospace,Menlo,Consolas,monospace;font-size:10.5px;font-weight:700;")
            append("letter-spacing:.14em;text-transform:uppercase;color:var(--accent);}")
            append("h1{font-size:clamp(26px,7vw,34px);line-height:1.18;letter-spacing:-.025em;margin:12px 0 10px;}")
            append(".meta{color:var(--muted);font-size:12.5px;line-height:1.5;margin-bottom:24px;}")
            append("article p{font-size:var(--size);line-height:1.78;margin:0 0 1.2em;}")
            append("article p::selection{background:rgba(91,168,255,.35);}")
            append("hr{border:0;border-top:1px solid var(--line);margin:26px 0 16px;}")
            append(".foot{color:var(--muted);font-size:11.5px;line-height:1.5;}")
            append("a{color:var(--accent);}")
            append("</style></head><body><main>")
            append("<div class=\"kicker\">Reading list · Gloam</div>")
            append("<h1>$safeTitle</h1>")
            if (meta.isNotBlank()) append("<div class=\"meta\">${escape(meta)}</div>")
            append("<article>$paras</article>")
            append("<hr><div class=\"foot\">Saved offline from ")
            append("<a href=\"${escape(item.url)}\">${escape(item.url)}</a> · ")
            append("${item.wordCount} words · reading list stays on this device</div>")
            append("</main></body></html>")
        }
    }
}

/** Tiny host helper that works without Android's Uri (for pure JVM code/tests). */
object ShieldDisplay {
    fun hostOf(url: String): String {
        val lower = url.trim().lowercase(Locale.ROOT)
        val idx = lower.indexOf("://")
        if (idx < 0) return ""
        var start = idx + 3
        val end = lower.indexOfFirstFrom(start) { it == '/' || it == '?' || it == '#' }
        val authority = lower.substring(start, if (end < 0) lower.length else end)
        val at = authority.lastIndexOf('@')
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        return if (hostPort.startsWith("[")) hostPort.substringBefore(']') + "]"
        else hostPort.substringBefore(':')
    }

    private inline fun String.indexOfFirstFrom(start: Int, pred: (Char) -> Boolean): Int {
        var i = start
        while (i < length) {
            if (pred(this[i])) return i
            i++
        }
        return -1
    }
}

// ------------------------------------------------------------------ workspaces

data class WorkspaceTab(val url: String, val title: String = "")

data class Workspace(
    val id: String,
    val name: String,
    val tabs: List<WorkspaceTab>,
    val createdAt: Long,
    val updatedAt: Long
)

object WorkspaceCodec {
    fun encode(list: List<Workspace>): String {
        val arr = JSONArray()
        for (ws in list) {
            val tabs = JSONArray()
            for (t in ws.tabs) tabs.put(JSONObject().put("url", t.url).put("title", t.title))
            arr.put(
                JSONObject().put("id", ws.id).put("name", ws.name)
                    .put("tabs", tabs).put("createdAt", ws.createdAt).put("updatedAt", ws.updatedAt)
            )
        }
        return arr.toString()
    }

    fun decode(json: String): List<Workspace> {
        val out = ArrayList<Workspace>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tabs = ArrayList<WorkspaceTab>()
                val ta = o.optJSONArray("tabs")
                if (ta != null) {
                    for (j in 0 until ta.length()) {
                        val to = ta.optJSONObject(j) ?: continue
                        val url = to.optString("url").trim()
                        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                            tabs.add(WorkspaceTab(url, to.optString("title")))
                        }
                    }
                }
                val name = o.optString("name").trim()
                if (name.isNotEmpty()) {
                    out.add(
                        Workspace(
                            id = o.optString("id"),
                            name = name.take(80),
                            tabs = tabs.take(100),
                            createdAt = o.optLong("createdAt"),
                            updatedAt = o.optLong("updatedAt")
                        )
                    )
                }
            }
        }
        return out
    }
}

// ---------------------------------------------------------------------- notes

data class NoteItem(
    val id: String,
    val text: String,
    val updatedAt: Long,
    val url: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("updatedAt", updatedAt)
        .put("url", url)

    companion object {
        const val MAX_TEXT = 4000

        fun cleanText(value: String): String {
            val trimmed = value.trim()
            return if (trimmed.length > MAX_TEXT) trimmed.take(MAX_TEXT) else trimmed
        }

        fun fromJson(o: JSONObject): NoteItem = NoteItem(
            id = cleanId(o.optString("id")),
            text = cleanText(o.optString("text")),
            updatedAt = o.optLong("updatedAt"),
            url = o.optString("url").take(2000)
        )

        fun cleanId(raw: String): String =
            raw.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(64)
    }
}

object NotesCodec {
    fun encode(list: List<NoteItem>): String {
        val arr = JSONArray()
        for (n in list) arr.put(n.toJson())
        return arr.toString()
    }

    fun decode(json: String): List<NoteItem> {
        val out = ArrayList<NoteItem>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val n = NoteItem.fromJson(o)
                if (n.id.isNotEmpty() && n.text.isNotEmpty() && out.none { it.id == n.id }) out.add(n)
            }
        }
        return out
    }

    data class MergeResult(val notes: List<NoteItem>, val added: Int, val updated: Int)

    /** Additive merge by id; newer updatedAt wins; newest first; capped at [max]. */
    fun merge(local: List<NoteItem>, remote: List<NoteItem>, max: Int = 300): MergeResult {
        val byId = LinkedHashMap<String, NoteItem>()
        for (n in local) if (n.id.isNotEmpty() && n.text.isNotEmpty()) byId[n.id] = n
        var added = 0
        var updated = 0
        for (raw in remote) {
            val n = raw.copy(
                id = NoteItem.cleanId(raw.id),
                text = NoteItem.cleanText(raw.text),
                url = raw.url.take(2000)
            )
            if (n.id.isEmpty() || n.text.isEmpty()) continue
            val existing = byId[n.id]
            if (existing == null) {
                byId[n.id] = n
                added++
            } else if (n.updatedAt > existing.updatedAt) {
                byId[n.id] = n
                updated++
            }
        }
        val merged = byId.values.sortedByDescending { it.updatedAt }.take(max)
        return MergeResult(merged, added, updated)
    }
}

// --------------------------------------------------------------- custom rules

object CustomRulesCodec {

    fun decode(json: String): List<String> {
        val out = ArrayList<String>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val line = normalize(arr.optString(i)) ?: continue
                if (line !in out) out.add(line)
            }
        }
        return out
    }

    fun encode(rules: List<String>): String {
        val arr = JSONArray()
        for (r in rules) arr.put(r)
        return arr.toString()
    }

    /** Zapper rule: hide [selector] on [host] (uBlock element-hiding syntax). */
    fun zapperRule(host: String, selector: String): String? {
        val h = host.trim().lowercase(Locale.ROOT)
        val sel = selector.trim()
        if (h.isEmpty() || sel.isEmpty()) return null
        if (sel.contains('\n') || sel.contains('\r') || sel.contains("##")) return null
        return "$h##$sel"
    }

    /** Validates a user-written filter line (element hiding or network rule). */
    fun normalize(raw: String): String? {
        val line = raw.trim()
        if (line.isEmpty() || line.length > 1200) return null
        if (line.startsWith("!") || line.startsWith("[")) return null
        if (line.any { it == '\n' || it == '\r' }) return null
        val hasCosmetic = line.contains("##") || line.contains("#@#") ||
            line.contains("#?#") || line.contains("#$#")
        if (hasCosmetic) return line
        // Network rule: must look like an ABP/uBO pattern or regex.
        if (line.startsWith("/") && line.length > 2) return line
        if (line.startsWith("@@") || line.startsWith("||") || line.startsWith("|")) return line
        if (line.contains("*") || line.contains("^") || line.contains("$")) return line
        if (line.contains(".") && !line.contains(" ")) return line
        return null
    }

    fun exportText(rules: List<String>): String = buildString {
        append("! Title: Gloam custom filters\n")
        append("! Exported from Gloam on Android — uBlock Origin compatible\n")
        for (r in rules) append(r).append('\n')
    }
}

// ---------------------------------------------------------------------- bangs

data class Bang(
    val keyword: String,
    val label: String,
    val search: String,
    val home: String,
    val builtin: Boolean = false
)

object Bangs {

    private const val Q = "{q}"

    val BUILT_IN: List<Bang> = listOf(
        Bang("archdaily", "ArchDaily", "https://www.archdaily.com/search/?q=$Q", "https://www.archdaily.com/", true),
        Bang("dezeen", "Dezeen", "https://www.dezeen.com/?s=$Q", "https://www.dezeen.com/", true),
        Bang("divisare", "Divisare", "https://divisare.com/search?q=$Q", "https://divisare.com/", true),
        Bang("detail", "Detail", "https://www.detail.de/en/search?q=$Q", "https://www.detail.de/en/", true),
        Bang("codes", "UpCodes", "https://up.codes/search?q=$Q", "https://up.codes/", true),
        Bang("bimobject", "BIMobject", "https://www.bimobject.com/en/search?q=$Q", "https://www.bimobject.com/en/", true),
        Bang("speckle", "Speckle", "https://speckle.systems/?s=$Q", "https://speckle.systems/", true),
        Bang("sketchup", "SketchUp reference", "https://help.sketchup.com/en/search?search=$Q", "https://help.sketchup.com/en", true),
        Bang("revit", "Revit reference", "https://help.autodesk.com/view/RVT/2024/ENU/?query=$Q", "https://help.autodesk.com/view/RVT/2024/ENU/", true),
        Bang("autocad", "AutoCAD reference", "https://help.autodesk.com/view/ACD/2024/ENU/?query=$Q", "https://help.autodesk.com/view/ACD/2024/ENU/", true),
        Bang("acad", "AutoCAD reference", "https://help.autodesk.com/view/ACD/2024/ENU/?query=$Q", "https://help.autodesk.com/view/ACD/2024/ENU/", true),
        Bang("su", "SketchUp reference", "https://help.sketchup.com/en/search?search=$Q", "https://help.sketchup.com/en", true)
    )

    fun normalizeKeyword(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).removePrefix("!").filter {
            it.isLetterOrDigit() || it == '-' || it == '_'
        }.take(32)

    fun normalizeTemplate(raw: String): String? {
        var t = raw.trim()
        if (t.isEmpty()) return null
        if (!t.startsWith("http://", true) && !t.startsWith("https://", true)) return null
        t = t.replace("%s", Q)
        if (!t.contains(Q)) return null
        return t
    }

    fun customFromJson(raw: String): List<Bang> {
        val out = ArrayList<Bang>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kw = normalizeKeyword(o.optString("keyword"))
                val template = normalizeTemplate(o.optString("search")) ?: continue
                if (kw.isEmpty()) continue
                if (out.any { it.keyword == kw }) continue
                val label = o.optString("label").trim().ifBlank { kw }
                var home = o.optString("home").trim()
                if (home.isEmpty()) home = template.replace(Q, "")
                if (!home.startsWith("http://", true) && !home.startsWith("https://", true)) home = ""
                out.add(Bang(kw, label.take(40), template, home, false))
            }
        }
        return out
    }

    fun customToJson(list: List<Bang>): String {
        val arr = JSONArray()
        for (b in list) {
            if (b.builtin) continue
            arr.put(
                JSONObject().put("keyword", b.keyword).put("label", b.label)
                    .put("search", b.search).put("home", b.home)
            )
        }
        return arr.toString()
    }

    fun all(customs: List<Bang>): List<Bang> {
        val seen = HashSet<String>()
        val out = ArrayList<Bang>()
        for (b in BUILT_IN) if (seen.add(b.keyword)) out.add(b)
        for (b in customs) if (b.keyword !in seen) { seen.add(b.keyword); out.add(b) }
        return out
    }

    fun find(keyword: String, customs: List<Bang>): Bang? {
        val key = normalizeKeyword(keyword)
        if (key.isEmpty()) return null
        return all(customs).firstOrNull { it.keyword == key }
    }

    fun urlFor(bang: Bang, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return bang.home.ifBlank { bang.search.replace(Q, "") }
        val encoded = java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        return bang.search.replace(Q, encoded)
    }

    /**
     * Resolve `!keyword query` against built-in + custom bangs. Returns null
     * when the input does not start with a known bang (so the caller can fall
     * back to search / URL handling).
     */
    fun resolve(input: String, customs: List<Bang>): String? {
        val text = input.trim()
        if (!text.startsWith("!")) return null
        val space = text.indexOfFirst { it.isWhitespace() }
        val token = if (space < 0) text.substring(1) else text.substring(1, space)
        val query = if (space < 0) "" else text.substring(space).trim()
        val bang = find(token, customs) ?: return null
        return urlFor(bang, query)
    }
}

// ------------------------------------------------------------ home customization

data class HomeConfig(
    val widgets: List<String> = DEFAULT_WIDGETS,
    val hidden: Set<String> = emptySet(),
    val actions: List<String> = DEFAULT_ACTIONS,
    val cityIndex: Int = 0
) {
    fun toJson(): JSONObject {
        val w = JSONArray(); for (x in widgets) w.put(x)
        val h = JSONArray(); for (x in hidden) h.put(x)
        val a = JSONArray(); for (x in actions) a.put(x)
        return JSONObject().put("widgets", w).put("hidden", h).put("actions", a).put("cityIndex", cityIndex)
    }

    companion object {
        const val W_NOTES = "notes"
        const val W_TOOLS = "tools"
        const val W_READING = "reading"
        const val W_SUN = "sun"
        const val W_BOOKMARKS = "bookmarks"
        val ALL_WIDGETS = listOf(W_NOTES, W_TOOLS, W_READING, W_SUN, W_BOOKMARKS)
        val DEFAULT_WIDGETS = ALL_WIDGETS.toList()
        val WIDGET_LABELS = mapOf(
            W_NOTES to "Notes pinboard",
            W_TOOLS to "Calculator & converter",
            W_READING to "Reading list",
            W_SUN to "Sun & blue-hour strip",
            W_BOOKMARKS to "Bookmarks"
        )

        const val A_BOOKMARKS = "bookmarks"
        const val A_HISTORY = "history"
        const val A_READING = "reading"
        const val A_WORKSPACES = "workspaces"
        const val A_SYNC = "sync"
        const val A_SETTINGS = "settings"
        const val A_IMPORT = "import"
        const val A_DOWNLOADS = "downloads"
        const val A_ABOUT = "about"
        const val A_NEWTAB = "newtab"
        val ALL_ACTIONS = listOf(
            A_BOOKMARKS, A_HISTORY, A_READING, A_WORKSPACES, A_SYNC,
            A_SETTINGS, A_IMPORT, A_DOWNLOADS, A_ABOUT, A_NEWTAB
        )
        val DEFAULT_ACTIONS = listOf(A_BOOKMARKS, A_HISTORY, A_READING, A_WORKSPACES, A_SYNC, A_SETTINGS)
        val ACTION_LABELS = mapOf(
            A_BOOKMARKS to "Bookmarks", A_HISTORY to "History", A_READING to "Reading list",
            A_WORKSPACES to "Workspaces", A_SYNC to "Sync with Windows", A_SETTINGS to "Settings",
            A_IMPORT to "Import data", A_DOWNLOADS to "Downloads", A_ABOUT to "About Gloam",
            A_NEWTAB to "New tab"
        )

        fun fromJson(json: String?): HomeConfig {
            if (json.isNullOrBlank()) return HomeConfig()
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return HomeConfig()
            val parsedWidgets = ArrayList<String>()
            val wa = o.optJSONArray("widgets")
            if (wa != null) {
                for (i in 0 until wa.length()) {
                    val id = wa.optString(i)
                    if (id in ALL_WIDGETS && id !in parsedWidgets) parsedWidgets.add(id)
                }
            }
            for (id in ALL_WIDGETS) if (id !in parsedWidgets) parsedWidgets.add(id)
            val hidden = HashSet<String>()
            val ha = o.optJSONArray("hidden")
            if (ha != null) for (i in 0 until ha.length()) {
                val id = ha.optString(i)
                if (id in ALL_WIDGETS) hidden.add(id)
            }
            val parsedActions = ArrayList<String>()
            val aa = o.optJSONArray("actions")
            if (aa != null) for (i in 0 until aa.length()) {
                val id = aa.optString(i)
                if (id in ALL_ACTIONS && id !in parsedActions) parsedActions.add(id)
            }
            val city = o.optInt("cityIndex", 0).coerceIn(0, (SunCalc.CITIES.size - 1).coerceAtLeast(0))
            return HomeConfig(parsedWidgets, hidden, parsedActions, city)
        }
    }
}

// -------------------------------------------------------- sun & blue hour local

data class SunCity(
    val name: String,
    val lat: Double,
    val lon: Double,
    val tzOffsetMinutes: Int = 0
)

data class SunTimes(
    val sunrise: Int,
    val sunset: Int,
    val civilDawn: Int,
    val civilDusk: Int,
    val solarNoon: Int,
    val dayLength: Int
) {
    val polar: Boolean get() = dayLength <= 0
}

object SunCalc {

    val CITIES = listOf(
        SunCity("London", 51.5074, -0.1278, 0),
        SunCity("New Delhi", 28.6139, 77.2090, 330),
        SunCity("Mumbai", 19.0760, 72.8777, 330),
        SunCity("New York", 40.7128, -74.0060, -300),
        SunCity("Rotterdam", 51.9244, 4.4777, 60),
        SunCity("Venice", 45.4408, 12.3155, 60),
        SunCity("Barcelona", 41.3874, 2.1686, 60),
        SunCity("Berlin", 52.5200, 13.4050, 60),
        SunCity("Tokyo", 35.6762, 139.6503, 540),
        SunCity("Singapore", 1.3521, 103.8198, 480),
        SunCity("Dubai", 25.2048, 55.2708, 240),
        SunCity("Sydney", -33.8688, 151.2093, 600),
        SunCity("San Francisco", 37.7749, -122.4194, -480),
        SunCity("Chicago", 41.8781, -87.6298, -360),
        SunCity("Toronto", 43.6532, -79.3832, -300),
        SunCity("São Paulo", -23.5505, -46.6333, -180)
    )

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun norm(v: Double, span: Double): Double {
        var x = v % span
        if (x < 0) x += span
        return x
    }

    private fun eventMinutes(
        dayOfYear: Int, lat: Double, lon: Double, tzMinutes: Int,
        sunrise: Boolean, zenith: Double
    ): Int? {
        val lngHour = lon / 15.0
        val t = dayOfYear + ((if (sunrise) 6.0 else 18.0) - lngHour) / 24.0
        val m = 0.9856 * t - 3.289
        val lRaw = m + 1.916 * sin(rad(m)) + 0.020 * sin(rad(2 * m)) + 282.634
        val l = norm(lRaw, 360.0)
        var ra = deg(kotlin.math.atan(0.91764 * tan(rad(l))))
        ra = norm(ra, 360.0)
        val lq = floor(l / 90.0) * 90.0
        val raq = floor(ra / 90.0) * 90.0
        ra = (ra + (lq - raq)) / 15.0
        val sinDec = 0.39782 * sin(rad(l))
        val cosDec = cos(asin(sinDec))
        val denom = cosDec * cos(rad(lat))
        if (abs(denom) < 1e-9) return null
        val cosH = (cos(rad(zenith)) - sinDec * sin(rad(lat))) / denom
        if (cosH > 1.0 || cosH < -1.0) return null
        val h = if (sunrise) 360.0 - deg(acos(cosH)) else deg(acos(cosH))
        val tt = (h / 15.0) + ra - (0.06571 * t) - 6.622
        val ut = norm(tt - lngHour, 24.0)
        val localMinutes = (ut * 60.0 + tzMinutes).roundToInt()
        return if (localMinutes < 0) localMinutes + 1440 else if (localMinutes >= 1440) localMinutes - 1440 else localMinutes
    }

    /**
     * Compute local sunrise/sunset and civil blue-hour boundaries for the
     * device's local date/timezone. Purely arithmetic — no network, no sensors.
     */
    fun compute(lat: Double, lon: Double, dateMillis: Long, tzOffsetMinutes: Int): SunTimes {
        val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = dateMillis + tzOffsetMinutes * 60_000L
        val day = cal.get(java.util.Calendar.DAY_OF_YEAR)
        val rise = eventMinutes(day, lat, lon, tzOffsetMinutes, true, 90.833)
        val set = eventMinutes(day, lat, lon, tzOffsetMinutes, false, 90.833)
        val dawn = eventMinutes(day, lat, lon, tzOffsetMinutes, true, 96.0)
        val dusk = eventMinutes(day, lat, lon, tzOffsetMinutes, false, 96.0)
        if (rise == null || set == null) {
            return SunTimes(-1, -1, dawn ?: -1, dusk ?: -1, -1, 0)
        }
        var len = set - rise
        if (len < 0) len += 1440
        var noon = rise + len / 2
        if (noon >= 1440) noon -= 1440
        return SunTimes(rise, set, dawn ?: rise, dusk ?: set, noon, len)
    }

    fun formatMinutes(minutes: Int): String {
        if (minutes < 0) return "—"
        val m = ((minutes % 1440) + 1440) % 1440
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    }

    fun timeZoneOffsetMinutes(dateMillis: Long): Int =
        TimeZone.getDefault().getOffset(dateMillis) / 60_000
}

// --------------------------------------------------------------- download names

object DownloadNaming {

    fun sanitize(raw: String): String {
        var name = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(Regex("[\\x00-\\x1f<>:\"|?*]"), "_")
        name = name.replace("..", "_")
        name = name.trim('.', ' ')
        if (name.isEmpty()) name = "gloam-download"
        if (name.length > 120) {
            val dot = name.lastIndexOf('.')
            if (dot > 0) {
                val ext = name.substring(dot).take(12)
                name = name.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
            } else {
                name = name.take(120)
            }
        }
        return name
    }

    fun fileNameFrom(url: String, contentDisposition: String? = null): String {
        val cd = contentDisposition.orEmpty()
        val star = Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
        if (star != null) {
            val decoded = runCatching {
                java.net.URLDecoder.decode(star.groupValues[1].trim(), "UTF-8")
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return sanitize(decoded)
        }
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
        if (plain != null && plain.groupValues[1].isNotBlank()) return sanitize(plain.groupValues[1])
        val path = url.substringBefore('#').substringBefore('?')
        val last = path.substringAfterLast('/')
        return sanitize(if (last.isBlank()) "gloam-download" else last)
    }

    fun categoryFor(mime: String?, fileName: String): String {
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (m.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "avif", "heic")) return "Images"
        if (m.startsWith("video/") || m.startsWith("audio/") || ext in setOf("mp4", "webm", "mkv", "mov", "mp3", "m4a", "ogg", "wav", "flac", "m3u8", "ts")) return "Media"
        if (m.startsWith("application/pdf") || m.startsWith("text/") || m.startsWith("application/msword") ||
            m.startsWith("application/vnd") || m.startsWith("application/rtf") || ext in setOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "epub", "dwg", "dxf", "ifc", "rvt")
        ) return "Documents"
        if (ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")) return "Archives"
        if (ext in setOf("apk", "exe", "msi", "dmg", "iso")) return "Apps"
        return "Other"
    }

    /** Path relative to the app's external Downloads directory. */
    fun relativePath(autoSort: Boolean, mime: String?, fileName: String): String {
        val safe = sanitize(fileName)
        return if (autoSort) "Gloam/${categoryFor(mime, safe)}/$safe" else "Gloam/$safe"
    }

    /**
     * Number of parallel HTTP range connections to use for a file of [total]
     * bytes. Small files stay on one connection; larger files fan out so a
     * download can use more of the available Wi-Fi / mobile capacity.
     */
    fun connectionsFor(total: Long): Int = when {
        total <= 0L -> 1
        total < 512L * 1024 -> 1
        total < 4L * 1024 * 1024 -> 2
        total < 16L * 1024 * 1024 -> 4
        else -> 6
    }

    /** Parse an HTTP `Content-Range: bytes start-end/total` header. */
    fun parseContentRange(header: String?): LongArray? {
        val match = Regex(
            "bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)",
            RegexOption.IGNORE_CASE
        ).find(header.orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: -1L
        if (end < start) return null
        return longArrayOf(start, end, total)
    }

    /**
     * Inclusive byte range `[start, end]` for segment [index] of [count] over
     * a file of [total] bytes, or null when the file is too small for it.
     */
    fun segmentRange(total: Long, index: Int, count: Int): LongArray? {
        if (total <= 0L || count <= 0 || index < 0 || index >= count) return null
        val base = total / count
        val rem = total % count
        val start = base * index + minOf(index.toLong(), rem)
        val length = base + if (index < rem) 1L else 0L
        if (length <= 0L) return null
        return longArrayOf(start, start + length - 1L)
    }

    /** Seconds remaining at [speed] bytes/second, or -1 when unknown. */
    fun etaSeconds(received: Long, total: Long, speed: Long): Long =
        if (speed > 0L && total > received) (total - received) / speed else -1L

    // ------------------------------------------------------------- Download Guard

    /**
     * Local, offline risk verdict for a downloaded file: "safe", "caution" or
     * "dangerous". Computed purely from the file name — no network lookups and
     * nothing leaves the device. Dangerous types can run code on the device
     * (executables, scripts, installers, disk images); caution types are
     * archives and macro-enabled documents that can carry anything.
     */
    fun riskFor(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return "safe"
        if (ext in DANGEROUS_EXTS) return "dangerous"
        if (ext in CAUTION_EXTS) return "caution"
        return "safe"
    }

    /**
     * True for the classic double-extension disguise (e.g. `invoice.pdf.exe`):
     * a dangerous final extension preceded by at least one other extension.
     */
    fun isDoubleExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty() || ext !in DANGEROUS_EXTS) return false
        return fileName.dropLast(ext.length + 1).contains('.')
    }

    /** Extensions whose files can run code (mirrors the Windows guard list). */
    private val DANGEROUS_EXTS = setOf(
        "exe", "msi", "msp", "bat", "cmd", "com", "scr", "ps1", "psm1", "vbs", "vbe",
        "js", "jse", "wsf", "wsh", "jar", "apk", "cpl", "hta", "lnk", "pif", "reg",
        "scf", "chm", "iso", "img", "vhd", "vhdx", "sys", "ocx", "gadget",
        "application", "appref-ms", "shb"
    )

    /** Archives and macro documents: usable, but they can carry anything. */
    private val CAUTION_EXTS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "cab", "ace", "arj",
        "lzh", "docm", "xlsm", "pptm", "xlam", "ppam", "dotm", "xltm", "potm",
        "one", "appx", "msix", "deb", "rpm"
    )
}

// ----------------------------------------------------------------- vault crypto

/**
 * Portable AES-256-GCM envelope for opt-in vault sync. The key is derived from
 * the paired device's secret token with PBKDF2-HMAC-SHA256, so Windows only
 * ever stores an opaque encrypted blob it cannot read.
 */
object VaultCrypto {

    private const val VERSION = 1
    private const val ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256

    private fun derive(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    fun encrypt(plain: String, secret: String, iterations: Int = ITERATIONS): String {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = derive(secret, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("v", VERSION)
            .put("kdf", "pbkdf2-sha256")
            .put("iter", iterations)
            .put("salt", Base64.getEncoder().encodeToString(salt))
            .put("iv", Base64.getEncoder().encodeToString(iv))
            .put("ct", Base64.getEncoder().encodeToString(ciphertext))
            .toString()
    }

    fun decrypt(envelope: String, secret: String): String? = runCatching {
        val o = JSONObject(envelope)
        if (o.optInt("v", 0) != VERSION) return null
        if (o.optString("kdf") != "pbkdf2-sha256") return null
        val iterations = o.optInt("iter", 0)
        if (iterations < 1000 || iterations > 2_000_000) return null
        val salt = Base64.getDecoder().decode(o.optString("salt"))
        val iv = Base64.getDecoder().decode(o.optString("iv"))
        val ct = Base64.getDecoder().decode(o.optString("ct"))
        if (iv.size != IV_BYTES || salt.isEmpty() || ct.isEmpty()) return null
        val key = derive(secret, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()

    fun isEnvelope(text: String): Boolean =
        text.contains("\"kdf\":\"pbkdf2-sha256\"") && text.contains("\"ct\":")
}

/** Small pure helper for optimistic download UI timestamps. */
object TimeFmt {
    fun stamp(millis: Long): String =
        SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(millis))
}
