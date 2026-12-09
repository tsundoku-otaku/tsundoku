package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.service.LibraryPreferences

@Inject
class CategoriesRestorer(
    private val categoryRepository: CategoryRepository,
    private val getCategories: GetCategories,
    private val libraryPreferences: LibraryPreferences,
) {

    suspend operator fun invoke(backupCategories: List<BackupCategory>) {
        if (backupCategories.isEmpty()) return

        val dbCategories = getCategories.await()
        val categoriesByName = dbCategories.groupByTo(mutableMapOf()) { it.name }
        val backupNames = backupCategories.mapTo(mutableSetOf()) { it.name }

        val newCategories = backupCategories
            .sortedBy { it.order }
            .mapNotNull {
                val name = categoriesByName.restoreName(it.name, it.contentType, backupNames)
                if (categoriesByName[name]?.restoreMatch(it.contentType) != null) return@mapNotNull null
                // Not stored yet, only here so later backup categories see the name as taken
                categoriesByName.getOrPut(name) { mutableListOf() }.add(it.toCategory(id = -1).copy(name = name))
                NewCategory(name = name, flags = it.flags, contentType = it.contentType)
            }
        categoryRepository.insertAll(newCategories)

        val flags = buildSet {
            dbCategories.mapTo(this) { it.flags }
            newCategories.mapTo(this) { it.flags }
        }
        libraryPreferences.categorizedDisplaySettings.set(flags.size > 1)
    }
}

internal fun typedRestoreName(name: String, contentType: Int): String = when (contentType) {
    Category.CONTENT_TYPE_NOVEL -> "$name (Novel)"
    Category.CONTENT_TYPE_MANGA -> "$name (Manga)"
    else -> "$name (All)"
}

internal fun Map<String, List<Category>>.restoreName(
    name: String,
    contentType: Int,
    reserved: Set<String> = emptySet(),
): String {
    val typed = typedRestoreName(name, contentType)
    return generateSequence(1) { it + 1 }
        .map { n ->
            when (n) {
                1 -> name
                2 -> typed
                else -> "$typed ${n - 1}"
            }
        }
        .filter { candidate -> candidate == name || candidate !in reserved }
        .first { candidate -> get(candidate).orEmpty().let { it.isEmpty() || it.restoreMatch(contentType) != null } }
}

// Legacy backups restore novels with is_novel false, so only a novel flag can veto the mapped category
internal fun List<Category>.restoreTarget(typedName: List<Category>, contentType: Int, isNovel: Boolean): Category? {
    val mapped = restoreMatch(contentType) ?: typedName.restoreMatch(contentType)
    mapped?.takeIf { !isNovel || it.accepts(true) }?.let { return it }
    return firstOrNull { it.accepts(isNovel) } ?: typedName.firstOrNull { it.accepts(isNovel) }
}

private fun Category.accepts(isNovel: Boolean): Boolean = when (contentType) {
    Category.CONTENT_TYPE_NOVEL -> isNovel
    Category.CONTENT_TYPE_MANGA -> !isNovel
    else -> true
}

internal fun List<Category>.restoreMatch(contentType: Int): Category? =
    firstOrNull { it.contentType == contentType } ?: firstOrNull { it.contentType == Category.CONTENT_TYPE_ALL }
