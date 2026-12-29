package app.gloam.browser

import android.net.Uri

/**
 * Interim Gloam Shield for the Android WebView build.
 *
 * This is a request-level blocker for well-known ad / tracker / telemetry
 * domains and common tracking URL parameters. The full Gloam Shield suite
 * (adblock-rust with EasyList, EasyPrivacy, uBlock Origin, Peter Lowe, Gloam
 * Base and Brave scriptlets — the same engine as Gloam for Windows) lands with
 * the native engine adapter in a later milestone; until then this keeps the
 * loudest trackers off the page without a native dependency.
 *
 * `cleanUrl` strips tracking parameters (utm_*, fbclid, gclid, etc.) from
 * navigations, matching Gloam for Windows behaviour.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object Shield {

    /** Ad / tracker / analytics domains blocked at the request level. */
    private val BLOCKED_DOMAINS = setOf(
        // General ad servers
        "doubleclick.net", "googlesyndication.com", "googletagservices.com",
        "adsystem.com", "amazon-adsystem.com", "adnxs.com", "rubiconproject.com",
        "openx.net", "pubmatic.com", "rubicon.com", "casalemedia.com",
        "advertising.com", "adbloomberg.com", "adsafeprotected.com", "ad-score.com",
        "adsymptotic.com", "bidswitch.net", "mathtag.com", "mediamath.com",
        "outbrain.com", "taboola.com", "revcontent.com", "vollsey.com",
        // Trackers / analytics
        "googletagmanager.com", "google-analytics.com", "analytics.google.com",
        "doubleclick.net", "googleadservices.com", "stats.g.doubleclick.net",
        "facebook.net", "connect.facebook.net", "facebook.com", "fbcdn.net",
        "scorecardresearch.com", "quantserve.com", "chartbeat.com", "parsely.com",
        "hotjar.com", "crazyegg.com", "mouseflow.com", "clicktale.net",
        "mixpanel.com", "amplitude.com", "segment.io", "segment.com", "segmentapi.com",
        "branch.io", "appsflyer.com", "adjust.com", "tenjin.io", "kochava.com",
        "clevertap.com", "moengage.com", "airship.com", "onesignal.com",
        "bat.bing.com", "clarity.ms", "decibelinsight.net", "loggly.com",
        "google-adservice.com", "adservice.google.com", "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com", "s0.2mdn.net", "adsrvr.org", "bluekai.com",
        "demdex.net", "everesttech.net", "blueprint.com", "ads.com",
        // Social trackers / embeds that phone home
        "platform.twitter.com", "platform.linkedin.com", "addthis.com",
        "servedbyopenx.com", "static.addtoany.com",
        // Cryptominers / malvertising
        "coinhive.com", "coin-have.com", "authedmine.com", "crypto-webminer.com"
    )

    /** URL parameter names stripped from navigations. */
    private val TRACKING_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "utm_id", "utm_cid", "utm_name", "utm_reader", "utm_referrer", "utm_social",
        "fbclid", "gclid", "dclid", "msclkid", "twclid", "igshid", "yclid",
        "mc_cid", "mc_eid", "_ga", "_gl", "gbraid", "wbraid", "ref", "referrer",
        "vero", "mkt_tok", "s_kwcid", "ef_id", "epik", "piwik", "matomo",
        "cmpuls", "ncid", "sfmc_id", "trk_contact", "trk_msg", "trk_module",
        "trk_sess", "trk_subline", "trk_term"
    )

    private val TRACKING_PARAM_PREFIXES = listOf("utm_", "pk_=", "piwik_", "matomo_")

    /** True when a request URL should be blocked by the interim shield. */
    fun shouldBlock(url: String): Boolean {
        if (url.isBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase() ?: "" }.getOrDefault("")
        if (host.isEmpty()) return false
        return BLOCKED_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    /**
     * Strip known tracking parameters from a URL. Returns the original URL
     * unchanged when there is nothing to clean or the URL cannot be parsed.
     */
    fun cleanUrl(url: String): String {
        if (url.isBlank()) return url
        return try {
            val uri = Uri.parse(url)
            val query = uri.query ?: return url
            val pairs = query.split("&")
            val kept = ArrayList<String>(pairs.size)
            var changed = false
            for (pair in pairs) {
                if (pair.isBlank()) continue
                val name = pair.substringBefore("=", pair).lowercase()
                val drop = name in TRACKING_PARAMS ||
                    TRACKING_PARAM_PREFIXES.any { name.startsWith(it.trimEnd('=')) }
                if (drop) changed = true else kept.add(pair)
            }
            if (!changed) return url
            val built = uri.buildUpon().encodedQuery(kept.joinToString("&")).build()
            built.toString()
        } catch (_: Exception) {
            url
        }
    }

    /** Host of a URL, lowercased, for display. */
    fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host?.lowercase() ?: url }.getOrDefault(url)
}
