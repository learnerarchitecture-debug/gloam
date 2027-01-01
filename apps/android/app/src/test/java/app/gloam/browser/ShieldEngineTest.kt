package app.gloam.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JVM tests for the Android Shield filter engine: synthetic rule semantics
 * plus smoke tests against the real bundled filter lists.
 */
class ShieldEngineTest {

    private val listNames = arrayOf(
        "gloam-base.txt", "peter-lowe.txt", "easylist.txt",
        "easyprivacy.txt", "ublock-filters.txt", "ublock-privacy.txt"
    )

    private fun assetDir(): File {
        val candidates = arrayOf(
            File("src/main/assets/shield"),
            File("apps/android/app/src/main/assets/shield")
        )
        return candidates.first { it.isDirectory }
    }

    private fun realEngine(): ShieldEngine {
        val dir = assetDir()
        val texts = listNames.map { File(dir, it).readText() }
        return ShieldEngine.fromTexts(texts)
    }

    private fun engine(vararg lines: String): ShieldEngine =
        ShieldEngine.fromTexts(lines.toList())

    @Test
    fun cleanUrlMatchesWindowsTrackingList() {
        assertEquals(
            "https://example.com/page?keep=1#frag",
            ShieldEngine.cleanUrl(
                "https://example.com/page?utm_source=x&keep=1&fbclid=abc&gclid=9#frag"
            )
        )
        assertEquals(
            "https://example.com/search?q=shoes&ref=menu",
            ShieldEngine.cleanUrl("https://example.com/search?q=shoes&ref=menu")
        )
        assertEquals(
            "https://example.com/",
            ShieldEngine.cleanUrl("https://example.com/?utm_medium=a&utm_campaign=b")
        )
        assertEquals(
            "https://example.com/a?x=1",
            ShieldEngine.cleanUrl("https://example.com/a?x=1")
        )
        assertEquals(
            "https://example.com/p?ok=2",
            ShieldEngine.cleanUrl("https://example.com/p?UTM_Source=1&ok=2")
        )
    }

    @Test
    fun documentRulesNeverBlockOrdinaryMainFrames() {
        val e = engine(
            "||ads.example^\$document",
            "||tracker.example^",
            "@@||allowed-ads.example^\$document",
            "||allowed-ads.example^\$document",
            "||sub.example^\$subdocument"
        )
        assertTrue(e.shouldBlockRequest("https://ads.example/landing", "", true))
        assertFalse(e.shouldBlockRequest("https://allowed-ads.example/", "", true))
        // An ordinary network rule must never block a top-level page.
        assertFalse(e.shouldBlockRequest("https://tracker.example/", "", true))
        assertTrue(e.shouldBlockRequest("https://tracker.example/pixel.js", "https://site.example/", false))
        // Subdocument-only rule does not block a main frame.
        assertFalse(e.shouldBlockRequest("https://sub.example/", "", true))
        assertTrue(e.shouldBlockRequest("https://sub.example/frame.html", "https://site.example/", false))
    }

    @Test
    fun optionsRespectThirdPartyDomainTypeAndImportant() {
        val e = engine(
            "||cdn.example^\$third-party,script",
            "||widget.example^\$domain=news.example|~skip.news.example",
            "||pixel.example^\$image",
            "@@||reset.example^\$script",
            "||reset.example^\$script,important"
        )
        assertTrue(e.shouldBlockRequest("https://cdn.example/a.js", "https://site.example/", false))
        assertFalse(e.shouldBlockRequest("https://cdn.example/a.js", "https://cdn.example/", false))
        assertFalse(e.shouldBlockRequest("https://cdn.example/a.png", "https://site.example/", false))

        assertTrue(e.shouldBlockRequest("https://widget.example/x.js", "https://news.example/", false))
        assertFalse(e.shouldBlockRequest("https://widget.example/x.js", "https://other.example/", false))
        assertFalse(e.shouldBlockRequest("https://widget.example/x.js", "https://skip.news.example/", false))

        assertTrue(e.shouldBlockRequest("https://pixel.example/p.gif", "https://site.example/", false))
        assertFalse(e.shouldBlockRequest("https://pixel.example/p.js", "https://site.example/", false))

        // @@ exception normally wins, but $important block beats it.
        assertTrue(e.shouldBlockRequest("https://reset.example/a.js", "https://site.example/", false))
    }

