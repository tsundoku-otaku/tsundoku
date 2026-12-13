package tachiyomi.data.updates

import app.cash.sqldelight.async.coroutines.awaitAsList
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.repository.UpdatesRepository
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class UpdatesRepositoryImpl(
    private val database: Database,
) : UpdatesRepository {

    override suspend fun awaitWithRead(
        read: Boolean,
        after: Instant,
        limit: Long,
        offset: Long,
    ): List<UpdatesWithRelations> {
        return database.updatesQueries.getUpdatesByReadStatus(
            read = read,
            after = after,
            limit = limit,
            offset = offset,
            mapper = ::mapUpdatesWithRelations,
        ).awaitAsList()
    }

    override fun subscribeAll(
        after: Instant,
        limit: Long,
        offset: Long,
        unread: Boolean?,
        started: Boolean?,
        bookmarked: Boolean?,
        hideExcludedScanlators: Boolean,
        includedCategories: List<Long>,
        excludedCategories: List<Long>,
    ): Flow<List<UpdatesWithRelations>> {
        return database.updatesQueries.getRecentUpdates(
            after = after,
            limit = limit,
            offset = offset,
            filterUnread = unread,
            filterStarted = started,
            filterBookmarked = bookmarked,
            hideExcludedScanlators = hideExcludedScanlators.toLong(),
            includedEmpty = includedCategories.isEmpty(),
            excludedEmpty = excludedCategories.isEmpty(),
            includedCategories = includedCategories,
            excludedCategories = excludedCategories,
            mapper = ::mapUpdatesWithRelations,
        ).subscribeToList()
    }

    override fun subscribeWithRead(
        read: Boolean,
        after: Instant,
        limit: Long,
        offset: Long,
    ): Flow<List<UpdatesWithRelations>> {
        return database.updatesQueries.getUpdatesByReadStatus(
            read = read,
            after = after,
            limit = limit,
            offset = offset,
            mapper = ::mapUpdatesWithRelations,
        ).subscribeToList()
    }

    private fun mapUpdatesWithRelations(
        mangaId: Long,
        mangaTitle: String,
        chapterId: Long,
        chapterName: String,
        chapterNumber: Double,
        scanlator: String?,
        chapterUrl: String,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Int,
        sourceId: Long,
        favorite: Boolean,
        thumbnailUrl: String?,
        coverLastModified: Instant?,
        dateUpload: Instant?,
        dateFetch: Instant,
        excludedScanlator: String?,
    ): UpdatesWithRelations = UpdatesWithRelations(
        mangaId = mangaId,
        mangaTitle = mangaTitle,
        chapterId = chapterId,
        chapterName = chapterName,
        chapterNumber = chapterNumber,
        scanlator = scanlator,
        chapterUrl = chapterUrl,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        sourceId = sourceId,
        dateFetch = dateFetch,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = sourceId,
            isMangaFavorite = favorite,
            url = thumbnailUrl,
            lastModified = coverLastModified,
        ),
    )
}
