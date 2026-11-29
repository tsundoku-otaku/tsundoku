package eu.kanade.tachiyomi.data.backup.restore.restorers

import app.cash.sqldelight.async.coroutines.awaitAsOne
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.data.Database
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class CategoriesRestorer(
    private val database: Database = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
) {

    suspend operator fun invoke(backupCategories: List<BackupCategory>) {
        if (backupCategories.isNotEmpty()) {
            val dbCategories = getCategories.await()
            val dbCategoriesByName = dbCategories.groupByTo(mutableMapOf()) { it.name }
            var nextOrder = dbCategories.maxOfOrNull { it.order }?.plus(1) ?: 0

            val categories = backupCategories
                .sortedBy { it.order }
                .map {
                    // Names are unique in the UI and the user's category keeps the type they set, so a
                    // backup category it can't hold restores next to it under a typed name.
                    val name = dbCategoriesByName.restoreName(it.name, it.contentType)
                    dbCategoriesByName[name]?.restoreMatch(it.contentType)?.let { dbCategory -> return@map dbCategory }
                    val order = nextOrder++
                    database.categoriesQueries.insert(name, order, it.flags, it.contentType.toLong())
                    database.categoriesQueries.selectLastInsertedRowId()
                        .awaitAsOne()
                        .let { id -> it.toCategory(id).copy(name = name, order = order) }
                        .also { category -> dbCategoriesByName.getOrPut(name) { mutableListOf() }.add(category) }
                }

            libraryPreferences.categorizedDisplaySettings.set(
                (dbCategories + categories)
                    .distinctBy { it.flags }
                    .size > 1,
            )
        }
    }
}

/** Name a backup category restores under when a same-name category of an incompatible type exists. */
internal fun typedRestoreName(name: String, contentType: Int): String = when (contentType) {
    Category.CONTENT_TYPE_NOVEL -> "$name (Novel)"
    Category.CONTENT_TYPE_MANGA -> "$name (Manga)"
    else -> "$name (All)"
}

internal fun Map<String, List<Category>>.restoreName(name: String, contentType: Int): String {
    val typed = typedRestoreName(name, contentType)
    return generateSequence(1) { it + 1 }
        .map { n ->
            when (n) {
                1 -> name
                2 -> typed
                else -> "$typed ${n - 1}"
            }
        }
        .first { candidate -> get(candidate).orEmpty().let { it.isEmpty() || it.restoreMatch(contentType) != null } }
}

// The category CategoriesRestorer mapped the backup category to (same name, else typed name) wins over
// a same-name category that only fits the entry's type.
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
