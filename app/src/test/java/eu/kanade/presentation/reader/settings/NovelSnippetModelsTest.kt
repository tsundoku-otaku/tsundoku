package eu.kanade.presentation.reader.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelSnippetModelsTest {

    private fun category(id: String, enabled: Boolean) = SnippetCategory(id = id, name = id, manuallyEnabled = enabled)

    @Test
    fun `uncategorized item always passes`() {
        assertTrue(categoryGatePasses(null, listOf(category("a", false))))
    }

    @Test
    fun `categorized item follows its category`() {
        assertTrue(categoryGatePasses("a", listOf(category("a", true))))
        assertFalse(categoryGatePasses("a", listOf(category("a", false), category("b", true))))
    }

    @Test
    fun `unknown category id is ignored`() {
        assertTrue(categoryGatePasses("gone", listOf(category("a", false))))
        assertTrue(categoryGatePasses("gone", emptyList()))
    }

    @Test
    fun `categoryGatedOff reports only a known disabled category`() {
        val categories = listOf(category("a", false), category("b", true))
        assertEquals("a", categoryGatedOff("a", categories)?.id)
        assertNull(categoryGatedOff("b", categories))
        assertNull(categoryGatedOff("gone", categories))
        assertNull(categoryGatedOff(null, categories))
    }

    @Test
    fun `decodeCategoriesOrEmpty decodes valid json`() {
        val decoded = decodeCategoriesOrEmpty("""[{"id":"x","name":"n","manuallyEnabled":false}]""")
        assertEquals(listOf(SnippetCategory(id = "x", name = "n", manuallyEnabled = false)), decoded)
    }

    @Test
    fun `decodeCategoriesOrEmpty returns empty for invalid json`() {
        assertTrue(decodeCategoriesOrEmpty("not json").isEmpty())
        assertTrue(decodeCategoriesOrEmpty("").isEmpty())
    }

    @Test
    fun `decodeSnippetsOrNull distinguishes empty from unreadable`() {
        assertEquals(emptyList<CodeSnippet>(), decodeSnippetsOrNull("[]"))
        assertEquals(emptyList<CodeSnippet>(), decodeSnippetsOrNull(""))
        assertNull(decodeSnippetsOrNull("not json"))
    }

    @Test
    fun `unknown keys are ignored instead of wiping the list`() {
        val json = """[{"title":"t","code":"c","id":"1","scopeSourceIds":[5],"categoryIds":["a"]}]"""
        val decoded = decodeSnippetsOrNull(json)
        assertNotNull(decoded)
        assertEquals("t", decoded!!.single().title)
        assertNull(decoded.single().categoryId)
    }

    @Test
    fun `hasName is case insensitive and can exclude the renamed category`() {
        val categories = listOf(category("a", true).copy(name = "Fix"))
        assertTrue(categories.hasName("fix"))
        assertFalse(categories.hasName("fix", exceptId = "a"))
        assertFalse(categories.hasName("other"))
    }

    @Test
    fun `withoutCategory clears the id on matching snippets and rules only`() {
        val snippets = listOf(
            CodeSnippet(title = "t", code = "c", categoryId = "a"),
            CodeSnippet(title = "u", code = "d", categoryId = "b"),
        )
        val stripped = snippets.withoutCategory("a")
        assertNull(stripped[0].categoryId)
        assertEquals("b", stripped[1].categoryId)
        val rules = listOf(RegexReplacement(title = "t", pattern = "p", replacement = "r", categoryId = "a"))
        assertNull(rules.withoutCategory("a").single().categoryId)
    }

    @Test
    fun `moveWithinGroup swaps with the adjacent sibling of the same category`() {
        val items = listOf(
            CodeSnippet(title = "1", code = "", id = "1", categoryId = "a"),
            CodeSnippet(title = "2", code = "", id = "2", categoryId = null),
            CodeSnippet(title = "3", code = "", id = "3", categoryId = "a"),
        )
        val moved = items.moveWithinGroup("3", -1, { it.id }, { it.categoryId })
        assertEquals(listOf("3", "2", "1"), moved.map { it.id })
    }

    @Test
    fun `moveWithinGroup is a no-op at the edges`() {
        val items = listOf(
            CodeSnippet(title = "1", code = "", id = "1"),
            CodeSnippet(title = "2", code = "", id = "2"),
        )
        assertEquals(items, items.moveWithinGroup("1", -1, { it.id }, { it.categoryId }))
        assertEquals(items, items.moveWithinGroup("2", 1, { it.id }, { it.categoryId }))
        assertEquals(items, items.moveWithinGroup("missing", 1, { it.id }, { it.categoryId }))
    }

    @Test
    fun `moveToGroupEdge moves to the first or last slot of its category only`() {
        val items = listOf(
            CodeSnippet(title = "1", code = "", id = "1", categoryId = "a"),
            CodeSnippet(title = "2", code = "", id = "2", categoryId = null),
            CodeSnippet(title = "3", code = "", id = "3", categoryId = "a"),
            CodeSnippet(title = "4", code = "", id = "4", categoryId = "a"),
            CodeSnippet(title = "5", code = "", id = "5", categoryId = null),
        )
        assertEquals(
            listOf("4", "2", "1", "3", "5"),
            items.moveToGroupEdge("4", true, { it.id }, { it.categoryId }).map { it.id },
        )
        assertEquals(
            listOf("3", "2", "4", "1", "5"),
            items.moveToGroupEdge("1", false, { it.id }, { it.categoryId }).map { it.id },
        )
        assertEquals(
            listOf("1", "5", "3", "4", "2"),
            items.moveToGroupEdge("2", false, { it.id }, { it.categoryId }).map { it.id },
        )
        assertEquals(items, items.moveToGroupEdge("5", false, { it.id }, { it.categoryId }))
    }

    @Test
    fun `moveCategoryToEdge reorders categories`() {
        val categories = listOf(
            SnippetCategory(id = "a", name = "A"),
            SnippetCategory(id = "b", name = "B"),
            SnippetCategory(id = "c", name = "C"),
        )
        assertEquals(listOf("c", "a", "b"), categories.moveCategoryToEdge("c", true).map { it.id })
        assertEquals(listOf("b", "c", "a"), categories.moveCategoryToEdge("a", false).map { it.id })
    }

    @Test
    fun `decodeCategoriesOrNull reports a corrupt list instead of an empty one`() {
        assertNull(decodeCategoriesOrNull("{not json"))
        assertEquals(emptyList<SnippetCategory>(), decodeCategoriesOrNull(""))
        assertEquals(listOf("x"), decodeCategoriesOrNull("""[{"id":"x","name":"n"}]""")?.map { it.id })
    }

    @Test
    fun `duplicate legacy snippets get distinct ids`() {
        val json = """[{"title":"t","code":"c"},{"title":"t","code":"c"},{"title":"u","code":"c"}]"""
        val snippets = decodeSnippetsOrNull(json)!!
        assertEquals(3, snippets.map { it.id }.toSet().size)
        assertEquals(CodeSnippet(title = "t", code = "c").id, snippets[0].id)
    }

    @Test
    fun `repaired ids are the same on every decode`() {
        val json = """[{"title":"t","code":"c"},{"title":"t","code":"c"}]"""
        assertEquals(decodeSnippetsOrNull(json)!!.map { it.id }, decodeSnippetsOrNull(json)!!.map { it.id })
    }

    @Test
    fun `repaired ids skip ids already in the list`() {
        val ids = listOf("a", "a", "a-2").withUniqueIds({ it }) { _, id -> id }
        assertEquals(listOf("a", "a-3", "a-2"), ids)
    }

    @Test
    fun `display order puts categories in order, then the rest`() {
        val categories = listOf(category("x", true), category("y", true))
        val items = listOf("none" to null, "y1" to "y", "gone" to "missing", "x1" to "x", "y2" to "y")
        val ordered = items.inDisplayOrder(categories) { it.second }.map { it.first }
        assertEquals(listOf("x1", "y1", "y2", "none", "gone"), ordered)
    }

    @Test
    fun `new item starts off in a category whose items are all off`() {
        val categories = listOf(category("x", true))
        val items = listOf("x" to false, "x" to false)
        assertFalse(newItemEnabled("x", items, categories, { it.first }) { it.second })
        assertTrue(newItemEnabled("x", items + ("x" to true), categories, { it.first }) { it.second })
        assertTrue(newItemEnabled("x", emptyList<Pair<String, Boolean>>(), categories, { it.first }) { it.second })
        assertTrue(newItemEnabled(null, items, categories, { it.first }) { it.second })
    }
}
