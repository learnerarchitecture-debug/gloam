package app.gloam.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionsTest {

    private fun history() = listOf(
        Triple("https://www.archdaily.com/", "ArchDaily", 10L),
        Triple("https://www.dezeen.com/architecture/", "Dezeen Architecture", 20L),
        Triple("https://example.com/arch", "An archive of things", 30L),
        Triple("https://news.example.com/", "Daily news", 40L)
    )

    @Test
    fun searchRowComesFirstAndHistoryMatchesRank() {
        val items = Suggestions.build("arch", "Google", history())
        assertEquals(4, items.size)
        assertTrue(items[0].isSearch)
        assertTrue(items[0].label.contains("Search Google for"))
        assertEquals("arch", items[0].value)
        // Prefix matches rank ahead of a plain substring match.
        assertEquals("ArchDaily", items[1].label)
        assertEquals("https://www.archdaily.com/", items[1].value)
        assertFalse(items[1].isSearch)
        assertTrue(items.any { it.value == "https://example.com/arch" })
    }

    @Test
    fun multiTokenRequiresAllTokensAndLimitIsRespected() {
        val items = Suggestions.build("dezeen architecture", "Google", history())
        assertEquals(2, items.size)
        assertEquals("Dezeen Architecture", items[1].label)

        val many = (0 until 20).map { Triple("https://arch$it.example/", "Arch $it", 100L - it) }
        assertEquals(6, Suggestions.build("arch", "Google", many, limit = 5).size)
    }

    @Test
    fun urlLookingInputGetsOpenRowInsteadOfSearch() {
        val items = Suggestions.build("archdaily.com", "Google", emptyList())
        assertEquals(1, items.size)
        assertFalse(items[0].isSearch)
        assertEquals("Open archdaily.com", items[0].label)
        assertEquals("Go to address", items[0].detail)
    }

    @Test
    fun emptyQueryAndEmptyHistoryOnlyReturnSearchRow() {
        assertTrue(Suggestions.build("   ", "Google", history()).isEmpty())
        val items = Suggestions.build("brutalism", "Google", emptyList())
        assertEquals(1, items.size)
        assertTrue(items[0].isSearch)
    }

    @Test
    fun hostOfStripsSchemeWwwPortAndPath() {
        assertEquals("example.com", Suggestions.hostOf("https://www.example.com:8443/a/b?x=1"))
        assertEquals("sub.example.com", Suggestions.hostOf("http://user@sub.example.com/"))
        assertEquals("", Suggestions.hostOf(""))
    }
}
