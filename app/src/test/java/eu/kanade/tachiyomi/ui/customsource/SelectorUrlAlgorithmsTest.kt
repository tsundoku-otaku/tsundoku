package eu.kanade.tachiyomi.ui.customsource

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SelectorUrlAlgorithmsTest {

    @Test
    fun `derivePageTemplate handles query param form`() {
        assertEquals(
            "https://site.com/list?page={page}",
            derivePageTemplate("https://site.com/list?page=1", "https://site.com/list?page=2"),
        )
    }

    @Test
    fun `derivePageTemplate handles path segment form`() {
        assertEquals(
            "https://site.com/page/{page}",
            derivePageTemplate("https://site.com/page/1", "https://site.com/page/2"),
        )
    }

    @Test
    fun `derivePageTemplate returns null when urls are identical or non-numeric`() {
        assertNull(derivePageTemplate("https://site.com/list", "https://site.com/list"))
        assertNull(derivePageTemplate("https://site.com/a", "https://site.com/b"))
        assertNull(derivePageTemplate("", "https://site.com/page/2"))
    }

    @Test
    fun `applyPagePattern reuses query token when page-1 had no page param`() {
        // The inserted token must contain the full "page=2" for the query form to trigger; this
        // happens when page 1 has no param and page 2 adds one.
        assertEquals(
            "https://site.com/latest?page=2",
            applyPagePattern("https://site.com/list", "https://site.com/list?page=2", "https://site.com/latest"),
        )
    }

    @Test
    fun `applyPagePattern reuses path token on the latest url`() {
        assertEquals(
            "https://site.com/latest/2",
            applyPagePattern("https://site.com/list/1", "https://site.com/list/2", "https://site.com/latest"),
        )
    }

    @Test
    fun `applyPagePattern appends with ampersand when target already has a query`() {
        assertEquals(
            "https://site.com/latest?lang=en&page=2",
            applyPagePattern(
                "https://site.com/list",
                "https://site.com/list?page=2",
                "https://site.com/latest?lang=en",
            ),
        )
    }

    @Test
    fun `deriveSearchUrl replaces raw query occurrence with placeholder`() {
        assertEquals(
            "https://site.com/?s={query}",
            deriveSearchUrl("https://site.com/?s=sword", "https://site.com", "sword"),
        )
    }

    @Test
    fun `deriveSearchUrl prefers a whole parameter value over path text`() {
        assertEquals(
            "https://fiction.org/search?q={query}",
            deriveSearchUrl("https://fiction.org/search?q=a", "https://fiction.org", "a"),
        )
        assertEquals(
            "https://fiction.org/search/{query}/page/1",
            deriveSearchUrl("https://fiction.org/search/a/page/1", "https://fiction.org", "a"),
        )
    }

    @Test
    fun `deriveSearchUrl ignores the query inside the host`() {
        assertEquals(
            "https://novelsite.com/search?q={query}",
            deriveSearchUrl("https://novelsite.com/search?q=novel", "https://novelsite.com", "novel"),
        )
    }

    @Test
    fun `deriveSearchUrl matches percent-encoded multi-word query`() {
        assertEquals(
            "https://site.com/search/{query}",
            deriveSearchUrl("https://site.com/search/sword%20art", "https://site.com", "sword art"),
        )
    }

    @Test
    fun `deriveSearchUrl returns null when host differs or query absent`() {
        assertNull(deriveSearchUrl("https://other.com/?s=sword", "https://site.com", "sword"))
        assertNull(deriveSearchUrl("https://site.com/?s=other", "https://site.com", "sword"))
        assertNull(deriveSearchUrl("https://site.com/?s=sword", "https://site.com", ""))
    }

    @Test
    fun `deriveSearchUrl matches across www and non-www hosts`() {
        assertEquals(
            "https://www.site.com/search?keyword={query}",
            deriveSearchUrl("https://www.site.com/search?keyword=World", "https://site.com", "World"),
        )
    }

    @Test
    fun `language code keeps the primary subtag and falls back to en`() {
        assertEquals("en", normalizeLanguageCode("en-US"))
        assertEquals("pt", normalizeLanguageCode("pt_BR"))
        assertEquals("ja", normalizeLanguageCode(" JA "))
        assertEquals("en", normalizeLanguageCode(""))
        assertEquals("en", normalizeLanguageCode("x"))
    }

    @Test
    fun `typed language codes use the extension form`() {
        assertEquals("pt-BR", typedLanguageCode(" pt_br "))
        assertEquals("zh-Hans", typedLanguageCode("ZH-Hans"))
        assertEquals("ja", typedLanguageCode("JA"))
        assertEquals("zh-Hant-TW", typedLanguageCode("zh_hant_tw"))
        assertEquals("es-419", typedLanguageCode("es-419"))
        assertEquals(null, typedLanguageCode("  "))
    }

    @Test
    fun `js results decode to the string they hold`() {
        assertEquals("div.a > span", decodeJsString("\"div.a > span\""))
        assertEquals("a<b", decodeJsString("\"a\\u003Cb\""))
        assertEquals("", decodeJsString("null"))
        assertEquals("", decodeJsString(null))
    }
}
