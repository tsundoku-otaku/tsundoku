package eu.kanade.presentation.reader.settings

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SnippetCategory(
    val id: String = java.util.UUID.randomUUID().toString(),
    val name: String,
    val manuallyEnabled: Boolean = true,
)

@Serializable
data class CodeSnippet(
    val title: String,
    val code: String,
    val enabled: Boolean = true,
    // JS only. Default off so one-shot snippets don't re-run on every infinite-scroll append.
    val runOnAppend: Boolean = false,
    val id: String = "legacy-${java.util.Objects.hash(title, code)}",
    val categoryId: String? = null,
)

private val UNSAFE_TITLE_CHARS = Regex("[^A-Za-z0-9._-]")

fun safeTitleOf(title: String): String = title.replace(UNSAFE_TITLE_CHARS, "-")

fun CodeSnippet.safeTitle(): String = safeTitleOf(title)

@Serializable
data class RegexReplacement(
    val title: String,
    val pattern: String,
    val replacement: String,
    val enabled: Boolean = true,
    val isRegex: Boolean = true,
    val matchWholeWord: Boolean = false,
    val caseSensitive: Boolean = false,
    val id: String = java.util.UUID.randomUUID().toString(),
    val categoryId: String? = null,
)

val SnippetJson = Json { ignoreUnknownKeys = true }

// Ids that match no known category are ignored, so a corrupt or missing category list never disables items.
fun categoryGatePasses(categoryId: String?, categories: List<SnippetCategory>): Boolean {
    val category = categoryId?.let { id -> categories.firstOrNull { it.id == id } } ?: return true
    return category.manuallyEnabled
}

fun categoryGatedOff(categoryId: String?, categories: List<SnippetCategory>): SnippetCategory? =
    categories.firstOrNull { it.id == categoryId && !it.manuallyEnabled }

fun decodeCategoriesOrEmpty(json: String): List<SnippetCategory> = try {
    SnippetJson.decodeFromString(json)
} catch (e: Exception) {
    emptyList()
}

// Null when the saved list can't be parsed, so the settings UI can refuse to save over it.
fun decodeCategoriesOrNull(json: String): List<SnippetCategory>? = decodeListOrNull(json)

fun decodeSnippetsOrNull(json: String): List<CodeSnippet>? =
    decodeListOrNull<CodeSnippet>(json)?.withUniqueIds({ it.id }) { snippet, id -> snippet.copy(id = id) }

fun decodeRegexRulesOrNull(json: String): List<RegexReplacement>? =
    decodeListOrNull<RegexReplacement>(json)?.withUniqueIds({ it.id }) { rule, id -> rule.copy(id = id) }

// Older snippets get their id from title and code, so saved duplicates share one. Actions find
// items by id, so every repeat gets a fresh one.
internal fun <T> List<T>.withUniqueIds(idOf: (T) -> String, withId: (T, String) -> T): List<T> {
    val seen = HashSet<String>()
    return map { if (seen.add(idOf(it))) it else withId(it, java.util.UUID.randomUUID().toString()) }
}

private inline fun <reified T> decodeListOrNull(json: String): List<T>? {
    if (json.isBlank()) return emptyList()
    return try {
        SnippetJson.decodeFromString<List<T>>(json)
    } catch (e: Exception) {
        null
    }
}

internal fun toggleCategoryEnabled(categories: List<SnippetCategory>, id: String): List<SnippetCategory> =
    categories.map { if (it.id == id) it.copy(manuallyEnabled = !it.manuallyEnabled) else it }

internal fun renameCategory(categories: List<SnippetCategory>, id: String, name: String): List<SnippetCategory> =
    categories.map { if (it.id == id) it.copy(name = name) else it }

internal fun removeCategory(categories: List<SnippetCategory>, id: String): List<SnippetCategory> =
    categories.filterNot { it.id == id }

internal fun List<SnippetCategory>.hasName(name: String, exceptId: String? = null): Boolean =
    any { it.id != exceptId && it.name.equals(name, ignoreCase = true) }

internal fun List<CodeSnippet>.withoutCategory(categoryId: String): List<CodeSnippet> =
    map { if (it.categoryId == categoryId) it.copy(categoryId = null) else it }

@JvmName("regexWithoutCategory")
internal fun List<RegexReplacement>.withoutCategory(categoryId: String): List<RegexReplacement> =
    map { if (it.categoryId == categoryId) it.copy(categoryId = null) else it }

internal fun <T> List<T>.moveWithinGroup(
    id: String,
    delta: Int,
    idOf: (T) -> String,
    groupOf: (T) -> String?,
): List<T> {
    val index = indexOfFirst { idOf(it) == id }
    if (index < 0) return this
    val group = groupOf(this[index])
    val siblings = indices.filter { groupOf(this[it]) == group }
    val target = siblings.getOrNull(siblings.indexOf(index) + delta) ?: return this
    return toMutableList().apply {
        val moved = this[index]
        this[index] = this[target]
        this[target] = moved
    }
}

internal fun <T> List<T>.moveToGroupEdge(
    id: String,
    toTop: Boolean,
    idOf: (T) -> String,
    groupOf: (T) -> String?,
): List<T> {
    val index = indexOfFirst { idOf(it) == id }
    if (index < 0) return this
    val group = groupOf(this[index])
    val slots = indices.filter { groupOf(this[it]) == group }
    if (index == (if (toTop) slots.first() else slots.last())) return this
    val reordered = slots.map { this[it] }.toMutableList().apply {
        val moved = removeAt(slots.indexOf(index))
        if (toTop) add(0, moved) else add(moved)
    }
    return toMutableList().apply { slots.forEachIndexed { i, slot -> this[slot] = reordered[i] } }
}

internal fun List<SnippetCategory>.moveCategoryToEdge(id: String, toTop: Boolean): List<SnippetCategory> {
    val index = indexOfFirst { it.id == id }
    if (index < 0) return this
    return toMutableList().apply {
        val moved = removeAt(index)
        if (toTop) add(0, moved) else add(moved)
    }
}
