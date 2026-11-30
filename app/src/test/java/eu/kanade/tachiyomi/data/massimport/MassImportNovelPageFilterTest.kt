package eu.kanade.tachiyomi.data.massimport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MassImportNovelPageFilterTest {

    @Test
    fun `rejects static files and internal paths`() {
        listOf(
            "/public/images/cover-123.jpg?f=auto&amp",
            "/wp-content/uploads/2024/01/cover.jpeg",
            "/assets/app.js",
            "/style.css",
            "/images/banner.webp",
            "/wp-content/novel/some-title",
            "/wp-json/wp/v2/posts",
            "api/new/v2/series?search=title",
        ).forEach { assertTrue(NovelPageFilter.isNotNovelPage(it), it) }
    }

    @Test
    fun `rejects listing, search and taxonomy pages`() {
        listOf(
            "/browse/?includeGenres%5B%5D=956",
            "/browse",
            "/search?keyword=abc",
            "/?s=title",
            "/novel/slug?s=title",
            "/genre/fantasy",
            "/genres/action/page/2",
            "/tag/romance",
            "/category/completed",
            "/genre-martial-arts/sort-popular/status-all/all-novel",
            "series?sort=createdAt",
            "/novels",
            "/novel",
            "/series/",
            "/novels/page/3",
            "/?page=2",
            "/",
            "",
            "0",
        ).forEach { assertTrue(NovelPageFilter.isNotNovelPage(it), it) }
    }

    @Test
    fun `rejects chapter pages`() {
        listOf(
            "/chapter/7197-1",
            "/novel/some-title/v-2-2-chapter-7-6",
            "/some-title/chapter-12",
            "/read/some-title/12",
        ).forEach { assertTrue(NovelPageFilter.isNotNovelPage(it), it) }
    }

    @Test
    fun `accepts novel pages`() {
        listOf(
            "/novel/some-title",
            "/series/some-title/",
            "/book/12345",
            "/novel/123",
            "/12345",
            "/some-title.html",
            "/read/some-title",
            "/novel/some-title?page=2",
            "/novel.php?id=42",
            "/manga/the-search-for-love",
            "/novel/genre-bender",
        ).forEach { assertFalse(NovelPageFilter.isNotNovelPage(it), it) }
    }

    @Test
    fun `listing mode allows api paths and chapter-like slugs`() {
        assertFalse(NovelPageFilter.isNotNovelPage("/api/novels/42", listing = true))
        assertFalse(NovelPageFilter.isNotNovelPage("/read/some-title/12", listing = true))
        assertFalse(NovelPageFilter.isNotNovelPage("chapter-1-reborn", listing = true))
        assertTrue(NovelPageFilter.isNotNovelPage("/genre/fantasy", listing = true))
        assertTrue(NovelPageFilter.isNotNovelPage("0", listing = true))
    }

    @Test
    fun `collapses duplicate type prefix`() {
        assertEquals("novel/some-title", NovelPageFilter.collapseDuplicatePrefix("novel/novel/some-title"))
        assertEquals("/novel/some-title/", NovelPageFilter.collapseDuplicatePrefix("/novel/novel/some-title/"))
        assertEquals("/series/x?id=1", NovelPageFilter.collapseDuplicatePrefix("/series/series/x?id=1"))
        assertEquals("/novel/novel", NovelPageFilter.collapseDuplicatePrefix("/novel/novel"))
        assertEquals("/123/123/x", NovelPageFilter.collapseDuplicatePrefix("/123/123/x"))
        assertEquals("/novel/some-title", NovelPageFilter.collapseDuplicatePrefix("/novel/some-title"))
    }
}
