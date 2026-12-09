package tachiyomi.data.category

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class CategoryRepositoryImpl(
    private val database: Database,
) : CategoryRepository {

    override suspend fun get(id: Long): Category? {
        return database.categoryQueries
            .getCategory(id, ::mapCategory)
            .awaitAsOneOrNull()
    }

    override suspend fun getAll(): List<Category> {
        return database.categoryQueries
            .getCategories(::mapCategory)
            .awaitAsList()
    }

    override fun getAllAsFlow(): Flow<List<Category>> {
        return database.categoryQueries
            .getCategories(::mapCategory)
            .subscribeToList()
    }

    override suspend fun getCategoriesByMangaId(mangaId: Long): List<Category> {
        return database.categoryQueries
            .getCategoriesByMangaId(mangaId, ::mapCategory)
            .awaitAsList()
    }

    override fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>> {
        return database.categoryQueries
            .getCategoriesByMangaId(mangaId, ::mapCategory)
            .subscribeToList()
    }

    override suspend fun getCategoriesByMangaIds(mangaIds: List<Long>): Map<Long, List<Category>> {
        if (mangaIds.isEmpty()) return emptyMap()

        val resultMap = mutableMapOf<Long, MutableList<Category>>()
        mangaIds.chunked(500).forEach { chunk ->
            database.categoryQueries.getCategoriesByMangaIds(chunk) { mangaId, id, name, order, flags, contentType ->
                resultMap.getOrPut(mangaId) { mutableListOf() }
                    .add(mapCategory(id, name, order, flags, contentType))
            }.awaitAsList()
        }
        return resultMap
    }

    override suspend fun getAllMangaCategoryPairs(): List<Pair<Long, Long>> {
        return database.manga_categoryQueries.getAllMangaCategoryPairs { mangaId, categoryId ->
            mangaId to categoryId
        }.awaitAsList()
    }

    override suspend fun getCategoriesByContentType(contentType: Int): List<Category> {
        return database.categoryQueries.getCategoriesByContentType(contentType.toLong(), ::mapCategory).awaitAsList()
    }

    override fun getCategoriesByContentTypeAsFlow(contentType: Int): Flow<List<Category>> {
        return database.categoryQueries.getCategoriesByContentType(
            contentType.toLong(),
            ::mapCategory,
        ).subscribeToList()
    }

    override suspend fun insert(category: NewCategory) {
        database.categoryQueries.insert(
            name = category.name,
            flags = category.flags,
            contentType = category.contentType.toLong(),
        )
    }

    override suspend fun insertAll(categories: List<NewCategory>) {
        database.transaction {
            categories.forEach { insert(it) }
        }
    }

    override suspend fun updateName(categoryId: Long, name: String) {
        database.categoryQueries.updateName(name = name, id = categoryId)
    }

    override suspend fun getMangaIdsNotMatchingType(categoryId: Long, contentType: Int): List<Long> {
        val isNovel = contentType.isNovelTypeOrNull() ?: return emptyList()
        return database.categoryQueries.getMangaIdsNotMatchingType(categoryId, isNovel).awaitAsList()
    }

    override suspend fun updateContentType(categoryId: Long, contentType: Int, name: String?): List<Long> {
        return database.transactionWithResult {
            if (name != null) database.categoryQueries.updateName(name = name, id = categoryId)
            val removed = contentType.isNovelTypeOrNull()?.let {
                val ids = database.categoryQueries.getMangaIdsNotMatchingType(categoryId, it).awaitAsList()
                database.categoryQueries.deleteMangaNotMatchingType(categoryId, it)
                ids
            }.orEmpty()
            database.categoryQueries.updateContentType(contentType.toLong(), categoryId)
            removed
        }
    }

    private fun Int.isNovelTypeOrNull(): Boolean? = when (this) {
        Category.CONTENT_TYPE_MANGA -> false
        Category.CONTENT_TYPE_NOVEL -> true
        else -> null
    }

    override suspend fun updateFlags(categoryId: Long, flags: Long) {
        database.categoryQueries.updateFlags(flags = flags, id = categoryId)
    }

    override suspend fun updateAllFlags(flags: Long) {
        database.categoryQueries.updateAllFlags(flags = flags)
    }

    override suspend fun updateAllOrders(orderedIds: List<Long>) {
        database.transaction {
            val current = database.categoryQueries.getUserCategoryIds().awaitAsList()
            val ids = orderedIds.filter { it in current } + current.filterNot { it in orderedIds }
            ids.forEachIndexed { index, categoryId ->
                database.categoryQueries.updateOrder(order = -index - 2L, id = categoryId)
            }
            ids.forEachIndexed { index, categoryId ->
                database.categoryQueries.updateOrder(order = index.toLong(), id = categoryId)
            }
        }
    }

    override suspend fun delete(categoryId: Long) {
        database.categoryQueries.delete(id = categoryId)
    }

    private fun mapCategory(
        id: Long,
        name: String,
        order: Long,
        flags: Long,
        contentType: Long,
    ): Category {
        return Category(
            id = id,
            name = name,
            order = order,
            flags = flags,
            contentType = contentType.toInt(),
        )
    }
}
