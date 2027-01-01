package app.gloam.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the v1.4 feature models and codecs in FeatureData.kt.
 */
class FeatureDataTest {

    @Test
    fun sitePermissionsRoundTripAndPrivateDefaults() {
        val p = SitePermissions(js = false, images = true, cookies = false, thirdPartyCookies = false, popups = true, location = true)
        val encoded = SiteSettingsCodec.encode(mapOf("Example.COM" to p))
        val decoded = SiteSettingsCodec.decode(encoded)
        assertEquals(p, decoded["example.com"])
        // Private sessions fall back to stricter defaults unless overridden.
        assertEquals(SitePermissions.PRIVATE_DEFAULT, SiteSettingsCodec.permissionsFor("news.test", emptyMap(), SitePermissions.PRIVATE_DEFAULT, true))
        assertEquals(SitePermissions.DEFAULT, SiteSettingsCodec.permissionsFor("news.test", emptyMap(), SitePermissions.PRIVATE_DEFAULT, false))
        assertEquals(p, SiteSettingsCodec.permissionsFor("example.com", decoded, SitePermissions.PRIVATE_DEFAULT, true))
        // Malformed JSON fails closed to defaults.
        assertEquals(emptyMap<String, SitePermissions>(), SiteSettingsCodec.decode("not json"))
        assertEquals(SitePermissions.DEFAULT, SiteSettingsCodec.decodePrivate(""))
    }

    @Test
    fun siteShieldOverridesRoundTripAndDropEmpty() {
        val encoded = SiteShieldCodec.encode(
            mapOf(
                "a.test" to SiteShield(blocking = false),
                "b.test" to SiteShield(cosmetic = false),
                "c.test" to SiteShield(null, null)
            )
        )
        val decoded = SiteShieldCodec.decode(encoded)
        assertEquals(SiteShield(false, null), decoded["a.test"])
        assertEquals(SiteShield(null, false), decoded["b.test"])
        assertNull(decoded["c.test"])
        assertTrue(SiteShieldCodec.decode("").isEmpty())
    }

    @Test
    fun readerConfigClampsAndRendersVars() {
        val bad = ReaderConfig.fromJson("{\"font\":\"comic\",\"theme\":\"hot\",\"size\":99,\"ttsSpeed\":9}")
        assertEquals("serif", bad.font)
        assertEquals("night", bad.theme)
        assertEquals(28, bad.size)
        assertEquals(2.0f, bad.ttsSpeed)
        val cfg = ReaderConfig(font = "sans", size = 20, theme = "paper", ttsSpeed = 1.25f)
        val round = ReaderConfig.fromJson(cfg.toJson().toString())
        assertEquals(cfg.copy(ttsSpeed = 1.25f), round)
        val vars = cfg.cssVars()
        assertTrue(vars.contains("--bg:#F7F1E5"))
        assertTrue(vars.contains("--size:20px"))
        assertTrue(vars.contains("sans-serif"))
        assertTrue(cfg.toJson().toString().contains("1.25"))
    }

    @Test
    fun readerPageEscapesAndBuildsOfflineHtml() {
        val item = ReadingItem(
            id = "r1",
            url = "https://example.com/a?x=1&y=2",
            title = "A <script>alert(1)</script> & Title",
            byline = "By A. Writer",
            excerpt = "Short",
            content = "First <b>para</b>.\n\nSecond para.",
            savedAt = 1234L,
            wordCount = 5
        )
        val html = ReaderPage.html(item, ReaderConfig(theme = "sepia", size = 19, font = "serif"))
        assertTrue(html.contains("A &lt;script&gt;alert(1)&lt;/script&gt; &amp; Title"))
        assertFalse(html.contains("<script>alert"))
        assertTrue(html.contains("<p>First &lt;b&gt;para&lt;/b&gt;.</p>"))
        assertTrue(html.contains("<p>Second para.</p>"))
        assertTrue(html.contains("--bg:#F3E7CE"))
        assertTrue(html.contains("sample") || html.contains("Saved offline"))
        assertEquals(listOf("a", "b"), ReaderPage.paragraphs("\n a \n\n b \n"))
    }

