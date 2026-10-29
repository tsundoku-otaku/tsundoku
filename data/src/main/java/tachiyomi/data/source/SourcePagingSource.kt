package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.service.ListingAvailability
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicInteger

class SourceSearchPagingSource(
    source: Source,
    private val query: String,
    private val filters: FilterList,
) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return source.getSearchManga(currentPage, query, filters)
    }
}

class SourcePopularPagingSource(source: Source) : ListingPagingSource(source, ListingAvailability.Kind.Popular) {
    override suspend fun requestListing(page: Int): MangasPage = source.getPopularManga(page)
}

class SourceLatestPagingSource(source: Source) : ListingPagingSource(source, ListingAvailability.Kind.Latest) {
    override suspend fun requestListing(page: Int): MangasPage = source.getLatestUpdates(page)
}

abstract class ListingPagingSource(
    source: Source,
    private val kind: ListingAvailability.Kind,
    private val availability: ListingAvailability = Injekt.get(),
) : BaseSourcePagingSource(source) {

    abstract suspend fun requestListing(page: Int): MangasPage

    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        val page = try {
            requestListing(currentPage)
        } catch (e: UnsupportedOperationException) {
            markUnsupported(currentPage)
            throw e
        } catch (e: NotImplementedError) {
            markUnsupported(currentPage)
            throw UnsupportedOperationException(e.message, e)
        }
        if (page.mangas.isNotEmpty()) {
            availability.markAvailable(source.id, kind)
        } else if (currentPage == 1 && otherListingHasResults()) {
            availability.markEmpty(source.id, kind)
        }
        return page
    }

    private fun markUnsupported(currentPage: Int) {
        if (currentPage != 1) return
        if (kind == ListingAvailability.Kind.Popular && !source.supportsLatest) return
        availability.markUnsupported(source.id, kind)
    }

    private suspend fun otherListingHasResults(): Boolean {
        val other = when (kind) {
            ListingAvailability.Kind.Popular -> ListingAvailability.Kind.Latest
            ListingAvailability.Kind.Latest -> ListingAvailability.Kind.Popular
        }
        if (other == ListingAvailability.Kind.Latest && !source.supportsLatest) return false
        if (!availability.isAvailable(source.id, other)) return false
        if (availability.hasResults(source.id, other)) return true
        return runCatching {
            when (other) {
                ListingAvailability.Kind.Popular -> source.getPopularManga(1)
                ListingAvailability.Kind.Latest -> source.getLatestUpdates(1)
            }.mangas.isNotEmpty()
        }.getOrDefault(false)
    }
}

abstract class BaseSourcePagingSource(
    protected val source: Source,
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
) : SourcePagingSource() {

    private val seenManga = hashSetOf<String>()
    private var lastLoadTime = 0L

    // Track highest page loaded for UI display
    private var highestPageLoaded = 0

    // Capture the generation at creation time — only update the shared counter
    // if this instance's generation still matches (prevents stale paging sources
    // from corrupting the counter after a listing switch).
    private val myGeneration = generation.get()

    abstract suspend fun requestNextPage(currentPage: Int): MangasPage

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

            val startTime = System.currentTimeMillis()
            val mangasPage = withIOContext {
                requestNextPage(page.toInt())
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
