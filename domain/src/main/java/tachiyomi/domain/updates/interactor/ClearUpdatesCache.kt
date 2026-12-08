package tachiyomi.domain.updates.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.library.service.LibraryPreferences
import java.time.Instant

@Inject
class ClearUpdatesCache(
    private val libraryPreferences: LibraryPreferences,
) {
    suspend fun clearAll() {
        libraryPreferences.lastUpdatesClearedTimestamp.set(Instant.now().toEpochMilli())
    }
}