    @Test
    fun workspacesRoundTripAndFilterUnsafeTabs() {
        val now = 1_700_000_000_000L
        val ws = Workspace(
            id = "w1",
            name = "Studio",
            tabs = listOf(WorkspaceTab("https://archdaily.com/", "ArchDaily"), WorkspaceTab("javascript:alert(1)", "bad")),
            createdAt = now,
            updatedAt = now
        )
        val json = WorkspaceCodec.encode(listOf(ws))
        val decoded = WorkspaceCodec.decode(json)
        assertEquals(1, decoded.size)
        assertEquals("Studio", decoded[0].name)
        assertEquals(1, decoded[0].tabs.size)
        assertEquals("https://archdaily.com/", decoded[0].tabs[0].url)
        assertTrue(WorkspaceCodec.decode("garbage").isEmpty())
    }

    @Test
    fun notesMergeIsNewerWinsAdditiveAndCapped() {
        val local = listOf(
            NoteItem("n1", "local old", 100, "https://a.test"),
            NoteItem("n2", "local only", 300)
        )
        val remote = listOf(
            NoteItem("n1", "remote newer", 200, "https://b.test"),
            NoteItem("n3", "remote only", 150),
            NoteItem("n4", "remote older than local n2", 250),
            NoteItem("bad id!", "cleaned", 50)
        )
        val merged = NotesCodec.merge(local, remote)
        assertEquals(3, merged.added)
        assertEquals(1, merged.updated)
        val byId = merged.notes.associateBy { it.id }
        assertEquals("remote newer", byId["n1"]?.text)
        assertEquals("remote newer", byId["n1"]?.text)
        assertEquals("local only", byId["n2"]?.text)
        assertEquals(300L, merged.notes.first().updatedAt)
        assertNotNull(byId["badid"])
        assertEquals(2, NotesCodec.merge(listOf(NoteItem("a", "1", 3), NoteItem("b", "2", 2)), listOf(NoteItem("c", "3", 1)), max = 2).notes.size)
        // Round-trip drops empty ids/text and dedupes.
        val encoded = NotesCodec.encode(listOf(NoteItem("n1", "hello", 1), NoteItem("n1", "dup", 2), NoteItem("", "x", 3)))
        assertEquals(1, NotesCodec.decode(encoded).size)
        assertEquals(4000, NoteItem.cleanText("x".repeat(5000)).length)
    }

    @Test
    fun customRulesValidateZapperAndExport() {
        assertNull(CustomRulesCodec.normalize(""))
        assertNull(CustomRulesCodec.normalize("just some words"))
        assertNull(CustomRulesCodec.normalize("! comment"))
        assertEquals("example.com##.ad", CustomRulesCodec.normalize("  example.com##.ad  "))
        assertEquals("||ads.test^", CustomRulesCodec.normalize("||ads.test^"))
        assertEquals("example.com##.banner", CustomRulesCodec.zapperRule("Example.com", ".banner"))
        assertNull(CustomRulesCodec.zapperRule("", ".banner"))
        assertNull(CustomRulesCodec.zapperRule("example.com", "a##b"))
        val export = CustomRulesCodec.exportText(listOf("example.com##.ad", "||ads.test^"))
        assertTrue(export.contains("! Title: Gloam custom filters"))
        assertTrue(export.contains("\n example.com##.ad".trim()))
        val rules = CustomRulesCodec.decode(CustomRulesCodec.encode(listOf("example.com##.ad", "example.com##.ad", "bad words")))
        assertEquals(listOf("example.com##.ad"), rules)
    }

