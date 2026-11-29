package eu.kanade.tachiyomi.data.backup.restore.restorers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category

class CategoryRestoreMatchTest {

    private fun category(id: Long, contentType: Int) =
        Category(id = id, name = "Reading", order = id, flags = 0, contentType = contentType)

    @Test
    fun `prefers exact content type`() {
        val categories = listOf(
            category(1, Category.CONTENT_TYPE_ALL),
            category(2, Category.CONTENT_TYPE_NOVEL),
        )

        assertEquals(2L, categories.restoreMatch(Category.CONTENT_TYPE_NOVEL)?.id)
    }

    @Test
    fun `falls back to all type when no exact match`() {
        val categories = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_ALL),
        )

        assertEquals(2L, categories.restoreMatch(Category.CONTENT_TYPE_NOVEL)?.id)
    }

    @Test
    fun `typed backup category matches existing all category`() {
        val categories = listOf(category(1, Category.CONTENT_TYPE_ALL))

        assertEquals(1L, categories.restoreMatch(Category.CONTENT_TYPE_NOVEL)?.id)
    }

    @Test
    fun `no match when only a conflicting type exists`() {
        val categories = listOf(category(1, Category.CONTENT_TYPE_NOVEL))

        assertNull(categories.restoreMatch(Category.CONTENT_TYPE_MANGA))
        assertNull(categories.restoreMatch(Category.CONTENT_TYPE_ALL))
    }

    @Test
    fun `restore target never puts an entry in a category of the other type`() {
        val manga = listOf(category(1, Category.CONTENT_TYPE_MANGA))

        assertNull(manga.restoreTarget(emptyList(), Category.CONTENT_TYPE_ALL, isNovel = true))
        assertEquals(1L, manga.restoreTarget(emptyList(), Category.CONTENT_TYPE_ALL, isNovel = false)?.id)
    }

    @Test
    fun `restore target falls back to a same-name category that accepts the entry`() {
        val categories = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_NOVEL),
        )

        assertEquals(2L, categories.restoreTarget(emptyList(), Category.CONTENT_TYPE_MANGA, isNovel = true)?.id)
    }

    @Test
    fun `an entry not flagged as a novel keeps the category its backup names`() {
        val categories = listOf(category(1, Category.CONTENT_TYPE_NOVEL))

        assertEquals(1L, categories.restoreTarget(emptyList(), Category.CONTENT_TYPE_NOVEL, isNovel = false)?.id)
    }

    @Test
    fun `incompatible same name category restores under a typed name`() {
        assertEquals("Reading (Novel)", typedRestoreName("Reading", Category.CONTENT_TYPE_NOVEL))
        val categories = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_NOVEL).copy(name = "Reading (Novel)"),
        )
        assertNull(categories.take(1).restoreMatch(Category.CONTENT_TYPE_NOVEL))
        assertEquals(2L, categories.restoreTarget(emptyList(), Category.CONTENT_TYPE_NOVEL, isNovel = true)?.id)
    }

    @Test
    fun `restore name skips typed names taken by an incompatible type`() {
        val byName = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_MANGA).copy(name = "Reading (Novel)"),
        ).groupBy { it.name }

        assertEquals("Reading (Novel) 2", byName.restoreName("Reading", Category.CONTENT_TYPE_NOVEL))
        assertEquals("Reading", byName.restoreName("Reading", Category.CONTENT_TYPE_MANGA))
        assertEquals("Other", byName.restoreName("Other", Category.CONTENT_TYPE_NOVEL))
    }

    @Test
    fun `restore name reuses a compatible typed category`() {
        val byName = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_MANGA).copy(name = "Reading (Novel)"),
            category(3, Category.CONTENT_TYPE_NOVEL).copy(name = "Reading (Novel) 2"),
        ).groupBy { it.name }

        assertEquals("Reading (Novel) 2", byName.restoreName("Reading", Category.CONTENT_TYPE_NOVEL))
        val sameName = byName["Reading"].orEmpty()
        val restored = byName["Reading (Novel) 2"].orEmpty()
        assertEquals(3L, sameName.restoreTarget(restored, Category.CONTENT_TYPE_NOVEL, isNovel = false)?.id)
    }

    @Test
    fun `legacy entry follows the typed category the category restorer picked`() {
        val sameName = listOf(category(1, Category.CONTENT_TYPE_MANGA))
        val typed = listOf(category(2, Category.CONTENT_TYPE_NOVEL).copy(name = "Reading (Novel)"))
        assertEquals(2L, sameName.restoreTarget(typed, Category.CONTENT_TYPE_NOVEL, isNovel = false)?.id)
        assertEquals(1L, sameName.restoreTarget(emptyList(), Category.CONTENT_TYPE_NOVEL, isNovel = false)?.id)
    }

    @Test
    fun `restore name keeps a distinct backup category with the typed name separate`() {
        val reserved = setOf("Reading", "Reading (Novel)")
        val before = listOf(category(1, Category.CONTENT_TYPE_MANGA)).groupBy { it.name }

        assertEquals("Reading (Novel) 2", before.restoreName("Reading", Category.CONTENT_TYPE_NOVEL, reserved))
        assertEquals("Reading (Novel)", before.restoreName("Reading (Novel)", Category.CONTENT_TYPE_NOVEL, reserved))

        val after = listOf(
            category(1, Category.CONTENT_TYPE_MANGA),
            category(2, Category.CONTENT_TYPE_NOVEL).copy(name = "Reading (Novel) 2"),
            category(3, Category.CONTENT_TYPE_NOVEL).copy(name = "Reading (Novel)"),
        ).groupBy { it.name }

        val novel = Category.CONTENT_TYPE_NOVEL
        val readingName = after.restoreName("Reading", novel, reserved)
        assertEquals("Reading (Novel) 2", readingName)
        val reading = after["Reading"].orEmpty().restoreTarget(after[readingName].orEmpty(), novel, isNovel = true)
        assertEquals(2L, reading?.id)
        val typedName = after.restoreName("Reading (Novel)", novel, reserved)
        val typed = after["Reading (Novel)"].orEmpty().restoreTarget(after[typedName].orEmpty(), novel, isNovel = true)
        assertEquals(3L, typed?.id)
    }
}
