package app.gloam.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePageTest {

    @Test
    fun normalHomeContainsRedesignedBlueHourTools() {
        val html = HomePage.html(false, "Google", true, "1.3.2")
        assertTrue(html.contains("@font-face"))
        assertTrue(html.contains("https://gloam.local/fonts/sora.ttf"))
        assertTrue(html.contains("https://gloam.local/fonts/inter.ttf"))
        assertTrue(html.contains("https://gloam.local/fonts/jetbrains_mono.ttf"))
        assertTrue(html.contains("id=\"calc-grid\""))
        assertTrue(html.contains("id=\"calc-screen\"") || html.contains("class=\"calc-screen\""))
        assertTrue(html.contains("id=\"conv-cats\""))
        assertTrue(html.contains("id=\"conv-result\""))
        assertTrue(html.contains("className = \"cat-pill\""))
        assertTrue(html.contains("border-radius: 20px"))
        // JS regex anchors must survive Kotlin raw strings verbatim.
        assertTrue(html.contains("+$/.test(js)"))
        assertTrue(html.contains("[0-9]$/.test(k)"))
        assertTrue(html.contains("Shields on"))
        assertFalse(html.contains("\$document"))
    }

    @Test
    fun privateHomeKeepsPrivatePaletteAndFonts() {
        val html = HomePage.html(true, "Google", true, "1.3.2")
        assertTrue(html.contains("--bg:#0A0C1A"))
        assertTrue(html.contains("@font-face"))
        assertTrue(html.contains("Private window"))
        assertFalse(html.contains("id=\"calc-grid\""))
    }
}
