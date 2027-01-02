package app.gloam.browser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Imports bookmarks, browsing history, passwords and contact details from
 * other browsers, without pretending Android allows more than it does:
 *
 *  - Installed web browsers are discovered through the PackageManager so the
 *    import hub can list them.
 *  - Bookmarks and history are read from Android's shared browser content
 *    provider when the device/browser exposes it (best-effort; modern
 *    browsers generally keep their databases private).
 *  - Exported files are parsed directly: Netscape bookmarks HTML (Chrome,
 *    Edge, Firefox, Samsung Internet, Brave…), Chrome/Firefox bookmark and
 *    history JSON, Chrome/Edge password CSV, and generic JSON/CSV exports for
 *    bookmarks, history, logins and contact/autofill details.
 *
 * Passwords/details go straight into [Vault] (AES-256-GCM at rest). Nothing
 * is uploaded and private data is never read from another app's sandbox.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object ImportManager {

    data class BrowserApp(val label: String, val packageName: String)

    data class Summary(
        val bookmarks: Int = 0,
        val history: Int = 0,
        val logins: Int = 0,
        val profiles: Int = 0,
        val detail: String = ""
    ) {
        val total: Int get() = bookmarks + history + logins + profiles
    }

    data class ParsedExport(
        val bookmarks: MutableList<Pair<String, String>> = ArrayList(),
        val history: MutableList<Triple<String, String, Long>> = ArrayList(),
        val logins: MutableList<Vault.Login> = ArrayList(),
        val profiles: MutableList<Vault.Profile> = ArrayList()
    ) {
        val total: Int
            get() = bookmarks.size + history.size + logins.size + profiles.size
    }

    // -------------------------------------------------------------- browsers

    /** Installed apps that can open https links (i.e. web browsers). */
    fun installedBrowsers(context: Context): List<BrowserApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val resolved = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
        val byPackage = LinkedHashMap<String, BrowserApp>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            if (pkg == "android" || pkg == "com.android.htmlviewer") continue
            val label = runCatching { info.loadLabel(pm).toString().trim() }
                .getOrNull().orEmpty().ifBlank { pkg }
            if (!byPackage.containsKey(pkg)) byPackage[pkg] = BrowserApp(label, pkg)
        }
        return byPackage.values.sortedBy { it.label.lowercase(Locale.US) }
    }

    // ---------------------------------------------------------- file import

    /** Parse a picked export file, merge it locally and return what was new. */
    fun importFromExportFile(context: Context, uri: Uri, store: BrowserStore, vault: Vault): Summary {
        val name = displayName(context, uri)
        val bytes = readExportBytes(context, uri)
        val lowerName = name.lowercase(Locale.US)
        val parsed = if (lowerName.endsWith(".xlsx") || lowerName.endsWith(".xlsm") ||
            (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && hasXlsxWorkbook(bytes))
        ) {
            parseXlsx(bytes)
        } else {
            parseExport(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"), name)
        }
        if (parsed.total == 0) {
            return Summary(
                detail = "No supported bookmarks, history, passwords or contact details were found in that file. Supported formats: bookmarks HTML, Chrome/Firefox bookmarks JSON, Chrome/Edge password CSV, Excel (.xlsx) spreadsheets, and generic CSV/JSON exports."
            )
        }
        val addedBookmarks = store.importBookmarks(parsed.bookmarks)
        val addedHistory = store.importHistory(parsed.history)
        val (addedLogins, addedProfiles) = vault.importAll(parsed.logins, parsed.profiles)
        val source = name.ifBlank { "export file" }
        val detail = if (parsed.logins.isNotEmpty() || parsed.profiles.isNotEmpty()) {
            "Passwords and contact details are stored in Gloam's encrypted local vault (Android Keystore). Nothing is uploaded."
        } else {
            "Imported from $source."
        }
        return Summary(addedBookmarks, addedHistory, addedLogins, addedProfiles, detail)
    }

    private fun displayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
                .orEmpty()
        }.getOrDefault("")
    }

    private fun readExportBytes(context: Context, uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open that file.")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_FILE_BYTES) {
                    throw IllegalArgumentException("That file is larger than 20 MB.")
                }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }

    // -------------------------------------------------- system browser data

    /**
     * Best-effort import of bookmarks/history from Android's shared browser
     * content provider. Most current browsers keep these private; when nothing
     * is exposed the summary says so and points to exported files.
     */
    fun importFromSystemBrowsers(context: Context, store: BrowserStore): Summary {
        val authorities = LinkedHashSet<String>()
        authorities.add("com.android.browser")
        authorities.add("browser")
        for (browser in installedBrowsers(context)) authorities.add(browser.packageName)

        val bookmarks = ArrayList<Pair<String, String>>()
        val history = ArrayList<Triple<String, String, Long>>()
        for (authority in authorities) {
            val (bm, hist) = queryAuthority(context, authority)
            if (bm.isNotEmpty() || hist.isNotEmpty()) {
                bookmarks.addAll(bm)
                history.addAll(hist)
            }
        }
        val addedBookmarks = store.importBookmarks(bookmarks)
        val addedHistory = store.importHistory(history)
        val detail = if (addedBookmarks + addedHistory > 0) {
            "Read bookmarks and history that this device exposes through Android's shared browser provider."
        } else {
            "No bookmarks or history were exposed by the installed browsers. Android keeps Chrome, Edge, Firefox, Samsung Internet, Brave and similar browsers' data in private app storage. Use “Import from browser export file” to import bookmarks, history, passwords or contact details from an export file."
        }
        return Summary(addedBookmarks, addedHistory, 0, 0, detail)
    }

    /**
     * Best-effort import for one installed browser, probing only provider
     * authorities that could belong to it. Never touches its private files.
     */
    fun importFromSystemBrowser(context: Context, browser: BrowserApp, store: BrowserStore): Summary {
        val authorities = LinkedHashSet<String>()
        authorities.add(browser.packageName)
        authorities.add(browser.packageName + ".browser")
        if (browser.packageName == "com.android.browser") authorities.add("browser")
        val bookmarks = ArrayList<Pair<String, String>>()
        val history = ArrayList<Triple<String, String, Long>>()
        for (authority in authorities) {
            val (bm, hist) = queryAuthority(context, authority)
            bookmarks.addAll(bm)
            history.addAll(hist)
        }
        val addedBookmarks = store.importBookmarks(bookmarks)
        val addedHistory = store.importHistory(history)
        val detail = if (addedBookmarks + addedHistory > 0) {
            "Read the bookmarks and history ${browser.label} exposes through Android's shared browser provider. Nothing was uploaded."
        } else {
            "${browser.label} does not expose bookmarks or history through Android's shared browser provider — modern browsers keep them in private app storage. Export your data from ${browser.label} (bookmarks HTML, password CSV, or history/bookmark JSON/CSV) and choose that file here."
        }
        return Summary(addedBookmarks, addedHistory, 0, 0, detail)
    }

    private fun queryAuthority(
        context: Context,
        authority: String
    ): Pair<List<Pair<String, String>>, List<Triple<String, String, Long>>> {
        val bookmarks = ArrayList<Pair<String, String>>()
        val history = ArrayList<Triple<String, String, Long>>()
        for (table in arrayOf("bookmarks", "history")) {
            val uri = Uri.parse("content://$authority/$table")
            val cursor = try {
                context.contentResolver.query(uri, null, null, null, null)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue
            cursor.use { c ->
                val columns = c.columnNames.map { it.lowercase(Locale.US) }
                val urlIdx = columns.indexOfFirst { it in URL_COLUMNS }
                if (urlIdx < 0) return@use
                val titleIdx = columns.indexOfFirst { it in TITLE_COLUMNS }
                val bookmarkIdx = columns.indexOfFirst { it in setOf("bookmark", "bookmarks", "is_bookmark") }
                val dateIdx = columns.indexOfFirst { it in DATE_COLUMNS }
                var rows = 0
                while (c.moveToNext() && rows < MAX_SYSTEM_ROWS) {
                    rows++
                    val url = runCatching { c.getString(urlIdx).orEmpty().trim() }.getOrDefault("")
                    if (!isHttpUrl(url)) continue
                    val title = if (titleIdx >= 0) {
                        runCatching { c.getString(titleIdx).orEmpty().trim() }.getOrDefault("")
                    } else ""
                    val tableDate = if (dateIdx >= 0) readCursorDate(c, dateIdx) else 0L
                    val rowBookmark = if (bookmarkIdx >= 0) {
                        runCatching { c.getInt(bookmarkIdx) != 0 }.getOrDefault(table == "bookmarks")
                    } else table == "bookmarks"
                    if (table == "history" || !rowBookmark) {
                        history.add(Triple(url, cleanTitle(title), tableDate))
                    } else {
                        bookmarks.add(cleanTitle(title) to url)
                    }
                }
            }
        }
        return bookmarks to history
    }

    private fun readCursorDate(cursor: Cursor, index: Int): Long {
        return runCatching {
            val value = cursor.getLong(index)
            parseEpoch(value)
        }.getOrElse {
            runCatching { parseDateString(cursor.getString(index).orEmpty()) }.getOrDefault(0L)
        }
    }

    // ------------------------------------------------------------- parsing

    fun parseExport(text: String, fileName: String = ""): ParsedExport {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ParsedExport()
        val lowerName = fileName.lowercase(Locale.US)
        val looksHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm") ||
            trimmed.contains("<!doctype netscape", true) ||
            (trimmed.contains("<a ", true) && trimmed.contains("href=", true))
        if (looksHtml) {
            val html = parseBookmarksHtml(trimmed)
            if (html.bookmarks.isNotEmpty()) return html
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val json = runCatching { parseJsonValue(JSONTokener(trimmed).nextValue()) }.getOrNull()
            if (json != null && json.total > 0) return json
        }
        val csv = runCatching { parseCsv(trimmed) }.getOrNull()
        if (csv != null && csv.total > 0) return csv
        if (!looksHtml && (lowerName.endsWith(".html") || lowerName.endsWith(".htm"))) {
            return parseBookmarksHtml(trimmed)
        }
        return ParsedExport()
    }

    // --------------------------------------------------------- HTML bookmarks

    private val ANCHOR_RE = Regex("""(?is)<a\b([^>]*)>(.*?)</a\s*>""")
    private val HREF_RE = Regex("""(?is)\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val TAG_RE = Regex("""(?s)<[^>]+>""")

    private fun parseBookmarksHtml(html: String): ParsedExport {
        val parsed = ParsedExport()
        val seen = HashSet<String>()
        for (match in ANCHOR_RE.findAll(html)) {
            val attrs = match.groupValues[1]
            val hrefMatch = HREF_RE.find(attrs) ?: continue
            val rawHref = hrefMatch.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: ""
            val href = decodeHtml(rawHref).trim()
            if (!isHttpUrl(href)) continue
            val titleRaw = TAG_RE.replace(match.groupValues[2], " ")
            val title = cleanTitle(decodeHtml(titleRaw))
            if (seen.add(href.lowercase(Locale.US))) {
                parsed.bookmarks.add(title to href)
            }
        }
        return parsed
    }

    private fun decodeHtml(value: String): String =
        runCatching { Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString() }.getOrDefault(value)

    // ------------------------------------------------------------ JSON import

    private fun parseJsonValue(value: Any?): ParsedExport {
        val parsed = ParsedExport()
        when (value) {
            is JSONArray -> parseJsonArray(value, "auto", parsed, 0)
            is JSONObject -> parseJsonObject(value, "auto", parsed, 0)
        }
        return parsed
    }

    private fun parseJsonObject(obj: JSONObject, hint: String, out: ParsedExport, depth: Int) {
        if (depth > 24) return
        val url = normalizeExportUrl(obj.str("url", "uri", "link", "origin", "site", "website", "host", "hostname", "domain"))
        val title = obj.str("title", "name", "label")
        val password = obj.str("password", "pass", "login_password")
        val username = obj.str("username", "user", "login", "login_username", "email")
        val type = obj.str("type", "kind").lowercase(Locale.US)

        if (url != null) {
            when {
                password.isNotBlank() -> {
                    out.logins.add(Vault.Login(url, username, password, title))
                }
                hint == "history" || isHistoryType(type) || obj.hasAny("visitedAt", "lastVisit", "lastVisitTime", "visit_time", "last_visit_time", "visitCount", "visit_count") -> {
                    val rawDate = obj.long("visitedAt", "lastVisit", "lastVisitTime", "visit_time", "last_visit_time", "date", "timestamp", "time")
                    out.history.add(Triple(url, cleanTitle(title), normalizeEpoch(rawDate)))
                }
                else -> out.bookmarks.add(cleanTitle(title) to url)
            }
        } else if (!password.isBlank() || obj.hasAny("email", "phone", "telephone", "mobile", "address", "street", "city", "zip", "postalCode", "postal_code")) {
            // Avoid treating container nodes (bookmark folders) as profiles.
            val isContainer = obj.has("children") || obj.has("roots")
            if (!isContainer) {
                val profile = Vault.Profile(
                    name = obj.str("name", "fullName", "full_name", "displayName"),
                    email = obj.str("email", "emailAddress", "email_address"),
                    phone = obj.str("phone", "phoneNumber", "phone_number", "telephone", "mobile", "tel"),
                    address = obj.str("address", "street", "streetAddress", "street_address", "address1", "addressLine1"),
                    city = obj.str("city", "locality", "town"),
                    state = obj.str("state", "province", "region", "administrativeArea"),
                    zip = obj.str("zip", "zipCode", "zip_code", "postalCode", "postal_code", "postcode"),
                    country = obj.str("country", "countryName", "country_name"),
                    company = obj.str("company", "organization", "organisation", "employer")
                )
                if (!profile.isEmpty()) out.profiles.add(profile)
            }
        }

        // Arrays attached to this object.
        val arrayKeys = listOf(
            "bookmarks", "history", "logins", "passwords", "profiles", "addresses",
            "autofill", "items", "entries"
        )
        for (key in arrayKeys) {
            val arr = obj.optJSONArray(key) ?: continue
            parseJsonArray(arr, key, out, depth + 1)
        }

        // Chrome bookmarks JSON: roots -> bookmark_bar / other / synced.
        obj.optJSONObject("roots")?.let { roots ->
            val keys = roots.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                when (val child = roots.opt(key)) {
                    is JSONObject -> parseJsonObject(child, "bookmarks", out, depth + 1)
                    is JSONArray -> parseJsonArray(child, "bookmarks", out, depth + 1)
                }
            }
        }

        // Chrome / Firefox folder nodes.
        obj.optJSONArray("children")?.let { children ->
            parseJsonArray(children, hint, out, depth + 1)
        }
    }

    private fun parseJsonArray(arr: JSONArray, hint: String, out: ParsedExport, depth: Int) {
        if (depth > 24) return
        val effectiveHint = when (hint.lowercase(Locale.US)) {
            "bookmarks" -> "bookmarks"
            "history" -> "history"
            "logins", "passwords" -> "logins"
            "profiles", "addresses", "autofill" -> "profiles"
            else -> "auto"
        }
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                is JSONObject -> parseJsonObject(item, effectiveHint, out, depth + 1)
                is JSONArray -> parseJsonArray(item, effectiveHint, out, depth + 1)
            }
        }
    }

    private fun isHistoryType(type: String): Boolean =
        type.contains("history") || type.contains("visit")

    private fun JSONObject.str(vararg keys: String): String {
        val actualKeys = keys()
            .asSequence()
            .associateBy { it.lowercase(Locale.US) }
        for (wanted in keys) {
            val actual = actualKeys[wanted.lowercase(Locale.US)] ?: continue
            if (isNull(actual)) continue
            val value = opt(actual)?.toString()?.trim().orEmpty()
            if (value.isNotEmpty() && value != "null") return value
        }
        return ""
    }

    private fun JSONObject.long(vararg keys: String): Long {
        val actualKeys = keys()
            .asSequence()
            .associateBy { it.lowercase(Locale.US) }
        for (wanted in keys) {
            val actual = actualKeys[wanted.lowercase(Locale.US)] ?: continue
            if (isNull(actual)) continue
            val value = opt(actual)
            val number = when (value) {
                is Number -> value.toLong()
                is String -> value.trim().toDoubleOrNull()?.toLong() ?: parseDateString(value)
                else -> null
            }
            if (number != null && number > 0) return number
        }
        return 0
    }

    private fun JSONObject.hasAny(vararg keys: String): Boolean {
        val present = keys().asSequence().map { it.lowercase(Locale.US) }.toSet()
        return keys.any { present.contains(it.lowercase(Locale.US)) }
    }

    // ------------------------------------------------------------- CSV import

    private fun parseCsv(text: String): ParsedExport = parseRows(parseCsvRows(text))

    /** Maps a header row + data rows (CSV, TSV, XLSX...) onto vault/export items. */
    fun parseRows(rows: List<List<String>>): ParsedExport {
        val parsed = ParsedExport()
        if (rows.size < 2) return parsed
        val headers = rows.first().map { it.trim().lowercase(Locale.US) }
        fun idx(vararg aliases: String): Int =
            headers.indexOfFirst { h -> aliases.any { it == h || h.replace(' ', '_') == it } }

        fun idxContains(vararg needles: String): Int =
            headers.indexOfFirst { h -> needles.any { h.contains(it) } }

        val urlIdx = idx("url", "uri", "link", "origin", "site", "website", "host", "login_uri")
        val titleIdx = idx("title", "name", "bookmark", "label", "page")
        val userIdx = idx("username", "user", "login", "login_username", "email", "user_name", "user name")
        val passIdx = idx("password", "pass", "login_password", "passwd")
        val noteIdx = idx("note", "notes")
        val visitIdx = idx("visitedat", "visited_at", "last_visit", "last_visit_time", "lastvisit", "lastvisit_time", "visit_time", "visited", "timestamp")
            .let { if (it >= 0) it else idxContains("visit") }
        val emailIdx = idx("email", "e-mail", "email_address", "emailaddress")
        val phoneIdx = idx("phone", "phone_number", "phone number", "telephone", "mobile", "tel")
        val addressIdx = idx("address", "street", "street_address", "address1", "address_line1", "address line 1")
        val cityIdx = idx("city", "locality", "town")
        val stateIdx = idx("state", "province", "region")
        val zipIdx = idx("zip", "zipcode", "zip_code", "postal_code", "postalcode", "postcode")
        val countryIdx = idx("country", "country_name")
        val companyIdx = idx("company", "organization", "organisation")

        val isPasswordCsv = passIdx >= 0 && urlIdx >= 0
        val hasProfileHints = emailIdx >= 0 || phoneIdx >= 0 || addressIdx >= 0 || cityIdx >= 0 || zipIdx >= 0
        val isProfileCsv = !isPasswordCsv && hasProfileHints &&
            (urlIdx < 0 || addressIdx >= 0 || cityIdx >= 0 || zipIdx >= 0 || (emailIdx >= 0 && phoneIdx >= 0))
        val isHistoryCsv = !isPasswordCsv && !isProfileCsv && urlIdx >= 0 && visitIdx >= 0
        val isBookmarkCsv = !isPasswordCsv && !isProfileCsv && !isHistoryCsv && urlIdx >= 0

        var count = 0
        for (r in 1 until rows.size) {
            if (count >= MAX_FILE_ROWS) break
            val row = rows[r]
            if (row.all { it.isBlank() }) continue
            fun cell(i: Int): String = if (i in row.indices) row[i].trim() else ""
            when {
                isPasswordCsv -> {
                    val url = normalizeExportUrl(cell(urlIdx)) ?: continue
                    val password = cell(passIdx)
                    if (password.isBlank()) continue
                    val username = if (userIdx >= 0) cell(userIdx) else ""
                    val title = if (titleIdx >= 0) cell(titleIdx) else ""
                    parsed.logins.add(Vault.Login(url, username, password, title))
                    count++
                }
                isProfileCsv -> {
                    val profile = Vault.Profile(
                        name = if (titleIdx >= 0) cell(titleIdx) else cell(idx("full_name", "full name", "fullname", "display_name")),
                        email = if (emailIdx >= 0) cell(emailIdx) else "",
                        phone = if (phoneIdx >= 0) cell(phoneIdx) else "",
                        address = if (addressIdx >= 0) cell(addressIdx) else "",
                        city = if (cityIdx >= 0) cell(cityIdx) else "",
                        state = if (stateIdx >= 0) cell(stateIdx) else "",
                        zip = if (zipIdx >= 0) cell(zipIdx) else "",
                        country = if (countryIdx >= 0) cell(countryIdx) else "",
                        company = if (companyIdx >= 0) cell(companyIdx) else ""
                    )
                    if (!profile.isEmpty()) {
                        parsed.profiles.add(profile)
                        count++
                    }
                }
                isHistoryCsv -> {
                    val url = normalizeExportUrl(cell(urlIdx)) ?: continue
                    val title = if (titleIdx >= 0) cell(titleIdx) else ""
                    val at = normalizeEpoch(parseDateString(cell(visitIdx)))
                    parsed.history.add(Triple(url, cleanTitle(title), at))
                    count++
                }
                isBookmarkCsv -> {
                    val url = normalizeExportUrl(cell(urlIdx)) ?: continue
                    val title = if (titleIdx >= 0) cell(titleIdx) else ""
                    parsed.bookmarks.add(cleanTitle(title) to url)
                    count++
                }
            }
        }
        return parsed
    }

    private fun parseCsvRows(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> if (field.isEmpty()) inQuotes = true else field.append(c)
                    ',' -> {
                        row.add(field.toString())
                        field.setLength(0)
                    }
                    '\r', '\n' -> {
                        if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                        row.add(field.toString())
                        field.setLength(0)
                        if (row.any { it.isNotBlank() }) rows.add(row)
                        row = ArrayList()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            if (row.any { it.isNotBlank() }) rows.add(row)
        }
        return rows
    }

    // ------------------------------------------------------------ XLSX import

    private fun hasXlsxWorkbook(bytes: ByteArray): Boolean =
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entries = 0
                while (entries < 64) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entry.name == "xl/workbook.xml") return@use true
                }
                false
            }
        }.getOrDefault(false)

    /**
     * Parses the first worksheet of an Excel .xlsx/.xlsm workbook. XLSX is a
     * ZIP of XML parts; this reads sharedStrings + worksheet cells with the
     * platform DOM parser (no third-party libraries) and feeds the resulting
     * table through the same header mapping as CSV imports.
     */
    fun parseXlsx(bytes: ByteArray): ParsedExport {
        val parts = LinkedHashMap<String, ByteArray>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entries = 0
                var total = 0
                while (entries < 512) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    val name = entry.name ?: continue
                    val wanted = name == "xl/sharedStrings.xml" || name == "xl/workbook.xml" ||
                        name == "xl/_rels/workbook.xml.rels" || name.startsWith("xl/worksheets/sheet")
                    if (!wanted || entry.isDirectory) continue
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var size = 0
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        size += n
                        total += n
                        if (size > MAX_XML_PART_BYTES || total > MAX_XLSX_EXPANDED_BYTES) {
                            return ParsedExport()
                        }
                        out.write(buf, 0, n)
                    }
                    parts[name] = out.toByteArray()
                }
            }
        }.getOrElse { return ParsedExport() }
        if (parts.isEmpty()) return ParsedExport()

        val shared = parts["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val sheetNames = parts.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedWith(compareBy({ it.length }, { it }))
        for (sheet in sheetNames) {
            val rows = parseWorksheet(parts[sheet] ?: continue, shared)
            if (rows.isEmpty()) continue
            val parsed = parseRows(rows)
            if (parsed.total > 0) return parsed
        }
        return ParsedExport()
    }

    private fun parseXml(bytes: ByteArray): Element? {
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.isNamespaceAware = false }
            runCatching { factory.isExpandEntityReferences = false }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.isXIncludeAware = false }
            val builder = factory.newDocumentBuilder()
            builder.parse(InputSource(ByteArrayInputStream(bytes)))
                .documentElement
        }.getOrNull()
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val root = parseXml(bytes) ?: return emptyList()
        val out = ArrayList<String>()
        val siList = root.getElementsByTagName("si")
        for (i in 0 until minOf(siList.length, MAX_FILE_ROWS * 4)) {
            val si = siList.item(i) as? Element ?: continue
            val text = StringBuilder()
            val nodes = si.getElementsByTagName("t")
            for (j in 0 until nodes.length) {
                val parent = nodes.item(j).parentNode
                val parentName = (parent as? Element)?.tagName
                // Ignore phonetic hints (rPh) that duplicate/annotate reading.
                if (parentName == "rPh") continue
                text.append(nodes.item(j).textContent.orEmpty())
            }
            out.add(text.toString())
        }
        return out
    }

    private fun columnIndexFromRef(ref: String): Int {
        var col = 0
        var sawLetter = false
        for (ch in ref) {
            val c = ch.uppercaseChar()
            if (c in 'A'..'Z') {
                col = col * 26 + (c - 'A' + 1)
                sawLetter = true
            } else if (sawLetter) {
                break
            }
        }
        return if (sawLetter) col - 1 else -1
    }

    private fun parseWorksheet(bytes: ByteArray, shared: List<String>): List<List<String>> {
        val root = parseXml(bytes) ?: return emptyList()
        val rowNodes = root.getElementsByTagName("row")
        val rows = ArrayList<List<String>>()
        for (r in 0 until minOf(rowNodes.length, MAX_FILE_ROWS + 1)) {
            val rowEl = rowNodes.item(r) as? Element ?: continue
            val cells = LinkedHashMap<Int, String>()
            var nextCol = 0
            val children = rowEl.childNodes
            for (c in 0 until children.length) {
                val cellEl = children.item(c) as? Element ?: continue
                if (cellEl.tagName != "c") continue
                val ref = cellEl.getAttribute("r").orEmpty()
                val refCol = columnIndexFromRef(ref)
                val col = if (refCol >= 0) refCol else nextCol
                nextCol = col + 1
                val type = cellEl.getAttribute("t").orEmpty()
                val raw = when (type) {
                    "inlineStr" -> {
                        val tNodes = cellEl.getElementsByTagName("t")
                        val sb = StringBuilder()
                        for (k in 0 until tNodes.length) sb.append(tNodes.item(k).textContent.orEmpty())
                        sb.toString()
                    }
                    else -> {
                        val vNodes = cellEl.getElementsByTagName("v")
                        val rawValue = if (vNodes.length > 0) vNodes.item(0).textContent.orEmpty() else ""
                        when (type) {
                            "s" -> {
                                val idx = rawValue.trim().toIntOrNull()
                                if (idx != null && idx in shared.indices) shared[idx] else ""
                            }
                            "b" -> if (rawValue.trim() == "1") "TRUE" else "FALSE"
                            else -> rawValue
                        }
                    }
                }
                if (raw.isNotEmpty()) cells[col] = raw
            }
            if (cells.isEmpty()) {
                rows.add(emptyList())
            } else {
                val width = (cells.keys.maxOrNull() ?: 0) + 1
                val row = ArrayList<String>(width)
                for (i in 0 until width) row.add(cells[i] ?: "")
                rows.add(row)
            }
        }
        return rows
    }

    // ---------------------------------------------------------------- helpers

    private val URL_COLUMNS = setOf("url", "uri", "link", "href")
    private val TITLE_COLUMNS = setOf("title", "name", "label", "bookmark")
    private val DATE_COLUMNS = setOf(
        "date", "visited", "visitedat", "visited_at", "last_visit", "last_visit_time",
        "lastvisit", "lastvisit_time", "created", "date_added", "timestamp"
    )

    private fun cleanTitle(title: String): String {
        val t = title.replace(Regex("\\s+"), " ").trim()
        return if (t.length > 200) t.take(200) else t
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun normalizeExportUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        if (isHttpUrl(value)) return value
        if (value.contains("://")) return null
        if (value.contains('.') && !value.contains(' ')) return "https://$value"
        return null
    }

    private fun normalizeEpoch(value: Long): Long = parseEpoch(value)

    private fun parseEpoch(value: Long): Long {
        if (value <= 0) return 0
        return when {
            // WebKit/Chrome microseconds since 1601-01-01.
            value > 10_000_000_000_000_000L -> (value / 1_000_000L) - 11_644_473_600L
            // Unix microseconds.
            value > 100_000_000_000_000L -> value / 1_000_000L
            // Unix milliseconds.
            value > 100_000_000_000L -> value / 1_000L
            // Unix seconds.
            value > 1_000_000_000L -> value
            else -> 0
        }
    }

    private fun parseDateString(text: String): Long {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        trimmed.toDoubleOrNull()?.let { return parseEpoch(it.toLong()) }
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.parse(trimmed)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0) return parsed / 1000L
        }
        // Date-times with fractional seconds or an explicit UTC suffix.
        val normalized = trimmed.replace('T', ' ').replace("Z", "")
        val plain = listOf("yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")
        for (pattern in plain) {
            val candidate = when {
                pattern.contains("HH:mm:ss") -> normalized.take(19)
                pattern.contains("HH:mm") -> normalized.take(16)
                else -> normalized.take(10)
            }
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(candidate)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0) return parsed / 1000L
        }
        return 0
    }

    private const val MAX_FILE_BYTES = 20 * 1024 * 1024
    private const val MAX_FILE_ROWS = 20_000
    private const val MAX_SYSTEM_ROWS = 5_000
    private const val MAX_XML_PART_BYTES = 16 * 1024 * 1024
    private const val MAX_XLSX_EXPANDED_BYTES = 48 * 1024 * 1024
}
