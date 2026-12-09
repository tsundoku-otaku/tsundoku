package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource
import java.util.concurrent.atomic.AtomicInteger

class SourceSearchPagingSource(
    source: suspend () -> Source,
    private val query: String,
    private val filters: FilterList,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getSearchManga(currentPage, query, filters)
    }
}

class SourcePopularPagingSource(
    source: suspend () -> Source,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getPopularManga(currentPage)
    }
}

class SourceLatestPagingSource(
    source: suspend () -> Source,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getLatestUpdates(currentPage)
    }
}

abstract class BaseSourcePagingSource(
    private val source: suspend () -> Source,
    private val networkToLocalManga: NetworkToLocalManga,
) : SourcePagingSource() {

    private val seenManga = hashSetOf<String>()
    private var lastLoadTime = 0L

    // Track highest page loaded for UI display
    private var highestPageLoaded = 0

    // Capture the generation at creation time — only update the shared counter
    // if this instance's generation still matches (prevents stale paging sources
    // from corrupting the counter after a listing switch).
    private val myGeneration = generation.get()

    abstract suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Manga> {
        val page = params.key ?: 1

        return try {
            // Apply page load delay if page > 1 and delay is configured
            if (page > 1 && Companion.pageLoadDelayMs > 0) {
                val timeSinceLastLoad = System.currentTimeMillis() - lastLoadTime
                val remainingDelay = Companion.pageLoadDelayMs - timeSinceLastLoad
                if (remainingDelay > 0) {
                    delay(remainingDelay)
                }
            }

            val source = source()
            val mangasPage = withContext(Dispatchers.IO) {
                requestNextPage(source, page.toInt())
                    .takeIf { it.mangas.isNotEmpty() }
                    ?: throw NoResultsException()
            }
            lastLoadTime = System.currentTimeMillis()

            // Update global page tracker only if this paging source is still current
            if (myGeneration == generation.get() && page.toInt() > highestPageLoaded) {
                highestPageLoaded = page.toInt()
                _currentPage.value = highestPageLoaded
            }

            val manga = mangasPage.mangas
                .map { it.toDomainManga(source.id, source.isNovelSource()) }
                .filter { seenManga.add(it.url) }
                .let { networkToLocalManga(it) }

            LoadResult.Page(
                data = manga,
                prevKey = null,
                nextKey = if (mangasPage.hasNextPage) page + 1 else null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Long, Manga>): Long? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey ?: anchorPage?.nextKey
        }
    }

    companion object {
        // Page load delay in milliseconds (can be updated from UI preferences)
        var pageLoadDelayMs = 0L

        // Generation counter — incremented on every pager reset so stale paging
        // sources (from a previous listing/filter) don't update the shared counter.
        private val generation = AtomicInteger(0)

        // Global current page state for UI display
        private val _currentPage = MutableStateFlow(1)
        val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

        // Initial page for jump-to-page feature
        @Suppress("ktlint:standard:backing-property-naming")
        private var _initialPageOverride = 1

        // Reset page counter (call when creating new pager)
        // Also resets the initial page override so future searches start from page 1
        fun resetPageCounter() {
            generation.incrementAndGet()
            _initialPageOverride = 1
            _currentPage.value = 1
        }

        // Set initial page for next pager creation
        fun setInitialPage(page: Int) {
            generation.incrementAndGet()
            _initialPageOverride = page
            _currentPage.value = page
        }
    }
}

class NoResultsException : Exception()