    @Test
    fun exceptionsAndPageWhitelistsWork() {
        val e = engine(
            "||ads.example^",
            "@@||ads.example/clean.js",
            "@@||whitelisted.example^\$document",
            "||tracker.example^"
        )
        assertTrue(e.shouldBlockRequest("https://ads.example/banner.js", "https://site.example/", false))
        assertFalse(e.shouldBlockRequest("https://ads.example/clean.js", "https://site.example/", false))
        assertTrue(e.isPageWhitelisted("https://whitelisted.example/page"))
        assertFalse(e.shouldBlockRequest("https://tracker.example/t.js", "https://whitelisted.example/", false))
    }

    @Test
    fun cosmeticRulesHidePerSiteAndHonourExceptions() {
        val e = engine(
            "##.generic-ad",
            "##.other-generic",
            "example.com##.site-ad",
            "sub.example.com##.sub-ad",
            "example.com#@#.generic-ad",
            "example.org##+js(set, foo)",
            "@@||clean.example^\$generichide",
            "clean.example##.site-ad",
            "@@||off.example^\$elemhide",
            "||off.example^\$elemhide"
        )
        val example = e.cosmeticCss("https://example.com/article")
        assertTrue(example.contains(".site-ad"))
        assertTrue(example.contains(".other-generic"))
        assertFalse(example.contains(".generic-ad"))
        assertFalse(example.contains("+js("))

        val sub = e.cosmeticCss("https://sub.example.com/page")
        assertTrue(sub.contains(".sub-ad"))
        assertTrue(sub.contains(".site-ad"))

        val other = e.cosmeticCss("https://other.test/")
        assertTrue(other.contains(".generic-ad"))
        assertFalse(other.contains(".site-ad"))

        val clean = e.cosmeticCss("https://clean.example/")
        assertFalse(clean.contains(".generic-ad"))
        assertTrue(clean.contains(".site-ad"))

        assertEquals("", e.cosmeticCss("https://off.example/"))
    }

    @Test
    fun scriptletsParseResolveAndHonourExceptions() {
        val e = engine(
            "example.com##+js(set, foo.bar, true)",
            "##+js(aopr, ads)",
            "example.com#@#+js(set, foo.bar, true)",
            "other.test##+js(nowoif)",
            "list.test##+js(acs, document.createElement, ad)"
        )
        val example = e.scriptlets("https://example.com/page")
        assertFalse(example.any { it.name == "set" })
        assertTrue(example.any { it.name == "aopr" && it.args == listOf("ads") })
        val other = e.scriptlets("https://other.test/")
        assertTrue(other.any { it.name == "nowoif" })
        assertTrue(other.any { it.name == "aopr" })
        val acs = e.scriptlets("https://list.test/").first { it.name == "acs" }
        assertEquals(listOf("document.createElement", "ad"), acs.args)
        // Subdomains inherit, unrelated sites only get generic scriptlets.
        assertTrue(e.scriptlets("https://sub.list.test/").any { it.name == "acs" })
        assertFalse(e.scriptlets("https://unrelated.test/").any { it.name == "acs" || it.name == "nowoif" })
        assertTrue(e.scriptlets("https://unrelated.test/").any { it.name == "aopr" })
        // +js lines must never leak into the cosmetic CSS.
        assertFalse(e.cosmeticCss("https://example.com/").contains("+js"))
    }

    @Test
    fun removeParamAppliesPerDomainWithExceptions() {
        val e = engine(
            "||example.com^\$removeparam=ref_id",
            "||track.test^\$removeparam=/^ref_/",
            "||wild.test^\$removeparam",
            "@@||example.com/keep^\$removeparam=ref_id"
        )
        assertEquals(
            "https://example.com/p?a=1",
            e.cleanUrlWith("https://example.com/p?a=1&ref_id=x")
        )
        assertEquals(
            "https://other.test/p?a=1&ref_id=x",
            e.cleanUrlWith("https://other.test/p?a=1&ref_id=x")
        )
        assertEquals(
            "https://example.com/keep?a=1&ref_id=x",
            e.cleanUrlWith("https://example.com/keep?a=1&ref_id=x")
        )
        assertEquals("https://track.test/p?ok=1", e.cleanUrlWith("https://track.test/p?ok=1&ref_a=2&ref_b=3"))
        assertEquals("https://track.test/p?refx=1", e.cleanUrlWith("https://track.test/p?refx=1"))
        assertEquals("https://wild.test/p", e.cleanUrlWith("https://wild.test/p?a=1&b=2"))
        assertEquals("https://wild.test/p", e.cleanUrlWith("https://wild.test/p"))
        // Hard-coded tracking cleanup still runs alongside $removeparam.
        assertEquals(
            "https://example.com/p?keep=1",
            e.cleanUrlWith("https://example.com/p?utm_campaign=c&keep=1&utm_source=s")
        )
    }

