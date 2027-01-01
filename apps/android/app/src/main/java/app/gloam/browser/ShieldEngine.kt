package app.gloam.browser

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Gloam Shield filter engine for Android (pure Kotlin, no Android imports so
 * it can be exercised by JVM unit tests).
 *
 * Parses the same bundled filter suite as Gloam for Windows — Gloam Base,
 * EasyList, EasyPrivacy, uBlock Origin filters and privacy filters, and Peter
 * Lowe's list — and evaluates:
 *
 *  - network blocking with `||domain` / path / wildcard / separator patterns,
 *    regex rules, resource-type options, first/third-party options,
 *    `$domain=` scoping, `$important`, `$badfilter`, and `@@` exceptions;
 *  - page-level exceptions (`$document`, `$elemhide`, `$generichide`,
 *    `$specifichide`) and document-only redirect blocks (`$document`), which
 *    are the only rules allowed to block a top-level navigation;
 *  - element hiding (`##` generic and per-site selectors, `#@#` exceptions,
 *    and generic selector exceptions);
 *  - tracking-parameter cleanup matching Gloam for Windows.
 *
 * Scriptlet rules (`##+js(...)`), extended CSS (`#?#` / `#$#`), `$removeparam`,
 * `$csp`, `$replace` and `$rewrite` rules are deliberately skipped: they are
 * not safe to evaluate as ordinary network blocks. The YouTube ad-blocking
 * document-start script is installed separately (assets/shield/youtube.js).
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class ShieldEngine internal constructor(
    private val blocks: RuleCollection,
    private val importantBlocks: RuleCollection,
    private val exceptions: RuleCollection,
    private val documentBlocks: RuleCollection,
    private val documentExceptions: RuleCollection,
    private val cosmeticExceptions: List<CosmeticExceptionRule>,
    private val genericSelectors: List<String>,
    private val negativeOnlyCosmetic: List<NegativeOnlyCosmetic>,
    private val genericCss: String,
    private val specificByDomain: Map<String, List<SpecificCosmetic>>,
    private val hostExceptionSelectors: Map<String, Set<String>>,
    private val genericExceptionSelectors: Set<String>,
    private val scriptletRules: ScriptletRules,
    private val removeParams: List<RemoveParamRule>,
    private val removeParamExceptions: List<RemoveParamRule>,
    val ruleCount: Int
) {

    private val pageWhitelistCache = ConcurrentHashMap<String, Boolean>()
    private val cssCache = ConcurrentHashMap<String, String>()

    // ------------------------------------------------------------- network

    /**
     * True when a subresource request (or a navigation when [isMainFrame] is
     * true) should be blocked. Top-level navigations are only ever blocked by
     * explicit `$document` rules so ordinary sites are never blanked.
     */
    fun shouldBlockRequest(
        rawUrl: String,
        rawPageUrl: String,
        isMainFrame: Boolean,
        headers: Map<String, String>? = null
    ): Boolean {
        val parts = parseHttpUrl(rawUrl) ?: return false
        if (isMainFrame) return shouldBlockDocumentParsed(parts)
        val page = if (rawPageUrl.isNotBlank()) parseHttpUrl(rawPageUrl) else null
        if (page != null && isPageWhitelisted(page)) return false
        val pageHost = page?.host.orEmpty()
        val thirdParty = pageHost.isNotEmpty() && siteKey(parts.host) != siteKey(pageHost)
        val typeMask = requestTypeMask(parts.url, headers, false)
        if (typeMask == 0) return false
        val info = RequestInfo(parts.url, parts.host, parts.hostEnd, pageHost, thirdParty, typeMask)
        if (importantBlocks.matches(info)) return true
        if (exceptions.matches(info)) return false
        return blocks.matches(info)
    }

    /** True when a top-level navigation is a known ad / redirect destination. */
    fun shouldBlockDocument(rawUrl: String): Boolean {
        val parts = parseHttpUrl(rawUrl) ?: return false
        return shouldBlockDocumentParsed(parts)
    }

    private fun shouldBlockDocumentParsed(parts: UrlParts): Boolean {
        if (documentBlocks.isEmpty()) return false
        if (isPageWhitelisted(parts)) return false
        val info = RequestInfo(parts.url, parts.host, parts.hostEnd, parts.host, false, TYPE_DOCUMENT)
        return documentBlocks.matches(info)
    }

    fun isPageWhitelisted(rawUrl: String): Boolean {
        val parts = parseHttpUrl(rawUrl) ?: return false
        return isPageWhitelisted(parts)
    }

    private fun isPageWhitelisted(parts: UrlParts): Boolean {
        if (documentExceptions.isEmpty()) return false
        pageWhitelistCache[parts.url]?.let { return it }
        val info = RequestInfo(parts.url, parts.host, parts.hostEnd, parts.host, false, TYPE_DOCUMENT)
        val result = documentExceptions.matches(info)
        if (pageWhitelistCache.size > 512) pageWhitelistCache.clear()
        pageWhitelistCache[parts.url] = result
        return result
    }

    // ------------------------------------------------------------ cosmetics

    /**
     * Element-hiding CSS for a document URL. [topUrl] is the top-level page URL
     * (used for page-level exceptions when called from a frame); it defaults to
     * [rawUrl]. Returns an empty string for whitelisted pages and when nothing
     * applies.
     */
    fun cosmeticCss(rawUrl: String, topUrl: String? = null): String {
        val parts = parseHttpUrl(rawUrl) ?: return ""
        val top = if (!topUrl.isNullOrBlank()) parseHttpUrl(topUrl) ?: parts else parts
        if (isPageWhitelisted(top)) return ""
        val key = parts.url + "|" + top.url
        cssCache[key]?.let { return it }
        val result = buildCosmeticCss(parts, top)
        if (cssCache.size > 128) cssCache.clear()
        cssCache[key] = result
        return result
    }

    private fun buildCosmeticCss(parts: UrlParts, top: UrlParts): String {
        var elemHide = false
        var genericHide = false
        var specificHide = false
        if (cosmeticExceptions.isNotEmpty()) {
            val info = RequestInfo(top.url, top.host, top.hostEnd, top.host, false, TYPE_DOCUMENT)
            for (rule in cosmeticExceptions) {
                if (!optionsMatch(rule.options, info)) continue
                if (!rule.matcher.matches(info)) continue
                val o = rule.options
                if (o.elemHide) elemHide = true
                if (o.genericHide) genericHide = true
                if (o.specificHide) specificHide = true
            }
        }
        if (elemHide) return ""
        val hostExcluded = collectHostExcludedSelectors(parts.host)
        val sb = StringBuilder(if (genericHide || specificHide) 512 else genericCss.length + 512)
        if (!genericHide) appendGenericCss(sb, parts.host, hostExcluded)
        if (!specificHide) appendSpecificCss(sb, parts.host, hostExcluded)
        return sb.toString()
    }

    private fun collectHostExcludedSelectors(host: String): Set<String> {
        if (hostExceptionSelectors.isEmpty()) return emptySet()
        var out: HashSet<String>? = null
        forEachHostSuffix(host) { suffix ->
            val list = hostExceptionSelectors[suffix] ?: return@forEachHostSuffix
            if (out == null) out = HashSet()
            out!!.addAll(list)
        }
        return out ?: emptySet()
    }

    private fun appendGenericCss(sb: StringBuilder, host: String, excluded: Set<String>) {
        if (excluded.isEmpty()) {
            sb.append(genericCss)
        } else {
            val kept = ArrayList<String>(genericSelectors.size)
            for (selector in genericSelectors) if (selector !in excluded) kept.add(selector)
            appendSelectors(sb, kept)
        }
        for (rule in negativeOnlyCosmetic) {
            if (!matchesAnyDomain(host, rule.negativeDomains)) {
                sb.append(rule.selector).append("{display:none!important}\n")
            }
        }
    }

    private fun appendSpecificCss(sb: StringBuilder, host: String, hostExcluded: Set<String>) {
        if (specificByDomain.isEmpty()) return
        var collected: LinkedHashSet<String>? = null
        forEachHostSuffix(host) { suffix ->
            val list = specificByDomain[suffix] ?: return@forEachHostSuffix
            for (rule in list) {
                val selector = rule.selector
                if (selector in genericExceptionSelectors) continue
                if (hostExcluded.isNotEmpty() && selector in hostExcluded) continue
                if (matchesAnyDomain(host, rule.negativeDomains)) continue
                if (collected == null) collected = LinkedHashSet()
                collected!!.add(selector)
            }
        }
        val selectors = collected ?: return
        appendSelectors(sb, selectors)
    }

    // ------------------------------------------------------------ scriptlets

    /** Domain-scoped `##+js(...)` scriptlet invocations for a document URL. */
    fun scriptlets(rawUrl: String): List<ScriptletCall> {
        if (scriptletRules.isEmpty) return emptyList()
        val parts = parseHttpUrl(rawUrl) ?: return emptyList()
        return try {
            scriptletRules.callsFor(parts.host)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ----------------------------------------------------------- removeparam

    /**
     * Apply built-in tracking cleanup plus domain/URL-scoped `$removeparam`
     * rules. Returns the original string when nothing was removed.
     */
    fun cleanUrlWith(rawUrl: String): String {
        val cleaned = cleanUrl(rawUrl)
        if (removeParams.isEmpty()) return cleaned
        val parts = parseHttpUrl(cleaned) ?: return cleaned
        val hashIdx = cleaned.indexOf('#')
        val beforeHash = if (hashIdx >= 0) cleaned.substring(0, hashIdx) else cleaned
        val fragment = if (hashIdx >= 0) cleaned.substring(hashIdx) else ""
        val qIdx = beforeHash.indexOf('?')
        if (qIdx < 0) return cleaned
        val base = beforeHash.substring(0, qIdx)
        val query = beforeHash.substring(qIdx + 1)
        if (query.isEmpty()) return cleaned
        val info = RequestInfo(parts.url, parts.host, parts.hostEnd, parts.host, false, TYPE_DOCUMENT)
        var active: ArrayList<RemoveParamRule>? = null
        for (rule in removeParams) {
            if (!optionsMatch(rule.options, info)) continue
            if (!rule.matcher.matches(info)) continue
            if (active == null) active = ArrayList()
            active.add(rule)
        }
        val rules = active ?: return cleaned
        for (rule in removeParamExceptions) {
            if (optionsMatch(rule.options, info) && rule.matcher.matches(info)) return cleaned
        }
        val kept = ArrayList<String>(4)
        var changed = false
        val regexCache = HashMap<String, Boolean>()
        for (part in query.split('&')) {
            if (part.isEmpty()) {
                changed = true
                continue
            }
            val rawKey = part.substringBefore('=')
            val key = decodeQueryKey(rawKey).lowercase(Locale.ROOT)
            var remove = false
            for (rule in rules) {
                if (!removeParamMatches(rule.spec, key, regexCache)) continue
                remove = true
                break
            }
            if (remove) changed = true else kept.add(part)
        }
        if (!changed) return cleaned
        val rebuilt = if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
        return rebuilt + fragment
    }

    private fun removeParamMatches(
        spec: RemoveParamSpec,
        key: String,
        regexCache: MutableMap<String, Boolean>
    ): Boolean {
        if (spec.regex != null) {
            return try {
                spec.regex.matcher(key).find()
            } catch (_: Throwable) {
                false
            }
        }
        val p = spec.param
        if (p == null) return true
        return if (spec.negated) key != p else key == p
    }

    // ---------------------------------------------------------------- utils

    fun hostOf(url: String): String = parseHttpUrl(url)?.host ?: ""

    // ------------------------------------------------------------ companion

    companion object {
        const val TYPE_SCRIPT = 1 shl 0
        const val TYPE_IMAGE = 1 shl 1
        const val TYPE_STYLESHEET = 1 shl 2
        const val TYPE_XHR = 1 shl 3
        const val TYPE_SUBDOCUMENT = 1 shl 4
        const val TYPE_DOCUMENT = 1 shl 5
        const val TYPE_FONT = 1 shl 6
        const val TYPE_MEDIA = 1 shl 7
        const val TYPE_OBJECT = 1 shl 8
        const val TYPE_PING = 1 shl 9
        const val TYPE_WEBSOCKET = 1 shl 10
        const val TYPE_OTHER = 1 shl 11
        const val ALL_TYPES = (1 shl 12) - 1
        private const val TYPE_UNKNOWN = ALL_TYPES and TYPE_DOCUMENT.inv()

        private val SECOND_LEVEL_SUFFIXES = hashSetOf(
            "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk", "sch.uk",
            "com.au", "net.au", "org.au", "edu.au", "gov.au",
            "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
            "co.nz", "net.nz", "org.nz", "govt.nz",
            "co.in", "net.in", "org.in", "gov.in", "ac.in",
            "co.za", "org.za", "net.za", "gov.za",
            "com.br", "net.br", "org.br", "gov.br",
            "com.cn", "net.cn", "org.cn", "gov.cn",
            "com.mx", "com.ar", "com.co", "com.pe", "com.ve",
            "com.tr", "com.tw", "com.hk", "com.sg", "com.my", "com.ph",
            "com.ua", "com.ru", "com.pl", "com.es", "com.pt", "com.gr",
            "co.kr", "or.kr", "go.kr", "co.id", "co.th", "co.il", "co.ke",
            "com.pk", "com.bd", "com.ng", "com.eg", "com.sa", "com.vn",
            "github.io", "gitlab.io", "pages.dev", "workers.dev", "appspot.com",
            "blogspot.com", "netlify.app", "vercel.app", "herokuapp.com",
            "cloudfront.net", "amazonaws.com"
        )

        private val TRACKING_KEYS = hashSetOf(
            "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "igshid",
            "yclid", "twclid", "ttclid", "li_fat_id", "s_cid", "spm", "scm",
            "ref_src", "ref_url", "si", "ved", "ei", "rb_clickid", "wickedid",
            "_ga", "_gl", "mkt_tok", "trk", "trkcampaign", "share_id",
            "at_medium", "at_campaign", "at_custom1", "at_custom2", "at_custom3",
            "at_custom4"
        )

        private val TRACKING_PREFIXES = arrayOf(
            "utm_", "mc_", "hsa_", "mtm_", "pk_", "_hs", "oly_", "vero_", "sc_"
        )

        private val SIMPLE_TRACKING_EXACT = hashSetOf(
            "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "igshid",
            "yclid", "twclid", "ttclid", "li_fat_id", "s_cid", "spm", "scm",
            "ref_src", "ref_url", "_ga", "_gl", "mkt_tok", "trk", "trkcampaign",
            "share_id", "at_medium", "at_campaign", "at_custom1", "at_custom2",
            "at_custom3", "at_custom4"
        )

        private val EMPTY_COLLECTION = RuleCollection(emptyMap(), emptyMap(), emptyList(), emptyList())

        fun empty(): ShieldEngine = ShieldEngine(
            EMPTY_COLLECTION, EMPTY_COLLECTION, EMPTY_COLLECTION, EMPTY_COLLECTION,
            EMPTY_COLLECTION, emptyList(), emptyList(), emptyList(), "", emptyMap(),
            emptyMap(), emptySet(), ScriptletRules.EMPTY, emptyList(), emptyList(), 0
        )

        /** Build an engine from the bundled filter list texts. */
        fun fromTexts(texts: List<String>): ShieldEngine {
            val builder = EngineBuilder()
            for (text in texts) {
                for (line in text.lineSequence()) builder.parseLine(line)
            }
            return builder.build()
        }

        // --------------------------------------------------------- URL tools

        fun cleanUrl(url: String): String {
            if (url.isBlank()) return url
            val lowerPrefix = if (url.length >= 8) url.substring(0, 8).lowercase(Locale.ROOT) else url.lowercase(Locale.ROOT)
            if (!lowerPrefix.startsWith("http://") && !lowerPrefix.startsWith("https://")) return url
            val hashIdx = url.indexOf('#')
            val beforeHash = if (hashIdx >= 0) url.substring(0, hashIdx) else url
            val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
            val qIdx = beforeHash.indexOf('?')
            if (qIdx < 0) return url
            val base = beforeHash.substring(0, qIdx)
            val query = beforeHash.substring(qIdx + 1)
            if (query.isEmpty()) return url
            val parts = query.split('&')
            val kept = ArrayList<String>(parts.size)
            var changed = false
            for (part in parts) {
                if (part.isEmpty()) {
                    changed = true
                    continue
                }
                val rawKey = part.substringBefore('=')
                val key = decodeQueryKey(rawKey).lowercase(Locale.ROOT)
                if (isTrackingKey(key)) {
                    changed = true
                } else {
                    kept.add(part)
                }
            }
            if (!changed) return url
            val rebuilt = if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
            return rebuilt + fragment
        }

        private fun isTrackingKey(key: String): Boolean {
            if (key.isEmpty()) return false
            if (key in TRACKING_KEYS) return true
            for (prefix in TRACKING_PREFIXES) if (key.startsWith(prefix)) return true
            return false
        }

        private fun decodeQueryKey(raw: String): String {
            if (raw.indexOf('%') < 0 && raw.indexOf('+') < 0) return raw
            val out = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '+') {
                    out.append(' ')
                    i++
                } else if (c == '%' && i + 2 < raw.length) {
                    val hi = hexVal(raw[i + 1])
                    val lo = hexVal(raw[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        out.append(((hi shl 4) or lo).toChar())
                        i += 3
                    } else {
                        out.append(c)
                        i++
                    }
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }

        private fun hexVal(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        internal fun parseHttpUrl(raw: String): UrlParts? {
            val url = raw.trim().lowercase(Locale.ROOT)
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null
            val schemeEnd = url.indexOf("://")
            if (schemeEnd < 0) return null
            var start = schemeEnd + 3
            if (start >= url.length) return null
            var authorityEnd = start
            while (authorityEnd < url.length) {
                val c = url[authorityEnd]
                if (c == '/' || c == '?' || c == '#') break
                authorityEnd++
            }
            if (authorityEnd == start) return null
            val at = url.lastIndexOf('@', authorityEnd - 1)
            if (at >= start) start = at + 1
            var hostEnd: Int
            if (url[start] == '[') {
                val close = url.indexOf(']', start)
                hostEnd = if (close in start until authorityEnd) close + 1 else authorityEnd
            } else {
                hostEnd = start
                while (hostEnd < authorityEnd && url[hostEnd] != ':') hostEnd++
            }
            if (hostEnd <= start) return null
            var host = url.substring(start, hostEnd)
            if (host.endsWith(".")) host = host.dropLast(1)
            if (host.isEmpty()) return null
            return UrlParts(url, host, hostEnd)
        }

        private fun siteKey(host: String): String {
            if (host.isEmpty()) return ""
            if (host.startsWith("[") || host.indexOf(':') >= 0) return host
            var allDigitsAndDots = true
            for (c in host) {
                if (c != '.' && c !in '0'..'9') {
                    allDigitsAndDots = false
                    break
                }
            }
            if (allDigitsAndDots) return host
            val parts = host.split('.')
            if (parts.size <= 2) return host
            val lastTwo = parts[parts.size - 2] + "." + parts[parts.size - 1]
            if (lastTwo in SECOND_LEVEL_SUFFIXES) {
                return parts[parts.size - 3] + "." + lastTwo
            }
            return lastTwo
        }

        private fun requestTypeMask(url: String, headers: Map<String, String>?, isMainFrame: Boolean): Int {
            if (isMainFrame) return TYPE_DOCUMENT
            if (headers != null && headers.isNotEmpty()) {
                val dest = headerValue(headers, "sec-fetch-dest")
                if (!dest.isNullOrEmpty()) {
                    val mapped = mapDest(dest.lowercase(Locale.ROOT))
                    if (mapped != 0) return mapped
                }
                val accept = headerValue(headers, "accept")
                if (!accept.isNullOrEmpty()) {
                    val mapped = mapAccept(accept.lowercase(Locale.ROOT))
                    if (mapped != 0) return mapped
                }
            }
            val ext = extensionOf(url)
            if (ext.isNotEmpty()) {
                when (ext) {
                    "js", "mjs", "cjs" -> return TYPE_SCRIPT
                    "css" -> return TYPE_STYLESHEET
                    "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif", "apng" -> return TYPE_IMAGE
                    "woff", "woff2", "ttf", "otf", "eot" -> return TYPE_FONT
                    "mp4", "m4v", "webm", "mp3", "ogg", "wav", "m4a", "aac", "flac", "m3u8", "ts" -> return TYPE_MEDIA
                    "swf" -> return TYPE_OBJECT
                    "html", "htm" -> return TYPE_SUBDOCUMENT
                    "json", "xml" -> return TYPE_XHR
                }
            }
            return TYPE_UNKNOWN
        }

        private fun headerValue(headers: Map<String, String>, name: String): String? {
            for ((k, v) in headers) {
                if (k.equals(name, ignoreCase = true)) return v
            }
            return null
        }

        private fun mapDest(dest: String): Int = when (dest) {
            "document" -> TYPE_DOCUMENT
            "iframe", "frame", "fencedframe" -> TYPE_SUBDOCUMENT
            "script", "worker", "sharedworker", "serviceworker" -> TYPE_SCRIPT
            "style" -> TYPE_STYLESHEET
            "image" -> TYPE_IMAGE
            "font" -> TYPE_FONT
            "audio", "video", "track" -> TYPE_MEDIA
            "object", "embed" -> TYPE_OBJECT
            "empty" -> TYPE_XHR
            "manifest", "report", "other" -> TYPE_OTHER
            else -> 0
        }

        private fun mapAccept(accept: String): Int {
            if (accept.startsWith("image/")) return TYPE_IMAGE
            if (accept.contains("text/css")) return TYPE_STYLESHEET
            if (accept.contains("font/") || accept.contains("application/font")) return TYPE_FONT
            if (accept.contains("javascript") || accept.contains("ecmascript")) return TYPE_SCRIPT
            if (accept.startsWith("audio/") || accept.startsWith("video/") || accept.contains("mpegurl")) return TYPE_MEDIA
            if (accept.contains("application/json")) return TYPE_XHR
            if (accept.contains("text/html")) return TYPE_SUBDOCUMENT
            if (accept.contains("application/xhtml")) return TYPE_SUBDOCUMENT
            return 0
        }

        private fun extensionOf(urlLower: String): String {
            var start = urlLower.indexOf("://")
            start = if (start >= 0) start + 3 else 0
            val q = urlLower.indexOf('?', start)
            val h = urlLower.indexOf('#', start)
            var end = urlLower.length
            if (q >= 0 && q < end) end = q
            if (h >= 0 && h < end) end = h
            val slash = urlLower.lastIndexOf('/', end - 1)
            if (slash < start) return ""
            val dot = urlLower.lastIndexOf('.', end - 1)
            if (dot <= slash || dot >= end - 1) return ""
            return urlLower.substring(dot + 1, end)
        }

        private fun hostMatchesDomain(host: String, domain: String): Boolean {
            if (host.isEmpty() || domain.isEmpty()) return false
            if (domain.endsWith(".*")) {
                val base = domain.dropLast(2)
                val prefix = base + "."
                return host == base || host.startsWith(prefix)
            }
            if (host == domain) return true
            val offset = host.length - domain.length
            return offset > 1 && host.endsWith(domain) && host[offset - 1] == '.'
        }

        private fun matchesAnyDomain(host: String, domains: Array<String>): Boolean {
            for (d in domains) if (hostMatchesDomain(host, d)) return true
            return false
        }

        private inline fun forEachHostSuffix(host: String, action: (String) -> Unit) {
            var h = host
            if (h.isEmpty()) return
            while (true) {
                action(h)
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
                if (h.isEmpty()) break
            }
        }
    }
}

// -------------------------------------------------------------- file helpers

private val selectorsWithBlockCharacters = Regex("[{}\\r\\n]")

private fun appendSelectors(sb: StringBuilder, selectors: Iterable<String>) {
    val chunk = StringBuilder()
    var chunkCount = 0
    for (selector in selectors) {
        if (selector.isEmpty()) continue
        if (selectorsWithBlockCharacters.containsMatchIn(selector)) continue
        if (isSimpleSelector(selector)) {
            if (chunkCount > 0) chunk.append(',')
            chunk.append(selector)
            chunkCount++
            if (chunkCount >= 256) {
                sb.append(chunk).append("{display:none!important}\n")
                chunk.setLength(0)
                chunkCount = 0
            }
        } else {
            sb.append(selector).append("{display:none!important}\n")
        }
    }
    if (chunkCount > 0) {
        sb.append(chunk).append("{display:none!important}\n")
    }
}

private fun isSimpleSelector(selector: String): Boolean {
    if (selector.length < 2) return false
    val first = selector[0]
    if (first != '.' && first != '#') return false
    for (i in 1 until selector.length) {
        val c = selector[i]
        if (!(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-')) return false
    }
    return true
}

private fun optionsMatch(options: RuleOptions, info: RequestInfo): Boolean {
    if (options.typeMask == 0 || (options.typeMask and info.typeMask) == 0) return false
    if (options.thirdPartyOnly && !info.thirdParty) return false
    if (options.firstPartyOnly && info.thirdParty) return false
    val domains = options.domains
    if (domains != null && !domains.matches(info.pageHost)) return false
    return true
}

// ---------------------------------------------------------------- data types

internal class UrlParts(val url: String, val host: String, val hostEnd: Int)

internal class RequestInfo(
    val url: String,
    val host: String,
    val hostEnd: Int,
    val pageHost: String,
    val thirdParty: Boolean,
    val typeMask: Int
)

internal class RemoveParamSpec(
    val param: String?,
    val negated: Boolean = false,
    val regex: Pattern? = null
)

internal class RemoveParamRule(
    val matcher: CompiledMatcher,
    val options: RuleOptions,
    val spec: RemoveParamSpec
)

internal class RuleOptions(
    val typeMask: Int = ShieldEngine.ALL_TYPES,
    val thirdPartyOnly: Boolean = false,
    val firstPartyOnly: Boolean = false,
    val important: Boolean = false,
    val domains: DomainConstraint? = null,
    val explicitDocument: Boolean = false,
    val elemHide: Boolean = false,
    val genericHide: Boolean = false,
    val specificHide: Boolean = false,
    val removeParam: RemoveParamSpec? = null
)

// --------------------------------------------------------------- scriptlets

data class ScriptletCall(val name: String, val args: List<String>)

internal class ScriptletEntry(
    val call: ScriptletCall,
    val positives: Array<String>,
    val negatives: Array<String>
) {
    fun matches(host: String): Boolean {
        for (n in negatives) if (hostMatchesDomain(host, n)) return false
        if (positives.isEmpty()) return true
        for (p in positives) if (hostMatchesDomain(host, p)) return true
        return false
    }
}

internal class ScriptletRules(
    private val generic: List<ScriptletEntry>,
    private val byDomain: Map<String, List<ScriptletEntry>>,
    private val genericExceptions: List<ScriptletCall>,
    private val exceptionsByDomain: Map<String, List<ScriptletCall>>
) {
    val isEmpty: Boolean = generic.isEmpty() && byDomain.isEmpty()

    fun callsFor(host: String): List<ScriptletCall> {
        if (isEmpty) return emptyList()
        val out = ArrayList<ScriptletCall>()
        val seen = HashSet<String>()
        fun addEntry(entry: ScriptletEntry) {
            if (!entry.matches(host)) return
            val key = callKey(entry.call)
            if (key in seen) return
            seen.add(key)
            out.add(entry.call)
        }
        for (entry in generic) addEntry(entry)
        if (byDomain.isNotEmpty() && host.isNotEmpty()) {
            var h = host
            while (h.isNotEmpty()) {
                val list = byDomain[h]
                if (list != null) for (entry in list) addEntry(entry)
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
        }
        if (out.isEmpty()) return emptyList()
        val exceptions = ArrayList<ScriptletCall>()
        exceptions.addAll(genericExceptions)
        if (exceptionsByDomain.isNotEmpty() && host.isNotEmpty()) {
            var h = host
            while (h.isNotEmpty()) {
                val list = exceptionsByDomain[h]
                if (list != null) exceptions.addAll(list)
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
        }
        if (exceptions.isEmpty()) return out.take(MAX_CALLS)
        val filtered = out.filter { call -> exceptions.none { matchesException(it, call) } }
        return filtered.take(MAX_CALLS)
    }

    private fun matchesException(exception: ScriptletCall, call: ScriptletCall): Boolean {
        if (exception.name.isEmpty()) return true
        if (!exception.name.equals(call.name, ignoreCase = true)) return false
        if (exception.args.isEmpty()) return true
        return exception.args == call.args
    }

    private fun callKey(call: ScriptletCall): String =
        call.name.lowercase(Locale.ROOT) + "\u0000" + call.args.joinToString("\u0001")

    companion object {
        private const val MAX_CALLS = 48
        val EMPTY = ScriptletRules(emptyList(), emptyMap(), emptyList(), emptyMap())
    }
}

internal class DomainConstraint(
    val positive: Array<String>,
    val negative: Array<String>
) {
    fun matches(host: String): Boolean {
        for (n in negative) if (hostMatchesDomain(host, n)) return false
        if (positive.isEmpty()) return true
        if (host.isEmpty()) return false
        for (p in positive) if (hostMatchesDomain(host, p)) return true
        return false
    }
}

private fun hostMatchesDomain(host: String, domain: String): Boolean {
    if (host.isEmpty() || domain.isEmpty()) return false
    if (domain.endsWith(".*")) {
        val base = domain.dropLast(2)
        return host == base || host.startsWith(base + ".")
    }
    if (host == domain) return true
    val offset = host.length - domain.length
    return offset > 1 && host.endsWith(domain) && host[offset - 1] == '.'
}

private fun matchesDomain(host: String, domains: Array<String>): Boolean {
    for (d in domains) if (hostMatchesDomain(host, d)) return true
    return false
}

// ------------------------------------------------------------------- tokens

internal sealed class Tok {
    class Lit(val s: String) : Tok()
    object Star : Tok()
    object Sep : Tok()
}

private fun isSeparator(c: Char): Boolean {
    if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') return false
    return !(c == '_' || c == '-' || c == '.' || c == '%')
}

internal class UrlPattern(
    private val tokens: List<Tok>,
    private val firstLiteral: String,
    private val leftAnchored: Boolean
) {
    fun findIn(text: String, requireEnd: Boolean): Boolean {
        if (tokens.isEmpty()) return false
        if (leftAnchored) return matchAt(text, 0, requireEnd)
        if (firstLiteral.isNotEmpty()) {
            var from = 0
            while (true) {
                val idx = text.indexOf(firstLiteral, from)
                if (idx < 0) return false
                if (matchAt(text, idx, requireEnd)) return true
                from = idx + 1
            }
        }
        if (!requireEnd) {
            for (i in 0..text.length) {
                if (matchAt(text, i, false)) return true
            }
        } else {
            for (i in 0..text.length) {
                if (matchAt(text, i, true)) return true
            }
        }
        return false
    }

    fun matchFrom(text: String, start: Int, requireEnd: Boolean): Boolean = matchAt(text, start, requireEnd)

    private fun matchAt(text: String, start: Int, requireEnd: Boolean): Boolean {
        if (start < 0 || start > text.length) return false
        return matchTokens(text, 0, start, requireEnd)
    }

    private fun matchTokens(text: String, ti: Int, pos: Int, requireEnd: Boolean): Boolean {
        if (ti == tokens.size) return !requireEnd || pos == text.length
        when (val tok = tokens[ti]) {
            is Tok.Lit -> {
                val lit = tok.s
                if (pos + lit.length > text.length) return false
                if (!text.regionMatches(pos, lit, 0, lit.length)) return false
                return matchTokens(text, ti + 1, pos + lit.length, requireEnd)
            }
            is Tok.Sep -> {
                if (pos == text.length) return matchTokens(text, ti + 1, pos, requireEnd)
                if (!isSeparator(text[pos])) return false
                return matchTokens(text, ti + 1, pos + 1, requireEnd)
            }
            is Tok.Star -> {
                if (ti == tokens.size - 1 && !requireEnd) return true
                var p = pos
                while (p <= text.length) {
                    if (matchTokens(text, ti + 1, p, requireEnd)) return true
                    p++
                }
                return false
            }
        }
    }
}

private fun parseUrlPattern(pattern: String, leftAnchored: Boolean, rightAnchored: Boolean): UrlPattern? {
    val tokens = ArrayList<Tok>()
    val literal = StringBuilder()
    fun flush() {
        if (literal.isNotEmpty()) {
            tokens.add(Tok.Lit(literal.toString().lowercase(Locale.ROOT)))
            literal.setLength(0)
        }
    }
    val lower = pattern.lowercase(Locale.ROOT)
    for (c in lower) {
        when (c) {
            '*' -> {
                flush()
                if (tokens.isEmpty() || tokens[tokens.size - 1] !== Tok.Star) tokens.add(Tok.Star)
            }
            '^' -> {
                flush()
                tokens.add(Tok.Sep)
            }
            else -> literal.append(c)
        }
    }
    flush()
    if (tokens.isEmpty()) return null
    if (!leftAnchored && tokens.first() === Tok.Star) tokens.removeAt(0)
    if (!rightAnchored && tokens.isNotEmpty() && tokens.last() === Tok.Star) tokens.removeAt(tokens.size - 1)
    if (tokens.isEmpty()) return null
    val first = tokens.first()
    val firstLiteral = if (first is Tok.Lit) first.s else ""
    return UrlPattern(tokens, firstLiteral, leftAnchored)
}

// ------------------------------------------------------------- rule storage

internal class NetRule(val options: RuleOptions)
internal class HostPathRule(val pattern: UrlPattern, val rightAnchored: Boolean, val options: RuleOptions)
internal class GenericRule(val pattern: UrlPattern, val rightAnchored: Boolean, val options: RuleOptions)
internal class RegexRule(val regex: Pattern, val options: RuleOptions)

internal class RuleCollection(
    private val hostRules: Map<String, List<NetRule>>,
    private val hostPathRules: Map<String, List<HostPathRule>>,
    private val genericRules: List<GenericRule>,
    private val regexRules: List<RegexRule>
) {
    private val empty = hostRules.isEmpty() && hostPathRules.isEmpty() && genericRules.isEmpty() && regexRules.isEmpty()

    fun isEmpty(): Boolean = empty

    fun matches(info: RequestInfo): Boolean {
        if (empty) return false
        if (hostRules.isNotEmpty()) {
            var h = info.host
            while (h.isNotEmpty()) {
                val list = hostRules[h]
                if (list != null) {
                    for (i in list.indices) {
                        if (optionsMatch(list[i].options, info)) return true
                    }
                }
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
        }
        if (hostPathRules.isNotEmpty()) {
            var h = info.host
            while (h.isNotEmpty()) {
                val list = hostPathRules[h]
                if (list != null) {
                    for (i in list.indices) {
                        val rule = list[i]
                        if (optionsMatch(rule.options, info) &&
                            rule.pattern.matchFrom(info.url, info.hostEnd, rule.rightAnchored)
                        ) return true
                    }
                }
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
        }
        if (genericRules.isNotEmpty()) {
            for (i in genericRules.indices) {
                val rule = genericRules[i]
                if (optionsMatch(rule.options, info) &&
                    rule.pattern.findIn(info.url, rule.rightAnchored)
                ) return true
            }
        }
        if (regexRules.isNotEmpty()) {
            for (i in regexRules.indices) {
                val rule = regexRules[i]
                if (optionsMatch(rule.options, info) &&
                    rule.regex.matcher(info.url).find()
                ) return true
            }
        }
        return false
    }
}

private const val KIND_HOST = 0
private const val KIND_HOST_PATH = 1
private const val KIND_GENERIC = 2
private const val KIND_REGEX = 3

internal class CompiledMatcher(
    val kind: Int,
    val host: String = "",
    val pattern: UrlPattern? = null,
    val rightAnchored: Boolean = false,
    val regex: Pattern? = null
) {
    fun matches(info: RequestInfo): Boolean = when (kind) {
        KIND_HOST -> hostMatchesDomain(info.host, host)
        KIND_HOST_PATH -> hostMatchesDomain(info.host, host) &&
            pattern!!.matchFrom(info.url, info.hostEnd, rightAnchored)
        KIND_GENERIC -> pattern!!.findIn(info.url, rightAnchored)
        KIND_REGEX -> regex!!.matcher(info.url).find()
        else -> false
    }
}

internal class SpecificCosmetic(
    val selector: String,
    val negativeDomains: Array<String>
)

internal class NegativeOnlyCosmetic(
    val selector: String,
    val negativeDomains: Array<String>
)

internal class CosmeticExceptionRule(
    val matcher: CompiledMatcher,
    val options: RuleOptions
)

internal class RuleSetBuilder {
    private val hostRules = HashMap<String, MutableList<NetRule>>()
    private val hostPathRules = HashMap<String, MutableList<HostPathRule>>()
    private val genericRules = ArrayList<GenericRule>()
    private val regexRules = ArrayList<RegexRule>()

    fun add(matcher: CompiledMatcher, options: RuleOptions) {
        when (matcher.kind) {
            KIND_HOST -> hostRules.getOrPut(matcher.host) { ArrayList() }.add(NetRule(options))
            KIND_HOST_PATH -> hostPathRules.getOrPut(matcher.host) { ArrayList() }
                .add(HostPathRule(matcher.pattern!!, matcher.rightAnchored, options))
            KIND_GENERIC -> genericRules.add(GenericRule(matcher.pattern!!, matcher.rightAnchored, options))
            KIND_REGEX -> regexRules.add(RegexRule(matcher.regex!!, options))
        }
    }

    fun build(): RuleCollection {
        val hosts = if (hostRules.isEmpty()) emptyMap() else hostRules.mapValues { it.value as List<NetRule> }
        val paths = if (hostPathRules.isEmpty()) emptyMap() else hostPathRules.mapValues { it.value as List<HostPathRule> }
        return RuleCollection(hosts, paths, genericRules, regexRules)
    }
}

// ------------------------------------------------------------------ builder

internal class EngineBuilder {

    private val blocks = RuleSetBuilder()
    private val importantBlocks = RuleSetBuilder()
    private val exceptions = RuleSetBuilder()
    private val documentBlocks = RuleSetBuilder()
    private val documentExceptions = RuleSetBuilder()

    private val genericSelectors = LinkedHashSet<String>()
    private val genericExceptions = HashSet<String>()
    private val specificByDomain = HashMap<String, MutableList<SpecificCosmetic>>()
    private val hostExceptionSelectors = HashMap<String, MutableSet<String>>()
    private val negativeOnlyCosmetic = ArrayList<NegativeOnlyCosmetic>()
    private val cosmeticExceptions = ArrayList<CosmeticExceptionRule>()
    private val scriptletEntries = ArrayList<ScriptletEntry>()
    private val scriptletExceptionEntries = ArrayList<ScriptletEntry>()
    private val removeParamRules = ArrayList<RemoveParamRule>()
    private val removeParamExceptionRules = ArrayList<RemoveParamRule>()

    private val optionCache = HashMap<String, RuleOptions?>()
    private val domainCache = HashMap<String, DomainConstraint?>()

    private var ruleCount = 0

    fun parseLine(rawLine: String) {
        val line = rawLine.trim()
        if (line.isEmpty()) return
        if (line.startsWith("!") || line.startsWith("[")) return
        // Cosmetic filters (##, #@#, #?#, #$#, #%#, ...) come first so a
        // selector starting with '#' is never mistaken for a comment.
        var marker = ""
        var markerIdx = -1
        for (m in COSMETIC_MARKERS) {
            val i = line.indexOf(m)
            if (i >= 0 && (markerIdx < 0 || i < markerIdx || (i == markerIdx && m.length > marker.length))) {
                marker = m
                markerIdx = i
            }
        }
        if (markerIdx >= 0) {
            parseCosmetic(line.substring(0, markerIdx), marker, line.substring(markerIdx + marker.length))
            return
        }
        if (line.startsWith("#")) return
        parseNetworkLine(line)
    }

    private fun parseScriptlet(domainPart: String, body: String, isException: Boolean) {
        val call = parseScriptletCall(body) ?: return
        if (isException && call.name.isEmpty()) {
            // Domain-wide `#@#+js()` exception.
        } else if (!isException && call.name.isEmpty()) return
        val positives = ArrayList<String>()
        val negatives = ArrayList<String>()
        if (domainPart.isNotEmpty()) parseCosmeticDomains(domainPart, positives, negatives)
        val entry = ScriptletEntry(call, positives.toTypedArray(), negatives.toTypedArray())
        if (isException) scriptletExceptionEntries.add(entry) else scriptletEntries.add(entry)
    }

    private fun parseScriptletCall(body: String): ScriptletCall? {
        if (!body.startsWith("+js(")) return null
        var inner = body.substring(4)
        if (inner.endsWith(")")) inner = inner.dropLast(1)
        val rawArgs = splitScriptletArgs(inner)
        if (rawArgs.isEmpty()) {
            // `+js()` as an exception call is valid and matches everything.
            return ScriptletCall("", emptyList())
        }
        var name = rawArgs[0].trim().lowercase(Locale.ROOT)
        if (name.endsWith(".js")) name = name.dropLast(3)
        if (name.isEmpty()) return null
        val args = ArrayList<String>()
        for (i in 1 until rawArgs.size) {
            if (args.size >= 8) break
            args.add(cleanScriptletArg(rawArgs[i]))
        }
        return ScriptletCall(name, args)
    }

    private fun splitScriptletArgs(inner: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            if (c == '\\' && i + 1 < inner.length) {
                val next = inner[i + 1]
                if (next == ',' || next == '\\') {
                    cur.append(next)
                    i += 2
                    continue
                }
            }
            if (c == ',') {
                out.add(cur.toString())
                cur.setLength(0)
            } else {
                cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        if (out.size == 1 && out[0].trim().isEmpty()) return emptyList()
        return out
    }

    private fun cleanScriptletArg(raw: String): String {
        var a = raw.trim()
        if (a.length >= 2) {
            val first = a[0]
            val last = a[a.length - 1]
            if ((first == '\'' && last == '\'') || (first == '"' && last == '"')) {
                a = a.substring(1, a.length - 1)
            }
        }
        return a.take(400)
    }

    private fun parseCosmetic(rawDomains: String, marker: String, body: String) {
        if (body.isEmpty()) return
        val domainPart = rawDomains.trim()
        if ((marker == "##" || marker == "#@#") && body.startsWith("+js(")) {
            parseScriptlet(domainPart, body, marker == "#@#")
            return
        }
        if (marker == "##") {
            if (body.startsWith("+js(") || body.startsWith("^")) return
            if (domainPart.isEmpty()) {
                genericSelectors.add(body)
                return
            }
            val positives = ArrayList<String>()
            val negatives = ArrayList<String>()
            parseCosmeticDomains(domainPart, positives, negatives)
            if (positives.isEmpty()) {
                if (negatives.isNotEmpty()) {
                    negativeOnlyCosmetic.add(NegativeOnlyCosmetic(body, negatives.toTypedArray()))
                }
                return
            }
            val rule = SpecificCosmetic(body, negatives.toTypedArray())
            for (d in positives) {
                specificByDomain.getOrPut(d) { ArrayList() }.add(rule)
            }
            return
        }
        if (marker == "#@#") {
            if (domainPart.isEmpty()) {
                genericExceptions.add(body)
                return
            }
            val positives = ArrayList<String>()
            val negatives = ArrayList<String>()
            parseCosmeticDomains(domainPart, positives, negatives)
            for (d in positives) {
                hostExceptionSelectors.getOrPut(d) { HashSet() }.add(body)
            }
        }
        // Extended CSS (#?#), style (#$#), scriptlet (#%#, +js) filters are skipped.
    }

    private fun parseCosmeticDomains(
        value: String,
        positives: MutableList<String>,
        negatives: MutableList<String>
    ) {
        for (raw in value.split(',')) {
            var d = raw.trim().lowercase(Locale.ROOT)
            if (d.isEmpty()) continue
            if (d.startsWith("~")) {
                d = d.substring(1)
                if (d.isNotEmpty()) negatives.add(d)
            } else {
                positives.add(d)
            }
        }
    }

    private fun parseNetworkLine(line: String) {
        val isException = line.startsWith("@@")
        val rule = if (isException) line.substring(2) else line
        if (rule.isEmpty()) return
        var patternStr: String
        var optStr: String
        if (rule.startsWith("/")) {
            val lastSlash = rule.lastIndexOf('/')
            if (lastSlash > 0 && lastSlash + 1 < rule.length && rule[lastSlash + 1] == '$') {
                patternStr = rule.substring(0, lastSlash + 1)
                optStr = rule.substring(lastSlash + 2)
            } else if (lastSlash > 0 && lastSlash == rule.length - 1) {
                patternStr = rule
                optStr = ""
            } else {
                val di = rule.lastIndexOf('$')
                if (di > 0) {
                    patternStr = rule.substring(0, di)
                    optStr = rule.substring(di + 1)
                } else {
                    patternStr = rule
                    optStr = ""
                }
            }
        } else {
            // Options start at the first `$` for non-regex patterns; regex
            // option values (e.g. $removeparam=/^ref_$/) may contain `$`.
            val di = rule.indexOf('$')
            if (di > 0) {
                patternStr = rule.substring(0, di)
                optStr = rule.substring(di + 1)
            } else {
                patternStr = rule
                optStr = ""
            }
        }
        if (patternStr.isEmpty()) return
        val opts = parseOptions(optStr) ?: return
        val removeSpec = opts.removeParam
        if (removeSpec != null) {
            val matcher = compileMatcher(patternStr) ?: return
            val rule = RemoveParamRule(matcher, opts, removeSpec)
            if (isException) removeParamExceptionRules.add(rule) else removeParamRules.add(rule)
            ruleCount++
            return
        }
        val hasCosmeticFlag = opts.elemHide || opts.genericHide || opts.specificHide
        if (!isException && hasCosmeticFlag) return
        if (isException && hasCosmeticFlag) {
            val matcher = compileMatcher(patternStr) ?: return
            cosmeticExceptions.add(CosmeticExceptionRule(matcher, opts))
            if (opts.explicitDocument) documentExceptions.add(matcher, opts)
            ruleCount++
            return
        }
        val matcher = compileMatcher(patternStr) ?: return
        if (isException) {
            if (opts.explicitDocument) documentExceptions.add(matcher, opts)
            exceptions.add(matcher, opts)
            ruleCount++
            return
        }
        if (opts.explicitDocument) {
            documentBlocks.add(matcher, opts)
            val otherTypes = opts.typeMask and ShieldEngine.TYPE_DOCUMENT.inv() and ShieldEngine.ALL_TYPES
            if (otherTypes != 0) {
                if (opts.important) importantBlocks.add(matcher, opts) else blocks.add(matcher, opts)
            }
        } else {
            if (opts.important) importantBlocks.add(matcher, opts) else blocks.add(matcher, opts)
        }
        ruleCount++
    }

    private fun parseOptions(optStr: String): RuleOptions? {
        if (optStr.isEmpty()) return RuleOptions()
        if (optionCache.containsKey(optStr)) return optionCache[optStr]
        val parsed = parseOptionsUncached(optStr)
        optionCache[optStr] = parsed
        return parsed
    }

    private fun parseOptionsUncached(optStr: String): RuleOptions? {
        var included = 0
        var excluded = 0
        var positiveAll = false
        var hasRealType = false
        var sawPopup = false
        var thirdPartyOnly = false
        var firstPartyOnly = false
        var important = false
        var explicitDocument = false
        var domains: DomainConstraint? = null
        var elemHide = false
        var genericHide = false
        var specificHide = false
        var removeParam: RemoveParamSpec? = null

        for (rawToken in optStr.split(',')) {
            var token = rawToken.trim()
            if (token.isEmpty()) continue
            var neg = false
            if (token.startsWith("~")) {
                neg = true
                token = token.substring(1)
            }
            val eq = token.indexOf('=')
            val name = (if (eq >= 0) token.substring(0, eq) else token).lowercase(Locale.ROOT)
            val value = if (eq >= 0) token.substring(eq + 1) else ""
            when (name) {
                "script" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_SCRIPT else included = included or ShieldEngine.TYPE_SCRIPT
                }
                "image" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_IMAGE else included = included or ShieldEngine.TYPE_IMAGE
                }
                "stylesheet", "css" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_STYLESHEET else included = included or ShieldEngine.TYPE_STYLESHEET
                }
                "xmlhttprequest", "xhr" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_XHR else included = included or ShieldEngine.TYPE_XHR
                }
                "subdocument", "frame" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_SUBDOCUMENT else included = included or ShieldEngine.TYPE_SUBDOCUMENT
                }
                "document", "doc" -> {
                    hasRealType = true
                    if (neg) {
                        excluded = excluded or ShieldEngine.TYPE_DOCUMENT
                    } else {
                        included = included or ShieldEngine.TYPE_DOCUMENT
                        explicitDocument = true
                    }
                }
                "font" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_FONT else included = included or ShieldEngine.TYPE_FONT
                }
                "media" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_MEDIA else included = included or ShieldEngine.TYPE_MEDIA
                }
                "object" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_OBJECT else included = included or ShieldEngine.TYPE_OBJECT
                }
                "ping" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_PING else included = included or ShieldEngine.TYPE_PING
                }
                "websocket" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_WEBSOCKET else included = included or ShieldEngine.TYPE_WEBSOCKET
                }
                "other" -> {
                    hasRealType = true
                    if (neg) excluded = excluded or ShieldEngine.TYPE_OTHER else included = included or ShieldEngine.TYPE_OTHER
                }
                "all" -> {
                    hasRealType = true
                    if (neg) {
                        excluded = ShieldEngine.ALL_TYPES
                    } else {
                        positiveAll = true
                        explicitDocument = true
                    }
                }
                "popup", "popunder" -> {
                    if (!neg) sawPopup = true
                }
                "third-party", "3p" -> {
                    if (neg) firstPartyOnly = true else thirdPartyOnly = true
                }
                "first-party", "1p" -> {
                    if (neg) thirdPartyOnly = true else firstPartyOnly = true
                }
                "important" -> {
                    if (!neg) important = true
                }
                "badfilter" -> return null
                "domain", "from" -> {
                    if (!neg && value.isNotEmpty()) {
                        val key = value.lowercase(Locale.ROOT)
                        val dc = if (domainCache.containsKey(key)) {
                            domainCache[key]
                        } else {
                            parseDomains(key).also { domainCache[key] = it }
                        }
                        if (dc != null) {
                            domains = if (domains == null) dc else DomainConstraint(
                                domains.positive + dc.positive,
                                domains.negative + dc.negative
                            )
                        }
                    } else if (neg) {
                        return null
                    }
                }
                "elemhide", "ehide" -> {
                    if (!neg) elemHide = true
                }
                "generichide", "ghide" -> {
                    if (!neg) genericHide = true
                }
                "specifichide", "shide" -> {
                    if (!neg) specificHide = true
                }
                "removeparam" -> {
                    if (neg) return null
                    val v = value.trim()
                    removeParam = when {
                        v.isEmpty() -> RemoveParamSpec(null)
                        v.startsWith("~") && v.length > 1 ->
                            RemoveParamSpec(v.substring(1).lowercase(Locale.ROOT), true)
                        v.length > 2 && v.startsWith("/") && v.endsWith("/") -> {
                            try {
                                RemoveParamSpec(null, false, Pattern.compile(
                                    v.substring(1, v.length - 1), Pattern.CASE_INSENSITIVE
                                ))
                            } catch (_: PatternSyntaxException) {
                                return null
                            }
                        }
                        else -> RemoveParamSpec(v.lowercase(Locale.ROOT))
                    }
                }
                // Unsupported modifiers are skipped (the whole rule is ignored)
                // rather than applied with broader meaning than intended, so
                // they can never cause false blocks of legitimate resources.
                "csp", "replace", "rewrite", "urlskip", "uritransform",
                "permissions", "cookie", "header", "redirect", "redirect-rule",
                "denyallow", "method", "to", "strict1p", "strict3p", "ipaddress",
                "webrtc", "empty", "mp4", "noop", "nooptext", "noopjs", "noopgif",
                "noopmp4", "inline-script", "inline-font" -> return null
                // Purely cosmetic matching modifiers; harmless to ignore.
                "match-case", "dont-vary", "cname", "reason" -> Unit
                else -> return null
            }
        }
        if (sawPopup && !hasRealType) return null
        if (thirdPartyOnly && firstPartyOnly) return null
        var typeMask = when {
            positiveAll -> ShieldEngine.ALL_TYPES
            included == 0 -> ShieldEngine.ALL_TYPES
            else -> included
        }
        typeMask = typeMask and excluded.inv() and ShieldEngine.ALL_TYPES
        if (typeMask == 0) return null
        return RuleOptions(
            typeMask = typeMask,
            thirdPartyOnly = thirdPartyOnly,
            firstPartyOnly = firstPartyOnly,
            important = important,
            domains = domains,
            explicitDocument = explicitDocument,
            elemHide = elemHide,
            genericHide = genericHide,
            specificHide = specificHide,
            removeParam = removeParam
        )
    }

    private fun parseDomains(value: String): DomainConstraint? {
        val positives = ArrayList<String>()
        val negatives = ArrayList<String>()
        for (raw in value.split('|')) {
            var d = raw.trim().lowercase(Locale.ROOT)
            if (d.isEmpty()) continue
            if (d.startsWith("~")) {
                d = d.substring(1)
                if (d.isNotEmpty()) negatives.add(d)
            } else {
                positives.add(d)
            }
        }
        if (positives.isEmpty() && negatives.isEmpty()) return null
        return DomainConstraint(positives.toTypedArray(), negatives.toTypedArray())
    }

    private fun compileMatcher(rawPattern: String): CompiledMatcher? {
        var pattern = rawPattern.trim()
        if (pattern.isEmpty()) return null
        // Regex rule: /.../ (evaluated case-insensitively like ABP).
        if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) {
            val body = pattern.substring(1, pattern.length - 1)
            return try {
                CompiledMatcher(KIND_REGEX, regex = Pattern.compile(body, Pattern.CASE_INSENSITIVE))
            } catch (_: PatternSyntaxException) {
                null
            }
        }
        var rightAnchored = false
        if (pattern.endsWith("|")) {
            rightAnchored = true
            pattern = pattern.substring(0, pattern.length - 1)
            if (pattern.isEmpty()) return null
        }
        if (pattern.startsWith("||")) {
            val rest = pattern.substring(2).lowercase(Locale.ROOT)
            if (rest.isEmpty()) return null
            var i = 0
            while (i < rest.length) {
                val c = rest[i]
                if (c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '-' || c == '_') i++ else break
            }
            val hostPart = rest.substring(0, i)
            val remainder = rest.substring(i)
            if (isValidHostPattern(hostPart)) {
                if (remainder.isEmpty() || remainder == "^") {
                    return CompiledMatcher(KIND_HOST, host = hostPart)
                }
                val tok = parseUrlPattern(remainder, false, rightAnchored) ?: return null
                return CompiledMatcher(
                    KIND_HOST_PATH, host = hostPart, pattern = tok, rightAnchored = rightAnchored
                )
            }
            // Wildcard in the host part (e.g. ||google.*/pagead/...): search the
            // pattern anywhere in the URL so it still matches the host.
            val tok = parseUrlPattern(rest, false, rightAnchored) ?: return null
            return CompiledMatcher(KIND_GENERIC, pattern = tok, rightAnchored = rightAnchored)
        }
        var leftAnchored = false
        if (pattern.startsWith("|")) {
            leftAnchored = true
            pattern = pattern.substring(1)
            if (pattern.isEmpty()) return null
        }
        val tok = parseUrlPattern(pattern, leftAnchored, rightAnchored) ?: return null
        return CompiledMatcher(KIND_GENERIC, pattern = tok, rightAnchored = rightAnchored)
    }

    private fun isValidHostPattern(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host.startsWith(".") || host.endsWith(".")) return false
        if (host.startsWith("-") || host.endsWith("-")) return false
        if (host.contains("..")) return false
        return true
    }

    fun build(): ShieldEngine {
        val filteredGeneric = ArrayList<String>(genericSelectors.size)
        for (selector in genericSelectors) {
            if (selector !in genericExceptions) filteredGeneric.add(selector)
        }
        val genericCssBuilder = StringBuilder(filteredGeneric.size * 22)
        appendSelectors(genericCssBuilder, filteredGeneric)
        val genericCss = genericCssBuilder.toString()

        val specificMap = HashMap<String, List<SpecificCosmetic>>(specificByDomain.size)
        for ((domain, list) in specificByDomain) specificMap[domain] = list

        val hostExceptions = HashMap<String, Set<String>>(hostExceptionSelectors.size)
        for ((domain, set) in hostExceptionSelectors) hostExceptions[domain] = set

        val genericScriptlets = ArrayList<ScriptletEntry>()
        val scriptletsByDomain = HashMap<String, MutableList<ScriptletEntry>>()
        for (entry in scriptletEntries) {
            if (entry.positives.isEmpty()) {
                genericScriptlets.add(entry)
            } else {
                for (d in entry.positives) scriptletsByDomain.getOrPut(d) { ArrayList() }.add(entry)
            }
        }
        val genericScriptletExceptions = ArrayList<ScriptletCall>()
        val scriptletExceptionsByDomain = HashMap<String, MutableList<ScriptletCall>>()
        for (entry in scriptletExceptionEntries) {
            if (entry.positives.isEmpty()) {
                genericScriptletExceptions.add(entry.call)
            } else {
                for (d in entry.positives) {
                    scriptletExceptionsByDomain.getOrPut(d) { ArrayList() }.add(entry.call)
                }
            }
        }
        val scriptletRules = if (scriptletEntries.isEmpty()) ScriptletRules.EMPTY else ScriptletRules(
            genericScriptlets,
            scriptletsByDomain,
            genericScriptletExceptions,
            scriptletExceptionsByDomain
        )

        return ShieldEngine(
            blocks = blocks.build(),
            importantBlocks = importantBlocks.build(),
            exceptions = exceptions.build(),
            documentBlocks = documentBlocks.build(),
            documentExceptions = documentExceptions.build(),
            cosmeticExceptions = cosmeticExceptions,
            genericSelectors = filteredGeneric,
            negativeOnlyCosmetic = negativeOnlyCosmetic,
            genericCss = genericCss,
            specificByDomain = specificMap,
            hostExceptionSelectors = hostExceptions,
            genericExceptionSelectors = genericExceptions,
            scriptletRules = scriptletRules,
            removeParams = removeParamRules,
            removeParamExceptions = removeParamExceptionRules,
            ruleCount = ruleCount +
                filteredGeneric.size +
                specificByDomain.values.sumOf { it.size } +
                negativeOnlyCosmetic.size +
                scriptletEntries.size +
                removeParamRules.size +
                removeParamExceptionRules.size
        )
    }

    companion object {
        private val COSMETIC_MARKERS = arrayOf(
            "#@$#", "#@?#", "#$?#", "#@#", "#?#", "#$#", "#%#", "##"
        )
    }
}
