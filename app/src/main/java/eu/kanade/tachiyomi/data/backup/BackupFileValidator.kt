package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.serialization.protobuf.ProtoBuf
import tachiyomi.domain.source.service.SourceManager

@Inject
class BackupFileValidator(
    private val context: Context,
    private val sourceManager: SourceManager,
    private val trackerManager: TrackerManager,
    private val parser: ProtoBuf,
) {

    /**
     * Checks for critical backup file data.
     *
     * @return List of missing sources or missing trackers.
     */
    suspend fun validate(uri: Uri): Results {
        val backupSources = mutableListOf<BackupSource>()
        val trackerIds = mutableSetOf<Long>()
        val reader = BackupProtoReader(context)
        try {
            reader.read(uri) { fieldNumber, data ->
                when (fieldNumber) {
                    1 -> {
                        val migrated = BackupProtoMigration.migrateManga(data)
                        val manga = parser.decodeFromByteArray(BackupManga.serializer(), migrated)
                        manga.tracking.forEach { trackerIds.add(it.syncId.toLong()) }
                    }
                    101 -> {
                        val source = parser.decodeFromByteArray(BackupSource.serializer(), data)
                        backupSources.add(source)
                    }
                }
            }
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }

        val sources = backupSources.associate { it.sourceId to it.name }
        val missingSources = sources
            .filterKeys { sourceManager.get(it) == null }
            .map { (id, name) ->
                // Some backups store the id as the name, and sources without a stub were backed up with no name
                if (name.isBlank() || name.toLongOrNull() != null) {
                    sourceManager.getOrStub(id).toString()
                } else {
                    name
                }
            }
            .distinct()
            .sorted()

        val missingTrackers = trackerIds
            .mapNotNull { trackerManager.get(it) }
            .filter { !it.isLoggedIn }
            .map { it.name }
            .sorted()

        return Results(missingSources, missingTrackers)
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
    )
}
