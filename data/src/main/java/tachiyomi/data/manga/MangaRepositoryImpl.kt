@file:Suppress("ktlint:standard:max-line-length", "ktlint:standard:property-naming")

package tachiyomi.data.manga

import app.cash.sqldelight.ExecutableQuery
import app.cash.sqldelight.Query
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.core.common.extensions.EMPTY
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.AlternativeTitlesColumnAdapter
import tachiyomi.data.Database
import tachiyomi.data.InstantColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne
import tachiyomi.data.subscribeToOneOrNull
import tachiyomi.domain.library.model.LibraryKeyedPage
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibraryMangaForUpdate
import tachiyomi.domain.library.model.LibraryPageCursor
import tachiyomi.domain.library.model.LibraryPageSpec
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaSelectionMetric
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.DuplicateGroup
import tachiyomi.domain.manga.repository.DuplicatePair
import tachiyomi.domain.manga.repository.FavoriteMetadataMatches
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.time.Clock
import kotlin.time.Instant

private const val AGGREGATE_CHUNK_SIZE = 400

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class MangaRepositoryImpl(
    private val database: Database,
    private val driver: SqlDriver,
    private val libraryPreferences: LibraryPreferences,
) : MangaRepository {

    override suspend fun getMangaById(id: Long): Manga {
        return database.mangaQueries.getMangaById(id, MangaMapper::mapManga).awaitAsOne()
    }

    override suspend fun getMangaByIdOrNull(id: Long): Manga? = getMangasByIds(listOf(id)).firstOrNull()

    override suspend fun getMangasByIds(ids: List<Long>): List<Manga> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(SQLITE_VARIABLE_LIMIT).flatMap { chunk ->
            database.mangaQueries.getMangasByIds(chunk, MangaMapper::mapManga).awaitAsList()
        }
    }

    override suspend fun clearDescriptionsForMangaIds(ids: List<Long>) {
        clearFieldsForMangaIds(ids) { database.mangaQueries.clearDescriptionsForIds(it) }
    }

    override suspend fun clearGenresForMangaIds(ids: List<Long>) {
        clearFieldsForMangaIds(ids) { database.mangaQueries.clearGenresForIds(it) }
    }

    override suspend fun clearDescriptionsAndGenresForMangaIds(ids: List<Long>) {
        clearFieldsForMangaIds(ids) { database.mangaQueries.clearDescriptionsAndGenresForIds(it) }
    }

    override suspend fun clearCoversForMangaIds(ids: List<Long>, coverLastModified: Instant) {
        clearFieldsForMangaIds(ids) { database.mangaQueries.clearThumbnailsForIds(coverLastModified, it) }
    }

    private suspend fun clearFieldsForMangaIds(ids: List<Long>, statement: suspend (List<Long>) -> Unit) {
        if (ids.isEmpty()) return
        try {
            database.transaction {
                ids.chunked(SQLITE_VARIABLE_LIMIT).forEach { statement(it) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    override fun getMangaByIdAsFlow(id: Long): Flow<Manga> {
        return database.mangaQueries.getMangaById(id, MangaMapper::mapManga).subscribeToOne()
    }

    override suspend fun getMemo(mangaId: Long): JsonObject {
        return database.mangaQueries.getMemoById(mangaId).awaitAsOneOrNull() ?: JsonObject.EMPTY
    }

    override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        return database.mangaQueries
            .getMangaByUrlAndSource(sourceId = sourceId, remoteUrl = url, mapper = MangaMapper::mapManga)
            .awaitAsOneOrNull()
    }

    override suspend fun getLiteMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        return database.mangaQueries
            .getLiteMangaByUrlAndSource(sourceId = sourceId, remoteUrl = url) {
                    id,
                    source,
                    remoteUrl,
                    title,
                    cover,
                    favoriteAt,
                    lastUpdate,
                    nextUpdate,
                    coverLastModified,
                ->
                Manga.create().copy(
                    id = id,
                    source = source,
                    url = remoteUrl,
                    title = title,
                    thumbnailUrl = cover,
                    favoriteAt = favoriteAt,
                    lastUpdate = lastUpdate,
                    nextUpdate = nextUpdate,
                    coverLastModified = coverLastModified,
                )
            }
            .awaitAsOneOrNull()
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        return database.mangaQueries
            .getMangaByUrlAndSource(sourceId = sourceId, remoteUrl = url, mapper = MangaMapper::mapManga)
            .subscribeToOneOrNull()
    }

    override suspend fun getFavorites(): List<Manga> {
        return database.mangaQueries.getFavorites(MangaMapper::mapManga).awaitAsList()
    }

    override suspend fun getFavoritesPaged(limit: Long, offset: Long): List<Manga> {
        return database.mangaQueries.getFavoritesPaged(limit, offset, MangaMapper::mapManga).awaitAsList()
    }

    override suspend fun getFavoritesCount(): Long {
        return database.mangaQueries.getFavoritesCount().awaitAsOne()
    }

    override suspend fun getFavoritesEntry(): List<Manga> {
        return database.mangaQueries.getFavoritesEntry(MangaMapper::mapMangaEntry).awaitAsList()
    }

    override suspend fun getFavoritesEntryPaged(afterId: Long, limit: Long): List<Manga> {
        return database.mangaQueries.getFavoritesEntryPaged(afterId, limit, MangaMapper::mapMangaEntry).awaitAsList()
    }

    override fun getFavoritesEntryBySourceId(sourceId: Long): Flow<List<Manga>> {
        return database.mangaQueries.getFavoritesEntryBySourceId(sourceId, MangaMapper::mapMangaEntry).subscribeToList()
    }

    override suspend fun getFavoriteSourceAndUrl(): List<Pair<Long, String>> {
        val now = System.currentTimeMillis()
        if (cachedFavoriteSourceUrl != null && now - favoriteSourceUrlCacheTimestamp < FAVORITE_URL_CACHE_VALIDITY_MS) {
            return cachedFavoriteSourceUrl!!
        }

        val result = database.mangaQueries.getFavoriteSourceAndUrl { source, url -> source to url }.awaitAsList()

        cachedFavoriteSourceUrl = result
        favoriteSourceUrlCacheTimestamp = now
        return result
    }

    override suspend fun getFavoriteIdUrlAndSource(): List<Triple<Long, String, Long>> {
        return database.mangaQueries.getFavoriteIdUrlAndSource { id, url, source -> Triple(id, url, source) }
            .awaitAsList()
    }

    override suspend fun getFavoriteIdAndGenre(): List<Pair<Long, List<String>?>> {
        return database.mangaQueries.getFavoriteIdAndGenre { id, genre ->
            id to genre
        }.awaitAsList()
    }

    override suspend fun getFavoriteIdAndTotalCount(): List<Pair<Long, Long>> {
        return database.mangaQueries.getFavoriteIdAndTotalCount { id, totalCount ->
            id to totalCount
        }.awaitAsList()
    }

    override suspend fun getReadMangaNotInLibrary(): List<Manga> {
        return database.mangaQueries.getReadMangaNotInLibrary(MangaMapper::mapManga).awaitAsList()
    }

    @Volatile
    private var cachedLibraryManga: List<LibraryManga>? = null

    @Volatile
    private var cacheTimestamp: Long = 0
    private val CACHE_VALIDITY_MS = Long.MAX_VALUE

    @Volatile
    private var cachedFavoriteSourceUrl: List<Pair<Long, String>>? = null

    @Volatile
    private var favoriteSourceUrlCacheTimestamp: Long = 0
    private val FAVORITE_URL_CACHE_VALIDITY_MS = 10000L // 10 seconds

    private fun invalidateLibraryCacheInternal() {
        cachedLibraryManga = null
        cacheTimestamp = 0
    }

    override fun invalidateLibraryCache() {
        invalidateLibraryCacheInternal()
    }

    private fun invalidateFavoriteUrlCache() {
        cachedFavoriteSourceUrl = null
        favoriteSourceUrlCacheTimestamp = 0
    }

    override suspend fun getLibraryManga(useCache: Boolean): List<LibraryManga> {
        val caller = Thread.currentThread().stackTrace.take(15).joinToString("\\n  ") {
            "${it.className}.${it.methodName}:${it.lineNumber}"
        }
        val now = System.currentTimeMillis()
        if (useCache && cachedLibraryManga != null && now - cacheTimestamp < CACHE_VALIDITY_MS) {
            logcat(LogPriority.DEBUG) {
                "MangaRepositoryImpl.getLibraryManga: Using CACHE (age=${now - cacheTimestamp}ms, size=${cachedLibraryManga?.size})"
            }
            return cachedLibraryManga!!
        }

        logcat(LogPriority.WARN) {
            "MangaRepositoryImpl.getLibraryManga: Executing DB query (cache invalid/expired)\\nFull call stack:\\n  $caller"
        }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.libraryGrid(MangaMapper::mapLibraryManga).awaitAsList()

        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getLibraryManga: Query completed in ${queryDuration}ms, returned ${result.size} items"
        }

        if (useCache) {
            cachedLibraryManga = result
            cacheTimestamp = now
        }
        return result
    }

    override suspend fun getLibraryMangaPage(
        categoryId: Long,
        isNovel: Boolean?,
        limit: Long?,
        offset: Long,
        spec: LibraryPageSpec,
        smallCategory: Boolean,
    ): List<LibraryManga> {
        val query = LibraryPageSql.page(categoryId, isNovel, spec, limit, offset, smallCategory)
        return RawQuery(driver, query, ::mapLibraryPageRow).awaitAsList()
    }

    override suspend fun getLibraryMangaKeyedPage(
        categoryId: Long,
        isNovel: Boolean?,
        limit: Long,
        offset: Long,
        after: LibraryPageCursor?,
        spec: LibraryPageSpec,
        smallCategory: Boolean,
    ): LibraryKeyedPage {
        val query = LibraryPageSql.keyedPage(categoryId, isNovel, spec, limit, offset, after, smallCategory)
        val textKey = LibraryPageSql.hasTextKey(spec)
        val rows = RawQuery(driver, query) { cursor ->
            val key: Any = if (textKey) cursor.getString(KEY_COLUMN)!! else cursor.getLong(KEY_COLUMN)!!
            mapLibraryPageRow(cursor) to key
        }.awaitAsList()
        val last = rows.lastOrNull()?.let { (row, key) -> LibraryPageCursor(key, row.id) }
        return LibraryKeyedPage(rows.map { it.first }, last)
    }

    override suspend fun getLibraryMangaPageIds(
        categoryId: Long,
        isNovel: Boolean?,
        limit: Long,
        spec: LibraryPageSpec,
        smallCategory: Boolean,
        bySource: Boolean,
    ): List<Long> {
        val query = LibraryPageSql.ids(categoryId, isNovel, spec, limit, smallCategory, bySource)
        return RawQuery(driver, query) { it.getLong(0)!! }.awaitAsList()
    }

    override suspend fun getLibraryMangaPageRows(
        ids: List<Long>,
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
    ): List<LibraryManga> {
        if (ids.isEmpty()) return emptyList()
        val query = LibraryPageSql.rows(ids, categoryId, isNovel, spec)
        return RawQuery(driver, query, ::mapLibraryPageRow).awaitAsList()
    }

    override suspend fun isLibraryPageSourceDriven(spec: LibraryPageSpec, maxRows: Long): Boolean {
        val sources = LibraryPageSql.pinnedSources(spec) ?: return false
        val rows = RawQuery(driver, LibraryPageSql.countSourceRows(sources, maxRows + 1)) { it.getLong(0)!! }
            .awaitAsOne()
        return rows <= maxRows
    }

    override suspend fun countCategoryMembers(categoryId: Long, isNovel: Boolean?, limit: Long): Long {
        return RawQuery(driver, LibraryPageSql.categoryMembers(categoryId, isNovel, limit)) { it.getLong(0)!! }
            .awaitAsOne()
    }

    override suspend fun countLibraryMangaPage(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        smallCategory: Boolean,
        bySource: Boolean,
    ): Long {
        val query = LibraryPageSql.count(categoryId, isNovel, spec, smallCategory, bySource)
        return RawQuery(driver, query) { it.getLong(0)!! }.awaitAsOne()
    }

    override suspend fun countFavorites(isNovel: Boolean?): Long {
        return RawQuery(driver, LibraryPageSql.countFavorites(isNovel)) { it.getLong(0)!! }.awaitAsOne()
    }

    override suspend fun hasUncategorizedFavorites(isNovel: Boolean?, scanLimit: Long?): Boolean {
        val query = LibraryPageSql.hasUncategorized(isNovel, scanLimit)
        return RawQuery(driver, query) { it.getLong(0)!! }.awaitAsOne() != 0L
    }

    override fun libraryTableChanges(): Flow<Unit> = callbackFlow {
        val listener = Query.Listener { trySend(Unit) }
        driver.addListener("manga", "manga_category", listener = listener)
        awaitClose { driver.removeListener("manga", "manga_category", listener = listener) }
    }.conflate()

    override fun categoryMembershipChanges(): Flow<Unit> = callbackFlow {
        val listener = Query.Listener { trySend(Unit) }
        driver.addListener("manga_category", listener = listener)
        awaitClose { driver.removeListener("manga_category", listener = listener) }
    }.conflate()

    override suspend fun ensureLibraryPagingIndexes(onBuild: () -> Unit): Boolean {
        val existing = RawQuery(
            driver,
            LibraryPageQuery(
                "SELECT name, sql FROM sqlite_master WHERE type = 'index' AND tbl_name = 'manga'",
                emptyList(),
            ),
        ) { it.getString(0)!! to it.getString(1) }.awaitAsList().toMap()
        val statements = LibraryPageSql.createIndexStatements()
        val outdated = LibraryPageSql.indexes.indices.filter { index ->
            val definition = existing[LibraryPageSql.indexes[index].first]
            definition == null ||
                LibraryPageSql.normalizeDdl(definition) != LibraryPageSql.normalizeDdl(statements[index])
        }
        if (outdated.isEmpty()) return false
        onBuild()
        outdated.forEachIndexed { i, index ->
            // Each build holds the write lock; a pause between them lets queued writes through
            // instead of failing with "database is locked".
            if (i > 0) delay(INDEX_BUILD_PAUSE_MS)
            driver.execute(null, "DROP INDEX IF EXISTS ${LibraryPageSql.indexes[index].first}", 0).await()
            driver.execute(null, statements[index], 0).await()
        }
        // The index build leaves a WAL about as big as the indexes.
        RawQuery(driver, LibraryPageQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyList())) { it.getLong(0) ?: 0L }
            .awaitAsList()
        return true
    }

    override suspend fun markFavoritesAsNovel(sourceIds: List<Long>) {
        if (sourceIds.isEmpty()) return
        val placeholders = LibraryPageSql.placeholders(sourceIds.size)
        val changed = driver.execute(
            null,
            "UPDATE manga SET state_is_novel = 1 " +
                "WHERE user_favorite_at IS NOT NULL AND state_is_novel = 0 AND source_id IN ($placeholders)",
            sourceIds.size,
        ) {
            sourceIds.forEachIndexed { index, id -> bindLong(index, id) }
        }.await()
        // Raw driver writes skip SQLDelight's query notifications.
        if (changed > 0) driver.notifyListeners("manga")
    }

    private fun mapLibraryPageRow(cursor: SqlCursor): LibraryManga = MangaMapper.mapLibraryManga(
        id = cursor.getLong(0)!!,
        sourceId = cursor.getLong(1)!!,
        remoteUrl = cursor.getString(2)!!,
        remoteGenre = cursor.getString(3)?.let(StringListColumnAdapter::decode),
        remoteTitle = cursor.getString(4)!!,
        remoteStatus = cursor.getLong(5)!!,
        remoteCover = cursor.getString(6),
        userFavoriteAt = cursor.getLong(7)?.let(InstantColumnAdapter::decode),
        stateChapterLastUpdate = cursor.getLong(8)?.let(InstantColumnAdapter::decode),
        stateChapterNextUpdate = cursor.getLong(9)?.let(InstantColumnAdapter::decode),
        stateCoverLastModified = cursor.getLong(10)?.let(InstantColumnAdapter::decode),
        stateChapterFetchInterval = cursor.getLong(11)!!,
        stateIsNovel = cursor.getLong(12)!! != 0L,
        stateTotalCount = cursor.getLong(13)!!,
        stateReadCount = cursor.getLong(14)!!,
        stateLatestUpload = cursor.getLong(15)!!,
        stateChapterFetchedAt = cursor.getLong(16)!!,
        stateLastRead = cursor.getLong(17)!!,
        stateBookmarkCount = cursor.getLong(18)!!,
        categories = cursor.getString(19)!!,
    )

    private class RawQuery<T : Any>(
        private val driver: SqlDriver,
        private val query: LibraryPageQuery,
        mapper: (SqlCursor) -> T,
    ) : ExecutableQuery<T>(mapper) {
        override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> {
            return driver.executeQuery(null, query.sql, mapper, query.args.size) {
                query.args.forEachIndexed { index, arg ->
                    when (arg) {
                        is Long -> bindLong(index, arg)
                        is String -> bindString(index, arg)
                        else -> error("Unsupported argument type ${arg::class}")
                    }
                }
            }
        }
    }

    override suspend fun getLibraryMangaById(mangaId: Long): LibraryManga? {
        return database.mangaQueries.libraryGridById(mangaId, MangaMapper::mapLibraryManga).awaitAsOneOrNull()
    }

    override suspend fun getLibraryMangaByIds(mangaIds: List<Long>): List<LibraryManga> {
        if (mangaIds.isEmpty()) return emptyList()
        return database.mangaQueries.libraryGridByIds(mangaIds, MangaMapper::mapLibraryManga).awaitAsList()
    }

    override suspend fun getLibraryMangaForUpdate(): List<LibraryMangaForUpdate> {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.getLibraryMangaForUpdate: Executing lightweight query" }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.libraryForUpdate(MangaMapper::mapLibraryMangaForUpdate).awaitAsList()
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getLibraryMangaForUpdate: Query completed in ${queryDuration}ms, returned ${result.size} items"
        }
        return result
    }

    override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.getLibraryMangaAsFlow: Creating new Flow subscription" }
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.getLibraryMangaAsFlow: Executing libraryGrid query" }
        return database.mangaQueries.libraryGrid(MangaMapper::mapLibraryManga).subscribeToList()
            // Log when debounce passes through
            .onEach { list ->
                logcat(LogPriority.INFO) {
                    "MangaRepositoryImpl.getLibraryMangaAsFlow: Flow emitting ${list.size} items (after debounce)"
                }
            }
            // Debounce to prevent rapid re-queries when multiple table changes occur
            // (e.g., adding manga triggers changes to manga, chapter, manga_category)
            // 500ms allows batched operations to complete before triggering query
            .debounce(500)
            // Skip emissions if the resulting list hasn't changed
            .distinctUntilChanged()
    }

    override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> {
        return database.mangaQueries.getFavoriteBySourceId(sourceId, MangaMapper::mapManga).subscribeToList()
    }

    override suspend fun getDuplicateLibraryManga(
        id: Long,
        title: String,
        altTitles: List<String>,
        limit: Long,
    ): List<MangaWithChapterCount> {
        val altTitlesEncoded = altTitles.takeIf {
            it.isNotEmpty()
        }?.let(AlternativeTitlesColumnAdapter::encode).orEmpty()
        return database.mangaQueries.getDuplicateLibraryManga(
            id,
            title,
            altTitlesEncoded,
            limit,
            MangaMapper::mapMangaWithChapterCount,
        ).awaitAsList()
    }

    override suspend fun findDuplicatesExact(includeBlank: Boolean): List<DuplicateGroup> {
        return database.mangaQueries.findDuplicatesExact(includeBlank) { normalizedTitle, ids, count ->
            DuplicateGroup(
                normalizedTitle = normalizedTitle ?: "",
                ids =
                ids?.let { idString -> idString.split(",").mapNotNull { id -> id.toLongOrNull() } }
                    ?: emptyList(),
                count = count.toInt(),
            )
        }.awaitAsList()
    }

    override suspend fun findDuplicatesContains(): List<DuplicatePair> {
        return database.mangaQueries.findDuplicatesContains { idA, titleA, idB, titleB ->
            DuplicatePair(
                idA = idA,
                titleA = titleA,
                idB = idB,
                titleB = titleB,
            )
        }.awaitAsList()
    }

    override suspend fun findFavoriteIdsMatchingMetadata(
        matchAuthor: ((String) -> Boolean)?,
        matchArtist: ((String) -> Boolean)?,
        matchDescription: ((String) -> Boolean)?,
        matchAltTitle: ((List<String>) -> Boolean)?,
    ): FavoriteMetadataMatches {
        val authorIds = HashSet<Long>()
        val artistIds = HashSet<Long>()
        val descriptionIds = HashSet<Long>()
        val altTitleIds = HashSet<Long>()
        // Side-effecting mapper: each row's strings are matched and discarded as the cursor
        // streams, so the full favorite metadata is never held in memory at once.
        if (matchAltTitle != null) {
            database.mangaQueries.getFavoriteMetadataForSearch { id, author, artist, description, altTitles ->
                if (matchAuthor != null && author != null && matchAuthor(author)) authorIds.add(id)
                if (matchArtist != null && artist != null && matchArtist(artist)) artistIds.add(id)
                if (matchDescription != null && description != null && matchDescription(description)) {
                    descriptionIds.add(id)
                }
                if (!altTitles.isNullOrEmpty() && matchAltTitle(altTitles)) altTitleIds.add(id)
            }.awaitAsList()
        } else {
            // Skips the alternative_titles column entirely so its adapter never decodes when
            // alt-title matching wasn't requested (pref disabled or a field-scoped search).
            database.mangaQueries.getFavoriteMetadataForSearchBasic { id, author, artist, description ->
                if (matchAuthor != null && author != null && matchAuthor(author)) authorIds.add(id)
                if (matchArtist != null && artist != null && matchArtist(artist)) artistIds.add(id)
                if (matchDescription != null && description != null && matchDescription(description)) {
                    descriptionIds.add(id)
                }
            }.awaitAsList()
        }
        return FavoriteMetadataMatches(authorIds, artistIds, descriptionIds, altTitleIds)
    }

    override suspend fun getFavoriteIdAndTitle(): List<Pair<Long, String>> {
        return database.mangaQueries.getFavoriteIdAndTitle { id, title ->
            id to title
        }.awaitAsList()
    }

    override suspend fun getFavoriteIdsForCategory(categoryId: Long): List<Long> {
        return database.mangaQueries.getFavoriteIdsForCategory(categoryId).awaitAsList()
    }

    override suspend fun getFavoriteIdsMatchingLibraryFilter(
        excludedSourceIds: List<Long>,
        filterUnread: Long,
        filterStarted: Long,
        filterCompleted: Long,
        filterNovel: Long,
        filterChapterCount: Long,
        chapterCountThreshold: Long,
        includedTagsCsv: String,
    ): List<Long> {
        val excluded = excludedSourceIds.ifEmpty { listOf(-1L) }
        return database.mangaQueries.getFavoriteIdsMatchingLibraryFilter(
            excludedSourceIds = excluded,
            filterUnread = filterUnread,
            filterStarted = filterStarted,
            filterCompleted = filterCompleted,
            filterNovel = filterNovel,
            filterChapterCount = filterChapterCount,
            chapterCountThreshold = chapterCountThreshold,
            includedTagsCsv = includedTagsCsv,
        ).awaitAsList()
    }

    override suspend fun getFavoriteSelectionMetrics(categoryIds: List<Long>): List<MangaSelectionMetric> {
        val mapper = { id: Long, source: Long, title: String, totalCount: Long, readCount: Long ->
            MangaSelectionMetric(
                id = id,
                groupKey = title.trim().lowercase().ifBlank { id.toString() },
                source = source,
                title = title,
                chapterCount = totalCount.toInt(),
                readCount = readCount.toInt(),
            )
        }
        return if (categoryIds.isEmpty()) {
            database.mangaQueries.getFavoriteSelectionMetrics(mapper).awaitAsList()
        } else {
            database.mangaQueries.getFavoriteSelectionMetricsInCategories(categoryIds, mapper).awaitAsList()
        }
    }

    override suspend fun getSelectionMetricsForIds(ids: List<Long>): List<MangaSelectionMetric> {
        if (ids.isEmpty()) return emptyList()
        val mapper = { id: Long, source: Long, title: String, totalCount: Long, readCount: Long ->
            MangaSelectionMetric(
                id = id,
                groupKey = title.trim().lowercase().ifBlank { id.toString() },
                source = source,
                title = title,
                chapterCount = totalCount.toInt(),
                readCount = readCount.toInt(),
            )
        }
        return ids.chunked(500).flatMap { chunk ->
            database.mangaQueries.getSelectionMetricsForIds(chunk, mapper).awaitAsList()
        }
    }

    override suspend fun getTotalCountsForIds(ids: List<Long>): List<Pair<Long, Long>> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(500).flatMap { chunk ->
            database.mangaQueries.getTotalCountsForIds(chunk) { id, totalCount ->
                id to totalCount
            }.awaitAsList()
        }
    }

    override suspend fun getFavoriteGenres(): List<Pair<Long, List<String>?>> {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.getFavoriteGenres: Executing lightweight genres query" }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.getFavoriteGenres { id, genre ->
            // genre is already List<String>? via StringListColumnAdapter
            id to genre
        }.awaitAsList()
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteGenres: Query completed in ${queryDuration}ms, returned ${result.size} items"
        }
        return result
    }

    override suspend fun getFavoriteGenresWithSource(): List<Triple<Long, Long, List<String>?>> {
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteGenresWithSource: Executing lightweight genres with source query"
        }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.getFavoriteGenresWithSource { id, source, genre ->
            Triple(id, source, genre)
        }.awaitAsList()
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteGenresWithSource: Query completed in ${queryDuration}ms, returned ${result.size} items"
        }
        return result
    }

    override suspend fun getFavoriteGenreTagCounts(
        novelSourceIds: Set<Long>,
        wantNovel: Boolean?,
    ): Pair<Map<String, Int>, Int> {
        val counts = HashMap<String, Int>()
        var noTagsCount = 0
        // Side-effecting mapper: fold each row as the cursor streams it. awaitAsList still
        // builds a List<Unit> (one cheap singleton ref per row), but the genre sublists are
        // decoded and discarded per row instead of all being held simultaneously.
        database.mangaQueries.getFavoriteGenresWithSource { _, source, genre ->
            val isNovel = source in novelSourceIds
            if (wantNovel == null || wantNovel == isNovel) {
                if (genre.isNullOrEmpty()) {
                    noTagsCount++
                } else {
                    for (raw in genre) {
                        val tag = raw.trim()
                        if (tag.isNotEmpty()) counts[tag] = (counts[tag] ?: 0) + 1
                    }
                }
            }
        }.awaitAsList()
        return counts to noTagsCount
    }

    override suspend fun getFavoriteSourceUrlPairs(): List<Pair<Long, String>> {
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteSourceUrlPairs: Executing ultra-lightweight source+url query"
        }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.getFavoriteSourceAndUrlPairs { source, url ->
            source to url
        }.awaitAsList()
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteSourceUrlPairs: Query completed in ${queryDuration}ms, returned ${result.size} items"
        }
        return result
    }

    override suspend fun getFavoriteSourceIds(): List<Long> {
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteSourceIds: Executing ultra-lightweight source IDs query"
        }
        val queryStart = System.currentTimeMillis()
        val result = database.mangaQueries.getFavoriteSourceIds().awaitAsList()
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.getFavoriteSourceIds: Query completed in ${queryDuration}ms, returned ${result.size} sources"
        }
        return result
    }

    override suspend fun getMangaWithCounts(ids: List<Long>): List<MangaWithChapterCount> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(500).flatMap { chunk ->
            database.mangaQueries.getMangaWithCounts(chunk, MangaMapper::mapMangaWithChapterCount).awaitAsList()
        }
    }

    override suspend fun getMangaWithCountsLight(ids: List<Long>): List<MangaWithChapterCount> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(500).flatMap { chunk ->
            database.mangaQueries.getMangaWithCountsLight(chunk, MangaMapper::mapMangaWithChapterCount).awaitAsList()
        }
    }

    override suspend fun getMangaWithCountsLightWithGenre(ids: List<Long>): List<MangaWithChapterCount> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(500).flatMap { chunk ->
            database.mangaQueries.getMangaWithCountsLightWithGenre(
                chunk,
                MangaMapper::mapMangaWithChapterCount,
            ).awaitAsList()
        }
    }

    override suspend fun getGenresForIds(ids: List<Long>): Map<Long, List<String>?> {
        if (ids.isEmpty()) return emptyMap()
        val result = HashMap<Long, List<String>?>(ids.size)
        ids.chunked(500).forEach { chunk ->
            database.mangaQueries.getGenresForIds(chunk) { id, genre ->
                result[id] = genre
            }.awaitAsList()
        }
        return result
    }

    override suspend fun getUpcomingManga(
        statuses: Set<Long>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>> {
        val timeZone = TimeZone.currentSystemDefault()
        val startOfDay = Clock.System.now().toLocalDateTime(timeZone).date.atStartOfDayIn(timeZone)
        return database.mangaQueries
            .getUpcomingManga(
                startOfDay = startOfDay,
                statuses = statuses,
                includedEmpty = includedCategories.isEmpty(),
                includedCategories = includedCategories,
                excludedEmpty = excludedCategories.isEmpty(),
                excludedCategories = excludedCategories,
                mapper = MangaMapper::mapManga,
            )
            .subscribeToList()
    }

    override suspend fun resetViewerFlags(): Boolean {
        return try {
            database.mangaQueries.resetViewerFlags()
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean) {
        database.mangaQueries.deleteNonLibraryManga(sourceIds, keepReadManga.toLong())
    }

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
        database.transaction {
            database.manga_categoryQueries.deleteMangaCategoryByMangaId(mangaId)
            categoryIds.map { categoryId ->
                database.manga_categoryQueries.insert(mangaId, categoryId)
            }
        }
        // Categories are read from manga_category at query time, no cache update needed
        invalidateLibraryCacheInternal()
    }

    override suspend fun setMangasCategories(mangaIds: List<Long>, categoryIds: List<Long>) {
        database.transaction {
            // Delete all existing categories for the mangas first
            mangaIds.forEach { mangaId ->
                database.manga_categoryQueries.deleteMangaCategoryByMangaId(mangaId)
            }
            mangaIds.forEach { mangaId ->
                categoryIds.forEach { categoryId ->
                    database.manga_categoryQueries.insert(mangaId, categoryId)
                }
            }
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun addMangasCategories(mangaIds: List<Long>, categoryIds: List<Long>) {
        database.transaction {
            mangaIds.forEach { mangaId ->
                categoryIds.forEach { categoryId ->
                    database.manga_categoryQueries.insert(mangaId, categoryId)
                }
            }
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun removeMangasCategories(mangaIds: List<Long>, categoryIds: List<Long>) {
        if (mangaIds.isEmpty() || categoryIds.isEmpty()) return
        database.transaction {
            database.manga_categoryQueries.deleteBulkMangaCategories(mangaIds, categoryIds)
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun updateMangasCategories(
        mangaIds: List<Long>,
        addCategoryIds: List<Long>,
        removeCategoryIds: List<Long>,
    ) {
        if (mangaIds.isEmpty()) return
        database.transaction {
            if (removeCategoryIds.isNotEmpty()) {
                database.manga_categoryQueries.deleteBulkMangaCategories(mangaIds, removeCategoryIds)
            }
            mangaIds.forEach { mangaId ->
                addCategoryIds.forEach { categoryId ->
                    database.manga_categoryQueries.insert(mangaId, categoryId)
                }
            }
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun getExcludedScanlators(mangaId: Long): Set<String> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .awaitAsList()
            .toSet()
    }

    override suspend fun getExcludedScanlatorsByMangaIds(mangaIds: List<Long>): Map<Long, List<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaIds(mangaIds)
            .awaitAsList()
            .groupBy({ it.manga_id }, { it.scanlator })
    }

    override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .subscribeToList()
            .map { it.toSet() }
    }

    override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) {
        database.transaction {
            val current = database.excluded_scanlatorQueries
                .getExcludedScanlatorsByMangaId(mangaId)
                .awaitAsList()
                .toSet()
            excludedScanlators.minus(current).forEach { scanlator ->
                database.excluded_scanlatorQueries.insert(mangaId, scanlator)
            }
            val toRemove = current.minus(excludedScanlators)
            // An empty delete still tells every chapter query to run again
            if (toRemove.isNotEmpty()) {
                database.excluded_scanlatorQueries.remove(mangaId, toRemove)
            }
        }
    }

    override suspend fun update(update: MangaUpdate): Boolean {
        return try {
            partialUpdate(update)
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return try {
            partialUpdate(*mangaUpdates.toTypedArray())
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun insertNetworkManga(manga: List<Manga>): List<Manga> {
        val normalizeTags = normalizeTagsOnUpdate
        return database.transactionWithResult {
            manga.map {
                database.mangaQueries.insertNetworkManga(
                    sourceId = it.source,
                    remoteUrl = it.url,
                    remoteArtist = it.artist,
                    remoteAuthor = it.author,
                    remoteDescription = it.description,
                    remoteGenre = if (normalizeTags) it.genre?.let { g -> normalizeTagList(g) } else it.genre,
                    remoteTitle = it.title,
                    remoteAlternativeTitles = it.alternativeTitles,
                    remoteStatus = it.status,
                    remoteCover = it.thumbnailUrl,
                    userFavoriteAt = it.favoriteAt,
                    stateChapterLastUpdate = it.lastUpdate,
                    stateChapterNextUpdate = it.nextUpdate,
                    stateChapterFetchInterval = it.fetchInterval.toLong(),
                    stateInitialized = it.initialized,
                    userReaderFlags = it.viewerFlags,
                    userChapterFlags = it.chapterFlags,
                    stateCoverLastModified = it.coverLastModified,
                    remoteUpdateStrategy = it.updateStrategy,
                    stateIsNovel = it.isNovel,
                    remoteMemo = it.memo,
                    updateTitle = it.title.isNotBlank(),
                    updateCover = !it.thumbnailUrl.isNullOrBlank() && it.thumbnailUrl!!.contains("://"),
                    updateDetails = it.initialized,
                    mapper = MangaMapper::mapManga,
                )
                    .awaitAsOne()
            }
        }
    }

    override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean {
        return try {
            database.mangaQueries.updateRemote(
                remoteArtist = update.artist,
                remoteAuthor = update.author,
                remoteDescription = update.description,
                remoteGenre = if (normalizeTagsOnUpdate) update.genre?.let(::normalizeTagList) else update.genre,
                remoteTitle = update.title,
                remoteAlternativeTitles = update.alternativeTitles,
                remoteStatus = update.status,
                remoteCover = update.thumbnailUrl,
                stateInitialized = update.initialized,
                stateCoverLastModified = update.coverLastModified,
                remoteUpdateStrategy = update.updateStrategy,
                remoteMemo = update.memo,
                id = update.id,
            )
            invalidateLibraryCacheInternal()
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    private suspend fun partialUpdate(vararg mangaUpdates: MangaUpdate) {
        // Read the pref once per batch, not per row.
        val normalizeTags = normalizeTagsOnUpdate
        database.transaction {
            mangaUpdates.forEach { value ->
                val newGenre = if (normalizeTags) value.genre?.let { normalizeTagList(it) } else value.genre
                with(value) {
                    database.mangaQueries.update(
                        sourceId = source,
                        remoteUrl = url,
                        remoteArtist = artist,
                        remoteAuthor = author,
                        remoteDescription = description,
                        remoteGenre = newGenre,
                        remoteTitle = title,
                        remoteAlternativeTitles = alternativeTitles,
                        remoteStatus = status,
                        remoteCover = thumbnailUrl,
                        userFavoriteAtSet = isSet(::favoriteAt),
                        userFavoriteAt = favoriteAt,
                        stateChapterLastUpdate = lastUpdate,
                        stateChapterNextUpdate = nextUpdate,
                        stateChapterFetchInterval = fetchInterval?.toLong(),
                        stateInitialized = initialized,
                        userReaderFlags = viewerFlags,
                        userChapterFlags = chapterFlags,
                        stateCoverLastModified = coverLastModified,
                        id = id,
                        remoteUpdateStrategy = updateStrategy,
                        userNotes = notes,
                        stateIsNovel = isNovel,
                        remoteMemo = memo,
                    )
                }
            }
            val favoriteChangedIds = mangaUpdates.filter { it.isSet(it::favoriteAt) }.map { it.id }
            if (favoriteChangedIds.isNotEmpty()) {
                favoriteChangedIds.forEach { id ->
                    database.mangaQueries.recomputeAggregatesForManga(id)
                }
            }
        }
        // Always invalidate library cache since libraryGrid reads title, genre, cover,
        // status, etc. directly from the manga table - any field change may affect library display
        invalidateLibraryCacheInternal()
        if (mangaUpdates.any { it.isSet(it::favoriteAt) }) {
            invalidateFavoriteUrlCache()
        }
    }

    override suspend fun refreshLibraryCache() {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.refreshLibraryCache: Recomputing all aggregates" }
        val queryStart = System.currentTimeMillis()
        database.transaction {
            database.mangaQueries.recomputeAllAggregates()
        }
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.refreshLibraryCache: Aggregates recomputed in ${queryDuration}ms"
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun refreshLibraryCacheIncremental() {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.refreshLibraryCacheIncremental: Recomputing all aggregates" }
        val queryStart = System.currentTimeMillis()
        database.transaction {
            database.mangaQueries.recomputeAllAggregates()
        }
        val queryDuration = System.currentTimeMillis() - queryStart
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.refreshLibraryCacheIncremental: Completed in ${queryDuration}ms"
        }
        invalidateLibraryCacheInternal()
    }

    override suspend fun refreshLibraryCacheForManga(mangaId: Long) {
        logcat(LogPriority.DEBUG) {
            "MangaRepositoryImpl.refreshLibraryCacheForManga: Recomputing aggregates for manga $mangaId"
        }
        database.transaction {
            database.mangaQueries.recomputeAggregatesForManga(mangaId)
        }
    }

    override suspend fun refreshLibraryCacheForMangas(mangaIds: List<Long>) {
        if (mangaIds.isEmpty()) return
        logcat(LogPriority.INFO) {
            "MangaRepositoryImpl.refreshLibraryCacheForMangas: Recomputing aggregates for ${mangaIds.size} manga"
        }
        database.transaction {
            mangaIds.chunked(AGGREGATE_CHUNK_SIZE).forEach { chunk ->
                // SQLDelight can't compile UPDATE ... FROM.
                val idPlaceholders = LibraryPageSql.placeholders(chunk.size)
                val sql = """
                    |UPDATE manga
                    |SET state_total_count = agg.total_count, state_read_count = agg.read_count,
                    |    state_latest_upload = agg.latest_upload, state_chapter_fetched_at = agg.chapter_fetched_at,
                    |    state_last_read = agg.last_read, state_bookmark_count = agg.bookmark_count
                    |FROM (
                    |    SELECT
                    |        ids.id AS id,
                    |        coalesce(c.total_count, 0) AS total_count,
                    |        coalesce(c.read_count, 0) AS read_count,
                    |        coalesce(c.latest_upload, 0) AS latest_upload,
                    |        coalesce(c.chapter_fetched_at, 0) AS chapter_fetched_at,
                    |        coalesce(c.last_read, 0) AS last_read,
                    |        coalesce(c.bookmark_count, 0) AS bookmark_count
                    |    FROM manga ids
                    |    LEFT JOIN (
                    |        SELECT
                    |            chapter.manga_id AS id,
                    |            count(*) AS total_count,
                    |            sum(chapter.user_read) AS read_count,
                    |            max(chapter.remote_date_upload) AS latest_upload,
                    |            max(chapter.state_date_fetch) AS chapter_fetched_at,
                    |            max(history.read_at) AS last_read,
                    |            sum(chapter.user_bookmark) AS bookmark_count
                    |        FROM chapter
                    |        LEFT JOIN excluded_scanlator ON chapter.manga_id = excluded_scanlator.manga_id
                    |            AND chapter.remote_scanlator = excluded_scanlator.scanlator
                    |        LEFT JOIN history ON chapter.id = history.chapter_id
                    |        WHERE chapter.manga_id IN ($idPlaceholders) AND excluded_scanlator.scanlator IS NULL
                    |        GROUP BY chapter.manga_id
                    |    ) AS c ON c.id = ids.id
                    |    WHERE ids.id IN ($idPlaceholders)
                    |) AS agg
                    |WHERE manga.id = agg.id
                """.trimMargin()
                driver.execute(null, sql, chunk.size * 2) {
                    var i = 0
                    chunk.forEach { id -> bindLong(i++, id) }
                    chunk.forEach { id -> bindLong(i++, id) }
                }.await()
            }
        }
        // Raw driver writes skip SQLDelight's query notifications.
        driver.notifyListeners("manga")
    }

    /**
     * Canonical tag normalization: split each entry on `,` / `;` (sources may merge tags), trim,
     * title-case each word, drop blanks, dedupe case-insensitively keeping first occurrence. Shared
     * by [normalizeAllTags] and the on-write normalization gated by
     * [LibraryPreferences.normalizeTagsOnUpdate].
     */
    private fun normalizeTagList(genres: List<String>): List<String> {
        val seen = HashSet<String>()
        return genres
            .flatMap { tag -> tag.split(",", ";").map { it.trim() } }
            .map { tag ->
                tag.trim()
                    .split(" ")
                    .joinToString(" ") { word ->
                        word.lowercase().replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase() else it.toString()
                        }
                    }
            }
            .filter { it.isNotBlank() }
            .filter { tag ->
                val lowercased = tag.lowercase()
                seen.add(lowercased)
            }
    }

    private val normalizeTagsOnUpdate: Boolean
        get() = libraryPreferences.normalizeTagsOnUpdate.get()

    override suspend fun normalizeAllTags(): Int {
        logcat(LogPriority.INFO) { "MangaRepositoryImpl.normalizeAllTags: Starting tag normalization" }
        return try {
            val favoriteGenres = getFavoriteIdAndGenre()
            var count = 0
            database.transaction {
                favoriteGenres.forEach { (mangaId, genres) ->
                    if (!genres.isNullOrEmpty()) {
                        val normalized = normalizeTagList(genres)

                        // Only update if there's a difference
                        if (normalized != genres) {
                            database.mangaQueries.updateGenre(normalized.ifEmpty { null }, mangaId)
                            count++
                        }
                    }
                }
            }
            logcat(LogPriority.INFO) { "MangaRepositoryImpl.normalizeAllTags: Normalized tags for $count manga" }
            count
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to normalize tags" }
            0
        }
    }

    override suspend fun checkLibraryCacheIntegrity(): Pair<Long, Long> {
        // Aggregates live directly on the manga table, no separate cache exists.
        // Always report valid to avoid unnecessary recomputation on startup.
        return 0L to 0L
    }

    companion object {
        private const val SQLITE_VARIABLE_LIMIT = 900
        private const val INDEX_BUILD_PAUSE_MS = 1_000L
    }
}

// Right after the columns mapLibraryPageRow reads.
private const val KEY_COLUMN = 20
