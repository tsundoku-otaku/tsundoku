package tachiyomi.domain.library.model

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import kotlin.time.Instant

/**
 * Lightweight library manga model for update checks.
 * Contains only the fields needed for filtering which manga to update,
 * avoiding expensive fields like description, genre, etc.
 */
data class LibraryMangaForUpdate(
    val id: Long,
    val source: Long,
    val url: String,
    val title: String,
    val status: Long,
    val favoriteAt: Instant?,
    val lastUpdate: Instant?,
    val nextUpdate: Instant?,
    val updateStrategy: UpdateStrategy,
    val totalChapters: Long,
    val readCount: Long,
    val categories: List<Long>,
    val isNovel: Boolean,
) {
    val unreadCount: Long
        get() = totalChapters - readCount

    val hasStarted: Boolean
        get() = readCount > 0

    fun toManga(): tachiyomi.domain.manga.model.Manga {
        return tachiyomi.domain.manga.model.Manga(
            id = id,
            source = source,
            favoriteAt = favoriteAt,
            lastUpdate = lastUpdate,
            nextUpdate = nextUpdate,
            fetchInterval = 0,
            viewerFlags = 0,
            chapterFlags = 0,
            coverLastModified = null,
            url = url,
            title = title,
            artist = null,
            author = null,
            description = null,
            genre = null,
            status = status,
            thumbnailUrl = null,
            updateStrategy = updateStrategy,
            initialized = false,
            notes = "",
            alternativeTitles = emptyList(),
            memo = JsonObject.EMPTY,
            isNovel = isNovel,
        )
    }

    // Convert to LibraryManga for compatibility
    fun toLibraryManga(): LibraryManga {
        return LibraryManga(
            manga = toManga(),
            categories = categories,
            totalChapters = totalChapters,
            readCount = readCount,
            bookmarkCount = 0,
            latestUpload = null,
            chapterFetchedAt = null,
            lastRead = null,
        )
    }
}