    @Test
    fun regexRulesAndHostWildcardsWork() {
        val e = engine(
            "/banner\\d+\\.js/\$script",
            "||ads.*/promo/*\$image"
        )
        assertTrue(e.shouldBlockRequest("https://cdn.site.example/banner42.js", "https://site.example/", false))
        assertFalse(e.shouldBlockRequest("https://cdn.site.example/app.js", "https://site.example/", false))
        assertTrue(e.shouldBlockRequest("https://ads.region.example/promo/x.png", "https://site.example/", false))
    }

    @Test
    fun realListsLoadAndBlockAdsWithoutBreakingTopLevelSites() {
        val start = System.currentTimeMillis()
        val e = realEngine()
        val loadMs = System.currentTimeMillis() - start
        assertTrue("expected a full filter suite, got ${e.ruleCount}", e.ruleCount > 50_000)
        val topSites = listOf(
            "https://www.facebook.com/",
            "https://www.example.com/",
            "https://www.google.com/search?q=gloam",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.cnn.com/",
            "https://www.instagram.com/",
            "https://x.com/home",
            "https://twitter.com/home",
            "https://www.reddit.com/r/android/",
            "https://www.wikipedia.org/",
            "https://www.amazon.com/",
            "https://www.nytimes.com/",
            "https://www.bbc.com/news",
            "https://stackoverflow.com/questions",
            "https://github.com/",
            "https://www.linkedin.com/feed/",
            "https://www.tiktok.com/",
            "https://www.whatsapp.com/",
            "https://www.microsoft.com/",
            "https://www.apple.com/",
            "https://news.ycombinator.com/",
            "https://www.archdaily.com/",
            "https://www.dezeen.com/",
            "https://www.pinterest.com/",
            "https://www.twitch.tv/",
            "https://www.netflix.com/",
            "https://www.spotify.com/",
            "https://www.ebay.com/",
            "https://www.paypal.com/",
            "https://www.cloudflare.com/",
            "https://mail.google.com/mail/u/0/",
            "https://docs.google.com/document/d/abc/edit",
            "https://www.bing.com/search?q=gloam",
            "https://duckduckgo.com/?q=gloam"
        )
        for (url in topSites) {
            assertFalse("top-level page must load: $url", e.shouldBlockRequest(url, "", true))
        }

        // First-party scripts and CDN assets must not be blocked just because
        // their host is a big platform.
        assertFalse(
            e.shouldBlockRequest(
                "https://static.xx.fbcdn.net/rsrc.php/v3/y/l/main.js",
                "https://www.facebook.com/", false
            )
        )
        assertFalse(
            e.shouldBlockRequest(
                "https://www.facebook.com/rsrc.php/v3/y/l/main.js",
                "https://www.facebook.com/", false
            )
        )
        assertFalse(
            e.shouldBlockRequest(
                "https://example.com/assets/app.js",
                "https://example.com/", false
            )
        )

        // Common third-party ad / analytics scripts are blocked.
        assertTrue(
            e.shouldBlockRequest(
                "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
                "https://www.example.com/", false
            )
        )
        assertTrue(
            e.shouldBlockRequest(
                "https://www.google-analytics.com/analytics.js",
                "https://www.example.com/", false
            )
        )
        assertTrue(
            e.shouldBlockRequest(
                "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
                "https://www.cnn.com/", false
            )
        )
        assertTrue(
            e.shouldBlockRequest(
                "https://connect.facebook.net/en_US/sdk.js",
                "https://www.example.com/", false
            )
        )

        // Element hiding applies on real sites and pages with $elemhide do not.
        val cnnCss = e.cosmeticCss("https://www.cnn.com/")
        assertTrue("expected element hiding CSS for CNN", cnnCss.length > 1000)

        // Warm request matching should be fast enough for WebView's threaded
        // request interception.
        val urls = arrayOf(
            "https://example.com/assets/app.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://cdn.example.net/fonts/inter.woff2",
            "https://www.google-analytics.com/analytics.js",
            "https://static.example.org/styles/site.css",
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
            "https://api.example.com/v1/feed?limit=20",
            "https://images.example.com/photo.jpg"
        )
        repeat(500) { i ->
            e.shouldBlockRequest(urls[i % urls.size], "https://www.example.com/", false)
        }
        val benchStart = System.nanoTime()
        val iterations = 2000
        repeat(iterations) { i ->
            e.shouldBlockRequest(urls[i % urls.size], "https://www.example.com/", false)
        }
        val perCallMicros = (System.nanoTime() - benchStart) / 1000.0 / iterations
        println("ShieldEngine: rules=${e.ruleCount}, load=${loadMs}ms, match=${"%.1f".format(perCallMicros)}us/request")
    }
}
