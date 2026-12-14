package tachiyomi.domain.category.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository

@Inject
class SetCategoryContentType(
    private val categoryRepository: CategoryRepository,
) {

    suspend fun getMismatchedMangaIds(categoryId: Long, contentType: Int): List<Long> =
        categoryRepository.getMangaIdsNotMatchingType(categoryId, contentType)

    suspend fun await(categoryId: Long, contentType: Int, name: String? = null): Result = withContext(NonCancellable) {
        try {
            Result.Success(categoryRepository.updateContentType(categoryId, contentType, name))
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.InternalError(e)
        }
    }

    sealed interface Result {
        data class Success(val removedMangaIds: List<Long>) : Result
        data class InternalError(val error: Throwable) : Result
    }
}
