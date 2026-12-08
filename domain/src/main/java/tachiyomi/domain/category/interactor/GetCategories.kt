package tachiyomi.domain.category.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository

@Inject
class GetCategories(
    private val categoryRepository: CategoryRepository,
) {

    fun subscribe(): Flow<List<Category>> {
        return categoryRepository.getAllAsFlow()
    }

    fun subscribe(mangaId: Long): Flow<List<Category>> {
        return categoryRepository.getCategoriesByMangaIdAsFlow(mangaId)
    }

    fun subscribeByContentType(contentType: Int): Flow<List<Category>> {
        return categoryRepository.getCategoriesByContentTypeAsFlow(contentType)
    }

    suspend fun await(): List<Category> {
        return categoryRepository.getAll()
    }

    suspend fun await(mangaId: Long): List<Category> {
        return categoryRepository.getCategoriesByMangaId(mangaId)
    }

    suspend fun awaitForMangas(mangaIds: List<Long>): Map<Long, List<Category>> {
        return categoryRepository.getCategoriesByMangaIds(mangaIds)
    }

    suspend fun awaitByContentType(contentType: Int): List<Category> {
        return categoryRepository.getCategoriesByContentType(contentType)
    }
}
