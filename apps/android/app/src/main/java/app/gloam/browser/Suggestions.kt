package app.gloam.browser

/**
 * One row in the omnibox / home search suggestion list: either the
 * continue/search (or open address) row or a history match.
 */
data class OmniboxSuggestion(
    val label: String,
    val detail: String,
    val value: String,
    val isSearch: Boolean
)

/**
 * History-backed suggestions shared by the native omnibox panel and the
 * start-page search field. Pure Kotlin so it is unit-testable on the JVM.
 * Callers pass an empty history list for private tabs/windows, so private
 * browsing never surfaces saved history.
 */
object Suggestions {

    fun build(
        query: String,
        engineLabel: String,
        history: List<Triple<String, String, Long>>,
        limit: Int = 7
    ): List<OmniboxSuggestion> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val lower = q.lowercase()
        val tokens = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val looksLikeUrl = !q.contains(' ') && (
            q.startsWith("http://", ignoreCase = true) ||
                q.startsWith("https://", ignoreCase = true) ||
                q.contains('.')
            )
        val first = if (looksLikeUrl) {
            OmniboxSuggestion("Open $q", "Go to address", q, false)
        } else {
            OmniboxSuggestion(
                "Search $engineLabel for \u201C$q\u201D",
                "Continue with this search",
                q,
                true
            )
        }

        data class Hit(val score: Int, val index: Int, val entry: Triple<String, String, Long>)

        val scored = ArrayList<Hit>()
        for ((index, entry) in history.withIndex()) {
            val (url, rawTitle, _) = entry
            val title = rawTitle.lowercase()
            val urlLower = url.lowercase()
            val host = hostOf(url).lowercase()
            if (!tokens.all { title.contains(it) || urlLower.contains(it) }) continue
            var score = 1
            if (title.startsWith(lower) || host.startsWith(lower) || urlLower.startsWith(lower)) score += 6
            if (host == lower || title == lower) score += 4
            val wordHit = tokens.all { token ->
                title.split(Regex("[^a-z0-9]+")).any { it.startsWith(token) } ||
                    host.split('.').any { it.startsWith(token) } ||
                    urlLower.contains("$token.")
            }
            if (wordHit) score += 3
            if (title.contains(lower) || host.contains(lower)) score += 2
            scored.add(Hit(score, index, entry))
        }
        scored.sortWith(compareByDescending<Hit> { it.score }.thenBy { it.index })

        val out = ArrayList<OmniboxSuggestion>(limit + 1)
        out.add(first)
        for (hit in scored.take(limit.coerceAtLeast(0))) {
            val (url, rawTitle, _) = hit.entry
            val title = rawTitle.trim().ifEmpty { hostOf(url) }
            out.add(OmniboxSuggestion(title, url, url, false))
        }
        return out
    }

    /** Small dependency-free host extractor (matches Shield.hostOf for http(s)). */
    fun hostOf(url: String): String {
        var rest = url.trim()
        val scheme = rest.indexOf("://")
        if (scheme >= 0) rest = rest.substring(scheme + 3)
        val cut = rest.indexOfAny(charArrayOf('/', '?', '#'))
        var host = if (cut >= 0) rest.substring(0, cut) else rest
        val at = host.lastIndexOf('@')
        if (at >= 0) host = host.substring(at + 1)
        // Strip port unless this is an IPv6 literal.
        if (!host.startsWith("[")) {
            val colon = host.indexOf(':')
            if (colon >= 0) host = host.substring(0, colon)
        }
        host = host.lowercase().trimEnd('.')
        if (host.startsWith("www.")) host = host.substring(4)
        return host
    }
}
