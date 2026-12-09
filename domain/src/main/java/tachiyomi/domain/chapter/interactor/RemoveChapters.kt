package tachiyomi.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository

/**
 * Interactor for removing chapters from the database.
 * This permanently removes chapters, not just their downloads.
 */
@Inject
class RemoveChapters(
    private val chapterRepository: ChapterRepository,
) {

    suspend fun awaitByIds(chapterIds: List<Long>) {
        try {
            chapterRepository.updateFromRemote(removedIds = chapterIds, added = emptyList(), updated = emptyList())
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    suspend fun await(chapters: List<Chapter>) {
        awaitByIds(chapters.map { it.id })
    }

    suspend fun awaitByMangaIds(mangaIds: List<Long>) {
        try {
            chapterRepository.removeChaptersByMangaIds(mangaIds)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
}
