package app.gloam.browser

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.util.UUID

/**
 * Local store for the v1.4 feature set: per-site permissions and Shield
 * overrides, custom filters and bangs, reader settings, reading list,
 * workspaces, quick notes, home customization, gesture/toolbar preferences,
 * private extras and opt-in vault sync.
 *
 * Everything lives in the app's private storage. Notes and the opaque vault
 * blob are the only things that can leave the device, and only over a paired
 * local-network link when the user taps Sync. Private-mode pages are never
 * written here.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class FeatureStore private constructor(context: Context) {

    private val app = context.applicationContext
    private val sp = app.getSharedPreferences("gloam-features", Context.MODE_PRIVATE)
    private val dir = File(app.filesDir, "gloam").apply { mkdirs() }
    private val readingFile = File(dir, "reading.json")
    private val workspacesFile = File(dir, "workspaces.json")
    private val notesFile = File(dir, "notes.json")
    private val ioLock = Any()

    private fun newId(prefix: String): String =
        prefix + UUID.randomUUID().toString().replace("-", "").take(12)

    // ----------------------------------------------------- site permissions

    fun sitePermissions(): Map<String, SitePermissions> =
        SiteSettingsCodec.decode(sp.getString(KEY_SITE_PERMS, "{}") ?: "{}")

    fun sitePermissionOverride(host: String): SitePermissions? {
        val key = host.trim().lowercase()
        if (key.isEmpty()) return null
        return sitePermissions()[key]
    }

    fun permissionsFor(host: String, private: Boolean): SitePermissions =
        SiteSettingsCodec.permissionsFor(host, sitePermissions(), privateDefaults, private)

    fun setSitePermissions(host: String, perms: SitePermissions) {
        val key = host.trim().lowercase()
        if (key.isEmpty()) return
        val map = sitePermissions().toMutableMap()
        map[key] = perms
        sp.edit().putString(KEY_SITE_PERMS, SiteSettingsCodec.encode(map)).apply()
    }

    fun clearSitePermissions(host: String) {
        val key = host.trim().lowercase()
        val map = sitePermissions().toMutableMap()
        if (map.remove(key) != null) {
            sp.edit().putString(KEY_SITE_PERMS, SiteSettingsCodec.encode(map)).apply()
        }
    }

    var privateDefaults: SitePermissions
        get() = SiteSettingsCodec.decodePrivate(sp.getString(KEY_PRIVATE_PERMS, "") ?: "")
        set(value) = sp.edit()
            .putString(KEY_PRIVATE_PERMS, value.toJson().toString()).apply()

    // ------------------------------------------------------------ site shields

    fun siteShields(): Map<String, SiteShield> =
        SiteShieldCodec.decode(sp.getString(KEY_SITE_SHIELDS, "{}") ?: "{}")

    fun siteShield(host: String): SiteShield? =
        siteShields()[host.trim().lowercase()]

    fun setSiteShield(host: String, config: SiteShield?) {
        val key = host.trim().lowercase()
        if (key.isEmpty()) return
        val map = siteShields().toMutableMap()
        if (config == null || config.isEmpty) map.remove(key) else map[key] = config
        sp.edit().putString(KEY_SITE_SHIELDS, SiteShieldCodec.encode(map)).apply()
    }

    // ----------------------------------------------------------- custom rules

    fun customRules(): List<String> =
        CustomRulesCodec.decode(sp.getString(KEY_CUSTOM_RULES, "[]") ?: "[]")

    fun addCustomRule(raw: String): String? {
        val rule = CustomRulesCodec.normalize(raw) ?: return null
        val list = customRules().toMutableList()
        if (rule !in list) {
            list.add(rule)
            sp.edit().putString(KEY_CUSTOM_RULES, CustomRulesCodec.encode(list)).apply()
        }
        return rule
    }

    fun removeCustomRule(rule: String) {
        val list = customRules().toMutableList()
        if (list.remove(rule)) {
            sp.edit().putString(KEY_CUSTOM_RULES, CustomRulesCodec.encode(list)).apply()
        }
    }

    // ------------------------------------------------------------ custom bangs

    fun customBangs(): List<Bang> =
        Bangs.customFromJson(sp.getString(KEY_CUSTOM_BANGS, "[]") ?: "[]")

    fun addCustomBang(keyword: String, label: String, search: String): Bang? {
        val kw = Bangs.normalizeKeyword(keyword)
        val template = Bangs.normalizeTemplate(search) ?: return null
        if (kw.isEmpty()) return null
        val all = Bangs.all(customBangs())
        if (all.any { it.keyword == kw }) return null
        val cleanLabel = label.trim().take(40).ifBlank { kw }
        var home = template.replace("{q}", "")
        if (!home.startsWith("http://", true) && !home.startsWith("https://", true)) home = ""
        val bang = Bang(kw, cleanLabel, template, home, false)
        val next = customBangs().toMutableList()
        next.add(bang)
        sp.edit().putString(KEY_CUSTOM_BANGS, Bangs.customToJson(next)).apply()
        return bang
    }

    fun removeCustomBang(keyword: String) {
        val next = customBangs().filterNot { it.keyword == keyword }
        sp.edit().putString(KEY_CUSTOM_BANGS, Bangs.customToJson(next)).apply()
    }

    // ----------------------------------------------------------- reader config

    var readerConfig: ReaderConfig
        get() = ReaderConfig.fromJson(sp.getString(KEY_READER, null))
        set(value) = sp.edit().putString(KEY_READER, value.toJson().toString()).apply()

    // ----------------------------------------------------------- reading list

    fun readingList(): List<ReadingItem> = synchronized(ioLock) {
        val out = ArrayList<ReadingItem>()
        runCatching {
            if (!readingFile.exists()) return emptyList()
            val arr = JSONArray(readingFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val item = ReadingItem.fromJson(o)
                if (item.id.isNotEmpty() && item.url.isNotBlank() && item.content.isNotBlank()) out.add(item)
            }
        }
        out.sortedByDescending { it.savedAt }
    }

    fun readingItem(id: String): ReadingItem? = readingList().firstOrNull { it.id == id }

    fun saveReading(item: ReadingItem): ReadingItem {
        val clean = item.copy(
            id = item.id.ifBlank { newId("r") },
            url = item.url.take(2000),
            title = item.title.trim().take(240).ifBlank { ShieldDisplay.hostOf(item.url) },
            byline = item.byline.trim().take(160),
            excerpt = item.excerpt.trim().take(600),
            content = item.content.take(240_000),
            wordCount = item.wordCount.coerceAtLeast(0)
        )
        synchronized(ioLock) {
            val list = readingList().filterNot { it.id == clean.id || (clean.url.isNotBlank() && it.url == clean.url) }
                .toMutableList()
            list.add(0, clean)
            persistReading(list.take(80))
        }
        return clean
    }

    fun removeReading(id: String) = synchronized(ioLock) {
        persistReading(readingList().filterNot { it.id == id })
    }

    private fun persistReading(list: List<ReadingItem>) {
        runCatching {
            val arr = JSONArray()
            for (item in list) arr.put(item.toJson())
            val tmp = File(dir, "reading.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(readingFile)) {
                readingFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    // ------------------------------------------------------------- workspaces

    fun workspaces(): List<Workspace> = synchronized(ioLock) {
        if (!workspacesFile.exists()) return emptyList()
        runCatching { WorkspaceCodec.decode(workspacesFile.readText()) }.getOrDefault(emptyList())
    }

    fun workspace(id: String): Workspace? = workspaces().firstOrNull { it.id == id }

    fun saveWorkspace(workspace: Workspace): Workspace {
        val clean = workspace.copy(
            id = workspace.id.ifBlank { newId("w") },
            name = workspace.name.trim().take(80).ifBlank { "Workspace" },
            tabs = workspace.tabs.take(100)
        )
        synchronized(ioLock) {
            val list = workspaces().filterNot { it.id == clean.id }.toMutableList()
            list.add(0, clean)
            persistWorkspaces(list.take(40))
        }
        return clean
    }

    fun removeWorkspace(id: String) {
        synchronized(ioLock) {
            persistWorkspaces(workspaces().filterNot { it.id == id })
        }
        if (workspacePresetId == id) workspacePresetId = ""
    }

    private fun persistWorkspaces(list: List<Workspace>) {
        runCatching { workspacesFile.writeText(WorkspaceCodec.encode(list)) }
    }

    var workspacePresetId: String
        get() = sp.getString(KEY_WORKSPACE_PRESET, "") ?: ""
        set(value) = sp.edit().putString(KEY_WORKSPACE_PRESET, value.trim()).apply()

    // ------------------------------------------------------------------ notes

    fun notes(): List<NoteItem> = synchronized(ioLock) { loadNotes() }

    private fun loadNotes(): List<NoteItem> {
        if (!notesFile.exists()) return emptyList()
        return runCatching { NotesCodec.decode(notesFile.readText()) }.getOrDefault(emptyList())
    }

    private fun persistNotes(list: List<NoteItem>) {
        runCatching { notesFile.writeText(NotesCodec.encode(list)) }
    }

    fun addNote(text: String, url: String = ""): NoteItem? {
        val clean = NoteItem.cleanText(text)
        if (clean.isEmpty()) return null
        val note = NoteItem(newId("n"), clean, System.currentTimeMillis(), url.take(2000))
        synchronized(ioLock) {
            val next = (listOf(note) + loadNotes()).sortedByDescending { it.updatedAt }.take(300)
            persistNotes(next)
        }
        return note
    }

    fun updateNote(id: String, text: String, url: String = ""): NoteItem? {
        val clean = NoteItem.cleanText(text)
        if (id.isBlank() || clean.isEmpty()) return null
        val updated = NoteItem(id, clean, System.currentTimeMillis(), url.take(2000))
        synchronized(ioLock) {
            val existing = loadNotes().filterNot { it.id == id }
            persistNotes((listOf(updated) + existing).sortedByDescending { it.updatedAt }.take(300))
        }
        return updated
    }

    fun deleteNote(id: String) {
        synchronized(ioLock) {
            persistNotes(loadNotes().filterNot { it.id == id })
        }
    }

    /** Merge notes pulled from Windows; newer updatedAt wins, additive by id. */
    fun mergeNotes(remote: List<NoteItem>): NotesCodec.MergeResult {
        synchronized(ioLock) {
            val merged = NotesCodec.merge(loadNotes(), remote)
            persistNotes(merged.notes)
            return merged
        }
    }

    // -------------------------------------------------------- home & gestures

    var homeConfig: HomeConfig
        get() = HomeConfig.fromJson(sp.getString(KEY_HOME_CONFIG, null))
        set(value) = sp.edit().putString(KEY_HOME_CONFIG, value.toJson().toString()).apply()

    var pullToFocus: Boolean
        get() = sp.getBoolean(KEY_PULL_FOCUS, false)
        set(value) = sp.edit().putBoolean(KEY_PULL_FOCUS, value).apply()

    var swipeTabs: Boolean
        get() = sp.getBoolean(KEY_SWIPE_TABS, false)
        set(value) = sp.edit().putBoolean(KEY_SWIPE_TABS, value).apply()

    var toolbarActions: List<String>
        get() {
            val raw = sp.getString(KEY_TOOLBAR, null)
            val list = ArrayList<String>()
            if (raw != null) runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) list.add(arr.optString(i))
            }
            return ToolbarActions.sanitize(list)
        }
        set(value) {
            val arr = JSONArray()
            for (id in ToolbarActions.sanitize(value)) arr.put(id)
            sp.edit().putString(KEY_TOOLBAR, arr.toString()).apply()
        }

    // --------------------------------------------------------- private extras

    /** FLAG_SECURE on private tabs/windows (blanks screenshots and blurs Recents). */
    var privateSecureRecents: Boolean
        get() = sp.getBoolean(KEY_PRIVATE_SECURE, false)
        set(value) = sp.edit().putBoolean(KEY_PRIVATE_SECURE, value).apply()

    // ------------------------------------------------------------- downloads

    var downloadAutoSort: Boolean
        get() = sp.getBoolean(KEY_DOWNLOAD_SORT, true)
        set(value) = sp.edit().putBoolean(KEY_DOWNLOAD_SORT, value).apply()

    // ------------------------------------------------------------ vault sync

    /** Opt-in: send a portable encrypted vault envelope over the paired LAN link. */
    var vaultSyncEnabled: Boolean
        get() = sp.getBoolean(KEY_VAULT_SYNC, false)
        set(value) = sp.edit().putBoolean(KEY_VAULT_SYNC, value).apply()

    /** Opt-in: mirror the latest copied text with Gloam on Windows. */
    var clipboardSyncEnabled: Boolean
        get() = sp.getBoolean(KEY_CLIPBOARD_SYNC, false)
        set(value) = sp.edit().putBoolean(KEY_CLIPBOARD_SYNC, value).apply()

    /** Opt-in: exchange shared links/text with Gloam on Windows. */
    var shareSyncEnabled: Boolean
        get() = sp.getBoolean(KEY_SHARE_SYNC, false)
        set(value) = sp.edit().putBoolean(KEY_SHARE_SYNC, value).apply()

    companion object {
        private const val KEY_SITE_PERMS = "site_permissions"
        private const val KEY_PRIVATE_PERMS = "private_permissions"
        private const val KEY_SITE_SHIELDS = "site_shields"
        private const val KEY_CUSTOM_RULES = "custom_rules"
        private const val KEY_CUSTOM_BANGS = "custom_bangs"
        private const val KEY_READER = "reader_config"
        private const val KEY_WORKSPACE_PRESET = "workspace_preset"
        private const val KEY_HOME_CONFIG = "home_config"
        private const val KEY_PULL_FOCUS = "gesture_pull_focus"
        private const val KEY_SWIPE_TABS = "gesture_swipe_tabs"
        private const val KEY_TOOLBAR = "toolbar_actions"
        private const val KEY_PRIVATE_SECURE = "private_secure_recents"
        private const val KEY_DOWNLOAD_SORT = "download_auto_sort"
        private const val KEY_VAULT_SYNC = "vault_sync_enabled"
        private const val KEY_CLIPBOARD_SYNC = "clipboard_sync_enabled"
        private const val KEY_SHARE_SYNC = "share_sync_enabled"

        @Volatile
        private var instance: FeatureStore? = null

        fun get(context: Context): FeatureStore =
            instance ?: synchronized(this) {
                instance ?: FeatureStore(context).also { instance = it }
            }
    }
}