    @Test
    fun bangsResolveBuiltinsAliasesAndCustom() {
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "archdaily" })
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "dezeen" })
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "divisare" })
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "sketchup" })
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "revit" })
        assertTrue(Bangs.BUILT_IN.any { it.keyword == "autocad" })
        assertEquals("https://help.sketchup.com/en/search?search=sofa", Bangs.resolve("!sketchup sofa", emptyList()))
        assertEquals("https://help.sketchup.com/en/search?search=sofa", Bangs.resolve("!su sofa", emptyList()))
        assertTrue(Bangs.resolve("!archdaily timber house", emptyList())!!.startsWith("https://www.archdaily.com/search/?q=timber%20house"))
        assertNull(Bangs.resolve("!unknown thing", emptyList()))
        assertNull(Bangs.resolve("plain query", emptyList()))
        val custom = Bangs.customFromJson("[{\"keyword\":\"!BIM\",\"label\":\"My BIM\",\"search\":\"https://bim.test/q=%s\"}]")
        assertEquals(1, custom.size)
        assertEquals("bim", custom[0].keyword)
        assertEquals("https://bim.test/q=door", Bangs.resolve("!bim door", custom))
        assertEquals(1, Bangs.resolve("!bim", custom)?.let { custom.size })
        // Built-in keywords can't be shadowed by a custom entry.
        val shadow = Bangs.customFromJson("[{\"keyword\":\"dezeen\",\"label\":\"X\",\"search\":\"https://x.test/?q=%s\"}]")
        assertEquals("https://www.dezeen.com/?s=house", Bangs.resolve("!dezeen house", shadow))
        assertNull(Bangs.normalizeTemplate("not a url {q}"))
        assertNull(Bangs.normalizeTemplate("https://x.test/no-placeholder"))
        assertEquals("https://x.test/?q=hi", Bangs.normalizeTemplate("https://x.test/?q=%s")?.let { Bangs.urlFor(Bang("x", "x", it, ""), "hi") })
        val round = Bangs.customFromJson(Bangs.customToJson(custom))
        assertEquals(custom, round)
    }

    @Test
    fun homeConfigRoundTripAndSanitizes() {
        val cfg = HomeConfig(
            widgets = listOf(HomeConfig.W_SUN, HomeConfig.W_NOTES, "bogus"),
            hidden = setOf(HomeConfig.W_TOOLS, "bogus"),
            actions = listOf(HomeConfig.A_READING, HomeConfig.A_DOWNLOADS, "bogus"),
            cityIndex = 5
        )
        val json = cfg.toJson().toString()
        val back = HomeConfig.fromJson(json)
        assertEquals(listOf(HomeConfig.W_SUN, HomeConfig.W_NOTES, HomeConfig.W_TOOLS, HomeConfig.W_READING, HomeConfig.W_BOOKMARKS), back.widgets)
        assertEquals(setOf(HomeConfig.W_TOOLS), back.hidden)
        assertEquals(listOf(HomeConfig.A_READING, HomeConfig.A_DOWNLOADS), back.actions)
        assertEquals(5, back.cityIndex)
        assertEquals(HomeConfig(), HomeConfig.fromJson(null))
        // Out-of-range city indexes clamp to the last offline city.
        assertEquals(SunCalc.CITIES.size - 1, HomeConfig.fromJson("{\"cityIndex\":999}").cityIndex)
    }

    @Test
    fun sunCalcProducesReasonableLocalTimes() {
        // 21 June 2026 12:00 UTC in London (BST = UTC+1): sunrise ~04:43 local, sunset ~21:21 local.
        val june = 1_782_000_000_000L // 2026-06-21T12:00:00Z? verify only ranges below
        val london = SunCalc.compute(51.5074, -0.1278, june, 60)
        assertTrue("sunrise=$london", london.sunrise in 180..330)
        assertTrue("sunset=$london", london.sunset in 1200..1320)
        assertTrue(london.dayLength in 900..1080)
        assertFalse(london.polar)
        assertTrue(london.civilDawn <= london.sunrise)
        assertTrue(london.civilDusk >= london.sunset)
        // Polar night at Svalbard in December -> no sunrise/sunset.
        val dec = 1_796_000_000_000L
        val polar = SunCalc.compute(78.2232, 15.6267, dec, 60)
        assertTrue(polar.polar)
        assertTrue(polar.sunrise == -1 || polar.sunset == -1 || polar.dayLength == 0)
        assertEquals("03:05", SunCalc.formatMinutes(185))
        assertEquals("—", SunCalc.formatMinutes(-1))
        assertEquals(16, SunCalc.CITIES.size)
        assertTrue(SunCalc.CITIES.any { it.name == "Rotterdam" })
    }

    @Test
    fun downloadNamingSanitizesAndSorts() {
        assertEquals("pho_to_.png", DownloadNaming.sanitize("C:\\tmp\\pho:to?.png"))
        assertEquals("gloam-download", DownloadNaming.sanitize("   "))
        assertFalse(DownloadNaming.sanitize("a/b/../c").contains(".."))
        assertTrue(DownloadNaming.sanitize("x".repeat(200) + ".pdf").length <= 120)
        assertEquals("Media", DownloadNaming.categoryFor("video/mp4", "clip.bin"))
        assertEquals("Media", DownloadNaming.categoryFor(null, "song.flac"))
        assertEquals("Images", DownloadNaming.categoryFor("image/jpeg", "x"))
        assertEquals("Documents", DownloadNaming.categoryFor(null, "spec.pdf"))
        assertEquals("Archives", DownloadNaming.categoryFor(null, "bundle.zip"))
        assertEquals("Apps", DownloadNaming.categoryFor(null, "tool.apk"))
        assertEquals("Other", DownloadNaming.categoryFor(null, "data.bin"))
        assertEquals("Gloam/Media/clip.mp4", DownloadNaming.relativePath(true, "video/mp4", "clip.mp4"))
        assertEquals("Gloam/clip.mp4", DownloadNaming.relativePath(false, "video/mp4", "clip.mp4"))
        assertEquals(
            "report final.pdf",
            DownloadNaming.fileNameFrom("https://x.test/a?b=1", "attachment; filename=\"report final.pdf\"")
        )
        assertEquals("café.pdf", DownloadNaming.fileNameFrom("https://x.test/a", "attachment; filename*=UTF-8''caf%C3%A9.pdf"))
        assertEquals("archive.zip", DownloadNaming.fileNameFrom("https://x.test/files/archive.zip?token=1"))
    }

    @Test
    fun downloadParallelPlanSplitsRangesAndEstimatesEta() {
        assertEquals(1, DownloadNaming.connectionsFor(-1))
        assertEquals(1, DownloadNaming.connectionsFor(100L * 1024))
        assertEquals(2, DownloadNaming.connectionsFor(1024L * 1024))
        assertEquals(4, DownloadNaming.connectionsFor(8L * 1024 * 1024))
        assertEquals(6, DownloadNaming.connectionsFor(100L * 1024 * 1024))
        val cr = DownloadNaming.parseContentRange("bytes 100-199/1000")
        assertNotNull(cr)
        assertEquals(100L, cr!![0])
        assertEquals(199L, cr[1])
        assertEquals(1000L, cr[2])
        assertNull(DownloadNaming.parseContentRange("bytes */1000"))
        assertNull(DownloadNaming.parseContentRange(null))
        val ranges = (0 until 3).map { DownloadNaming.segmentRange(10, it, 3)!! }
        assertEquals(0L, ranges[0][0])
        assertEquals(3L, ranges[0][1])
        assertEquals(4L, ranges[1][0])
        assertEquals(6L, ranges[1][1])
        assertEquals(7L, ranges[2][0])
        assertEquals(9L, ranges[2][1])
        assertEquals(10L, ranges.sumOf { it[1] - it[0] + 1 })
        assertNull(DownloadNaming.segmentRange(2, 2, 3))
        assertEquals(12L, DownloadNaming.etaSeconds(400, 1000, 50))
        assertEquals(-1L, DownloadNaming.etaSeconds(1000, 1000, 50))
        assertEquals(-1L, DownloadNaming.etaSeconds(0, 1000, 0))
    }

    @Test
    fun downloadGuardClassifiesRiskOffline() {
        assertEquals("safe", DownloadNaming.riskFor("blueprint.pdf"))
        assertEquals("safe", DownloadNaming.riskFor("photo.jpg"))
        assertEquals("safe", DownloadNaming.riskFor("no-extension"))
        assertEquals("safe", DownloadNaming.riskFor(""))

        assertEquals("dangerous", DownloadNaming.riskFor("setup.exe"))
        assertEquals("dangerous", DownloadNaming.riskFor("SETUP.EXE"))
        assertEquals("dangerous", DownloadNaming.riskFor("tool.msi"))
        assertEquals("dangerous", DownloadNaming.riskFor("script.ps1"))
        assertEquals("dangerous", DownloadNaming.riskFor("app.apk"))
        assertEquals("dangerous", DownloadNaming.riskFor("disk.iso"))

        assertEquals("caution", DownloadNaming.riskFor("archive.zip"))
        assertEquals("caution", DownloadNaming.riskFor("report.xlsm"))
        assertEquals("caution", DownloadNaming.riskFor("backup.tar.gz"))

        // The double-extension disguise stays dangerous and is flagged.
        assertEquals("dangerous", DownloadNaming.riskFor("invoice.pdf.exe"))
        assertTrue(DownloadNaming.isDoubleExtension("invoice.pdf.exe"))
        assertTrue(DownloadNaming.isDoubleExtension("photo.jpg.scr"))
        assertFalse(DownloadNaming.isDoubleExtension("installer.exe"))
        assertFalse(DownloadNaming.isDoubleExtension("archive.zip"))
        assertFalse(DownloadNaming.isDoubleExtension("notes.txt"))
    }

    @Test
    fun vaultCryptoRoundTripsAndRejectsTampering() {
        val plain = "{\"logins\":[{\"site\":\"example.com\",\"password\":\"p@ss\"}]}"
        val env = VaultCrypto.encrypt(plain, "device-secret", iterations = 2000)
        assertTrue(VaultCrypto.isEnvelope(env))
        assertFalse(env.contains("example.com"))
        assertFalse(env.contains("p@ss"))
        assertEquals(plain, VaultCrypto.decrypt(env, "device-secret"))
        assertNull(VaultCrypto.decrypt(env, "wrong-secret"))
        // Tampered ciphertext fails authentication.
        assertNull(VaultCrypto.decrypt(env.replace("\"ct\":\"", "\"ct\":\"AAAA"), "device-secret"))
        assertNull(VaultCrypto.decrypt("{}", "device-secret"))
        // Fresh salt/IV each time.
        assertFalse(env == VaultCrypto.encrypt(plain, "device-secret", iterations = 2000))
        // Fast PBKDF2 floor: reject suspicious iteration counts.
        assertNull(VaultCrypto.decrypt(env.replace("\"iter\":2000", "\"iter\":10"), "device-secret"))
    }

    @Test
    fun toolbarActionsSanitizeAndFillDefaults() {
        assertEquals(
            listOf("notes", "back", "forward", "reload"),
            ToolbarActions.sanitize(listOf("notes", "notes", "bogus", "back", "forward", "reload"))
        )
        assertEquals(ToolbarActions.DEFAULT, ToolbarActions.sanitize(emptyList()))
        assertEquals(ToolbarActions.DEFAULT, ToolbarActions.sanitize(listOf("bogus")))
        assertEquals(4, ToolbarActions.sanitize(ToolbarActions.ALL).size)
        assertEquals(13, ToolbarActions.ALL.size)
    }
}
