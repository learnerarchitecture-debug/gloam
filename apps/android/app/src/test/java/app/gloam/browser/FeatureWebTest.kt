package app.gloam.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM checks for the v1.4 reader document, home widgets and bangs.
 */
class FeatureWebTest {

    private val item = ReadingItem(
        id = "r1",
        url = "https://example.com/article",
        title = "A Quiet Building",
        byline = "A. Gupta",
        excerpt = "Excerpt text.",
        content = "First paragraph of the article.\n\nSecond paragraph here.",
        savedAt = 1_700_000_000_000,
        wordCount = 8
    )

    @Test
    fun readerHtmlHasToolbarBridgeAndEscapedText() {
        val html = FeatureWeb.readerHtml(item, ReaderConfig(), private = false)
        assertTrue(html.contains("data-act=\"speak\""))
        assertTrue(html.contains("data-act=\"highlight\""))
        assertTrue(html.contains("data-act=\"archive\""))
        assertTrue(html.contains("__gloamReaderApply"))
        assertTrue(html.contains("GloamReader.highlight"))
        assertTrue(html.contains("A Quiet Building"))
        assertTrue(html.contains("--size:17px"))
    }

    @Test
    fun privateReaderHidesSaveControls() {
        val html = FeatureWeb.readerHtml(item, ReaderConfig(), private = true)
        // Private reader keeps reading controls but never the save ones.
        assertTrue(html.contains("data-act=\"speak\""))
        assertTrue(html.contains("display:none"))
        val highlightIdx = html.indexOf("data-act=\"highlight\"")
        assertTrue(highlightIdx in 0 until html.indexOf("</header>"))
        assertTrue(html.substring(highlightIdx).contains("display:none"))
    }

    @Test
    fun readerConfigCyclesThroughFontsThemesAndSizes() {
        val cfg = ReaderConfig(font = "sans", size = 21, theme = "sepia", ttsSpeed = 1.25f)
        val vars = cfg.cssVars()
        assertTrue(vars.contains("--size:21px"))
        assertTrue(vars.contains("--bg:#F3E7CE"))
        assertTrue(FeatureWeb.fontLabel(cfg) == "Sans")
        assertTrue(FeatureWeb.themeLabel(cfg) == "Sepia")
        assertTrue(FeatureWeb.speedLabel(cfg) == "1.25\u00D7")
        val apply = FeatureWeb.readerApplyJs(cfg, canSave = false)
        assertTrue(apply.startsWith("window.__gloamReaderApply &&"))
        assertTrue(apply.contains("false)"))
    }

    @Test
    fun homeRendersConfiguredWidgetsAndBangs() {
        val cfg = HomeConfig(
            widgets = listOf(
                HomeConfig.W_NOTES, HomeConfig.W_TOOLS,
                HomeConfig.W_READING, HomeConfig.W_SUN
            ),
            hidden = setOf(HomeConfig.W_READING),
            actions = listOf(HomeConfig.A_READING, HomeConfig.A_WORKSPACES),
            cityIndex = 1
        )
        val sun = SunTimes(360, 1100, 320, 1140, 730, 740)
        val html = HomePage.html(
            false, "Google", true, "1.4.0",
            cfg, Bangs.BUILT_IN, sun, "New Delhi"
        )
        // Notes + tools visible, reading hidden by config.
        assertTrue(html.contains("id=\"notes-form\""))
        assertTrue(html.contains("id=\"calc-grid\""))
        assertFalse(html.contains("id=\"reading-list\""))
        // Configured quick actions render.
        assertTrue(html.contains("data-action=\"reading\""))
        assertTrue(html.contains("data-action=\"workspaces\""))
        // Bang chips for built-in bangs.
        assertTrue(html.contains("data-bangkw=\"archdaily\""))
        assertTrue(html.contains("data-bangkw=\"revit\""))
        // Sun strip formatted from the offline computation.
        assertTrue(html.contains("06:00"))
        assertTrue(html.contains("18:20"))
        assertTrue(html.contains("New Delhi"))
    }

    @Test
    fun homeCustomBangsAppearAsChips() {
        val custom = listOf(Bang("wiki", "Wiki", "https://wiki.test/?q={q}", "https://wiki.test/"))
        val html = HomePage.html(
            false, "Google", true, "1.4.0",
            HomeConfig(), Bangs.all(custom), null, ""
        )
        assertTrue(html.contains("data-bangkw=\"wiki\""))
        assertTrue(html.contains("!wiki Wiki"))
    }

    @Test
    fun vaultEnvelopeRoundTripsThroughCrypto() {
        val plain = "{\"logins\":[],\"profiles\":[]}"
        val envelope = VaultCrypto.encrypt(plain, "test-secret", iterations = 1000)
        assertTrue(VaultCrypto.isEnvelope(envelope))
        assertTrue(VaultCrypto.decrypt(envelope, "test-secret") == plain)
        assertTrue(VaultCrypto.decrypt(envelope, "wrong-secret") == null)
    }

    @Test
    fun notesMergeKeepsNewerAndCaps() {
        val local = listOf(
            NoteItem("n1", "local one", 200, ""),
            NoteItem("n2", "local two", 100, "")
        )
        val remote = listOf(
            NoteItem("n1", "remote newer", 300, ""),
            NoteItem("n3", "remote new", 150, "")
        )
        val result = NotesCodec.merge(local, remote)
        assertTrue(result.added == 1)
        assertTrue(result.updated == 1)
        assertTrue(result.notes.any { it.id == "n1" && it.text == "remote newer" })
        assertTrue(result.notes.any { it.id == "n2" && it.text == "local two" })
        assertTrue(result.notes.any { it.id == "n3" })
    }

    @Test
    fun bangsResolveBuiltInAndCustom() {
        val customs = listOf(Bang("ac", "AutoCAD", "https://ac.test/?q={q}", "https://ac.test/"))
        assertTrue(Bangs.resolve("!archdaily museums", customs)?.contains("archdaily.com") == true)
        assertTrue(Bangs.resolve("!ac stairs", customs)?.contains("ac.test") == true)
        assertTrue(Bangs.resolve("!nope query", customs) == null)
        assertTrue(Bangs.resolve("https://example.com", customs) == null)
    }
}
