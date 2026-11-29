package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.track.TrackerManager
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

class BackupFileValidator(
    private val context: Context,

    private val sourceManager: SourceManager = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
) {

    /**
     * Checks for critical backup file data.
     *
     * @return List of missing sources or missing trackers.
     */
    suspend fun validate(uri: Uri): Results {
        val backupSources = mutableMapOf<Long, String>()
        val trackerIds = mutableSetOf<Long>()
        val reader = BackupProtoReader(context)
        try {
            reader.read(uri) { fieldNumber, data ->
                when (fieldNumber) {
                    1 -> {
                        scanMangaForTrackerIds(data, trackerIds)
                    }
                    101 -> {
                        scanSource(data)?.let { (id, name) ->
                            backupSources[id] = name
                        }
                    }
                }
            }
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }

        val missingSources = backupSources
            .filter { sourceManager.get(it.key) == null }
            .values.map {
                val id = it.toLongOrNull()
                if (id == null) {
                    it
                } else {
                    sourceManager.getOrStub(id).toString()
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

    fun validateHeader(uri: Uri) {
        try {
            context.contentResolver.openInputStream(uri)!!.use { inputStream ->
                val source = inputStream.source().buffer()

                val peeked = source.peek().apply {
                    require(2)
                }
                val payloadSource = when (peeked.readShort().toInt()) {
                    GZIP_MAGIC -> source.gzip().buffer()
                    MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 -> {
                        throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                    }
                    else -> source
                }
                readVarint(payloadSource) ?: throw invalidBackup()
            }
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }

    private fun invalidBackup() = IOException(context.stringResource(MR.strings.invalid_backup_file_unknown))

    private fun readVarint(source: BufferedSource): Long? {
        if (source.exhausted()) return null

        var shift = 0
        var result = 0L
        while (shift < 64) {
            val b = source.readByte().toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) {
                return result
            }
            shift += 7
        }
        throw invalidBackup()
    }

    private inline fun forEachField(
        data: ByteArray,
        onVarint: (fieldNumber: Int, value: Long) -> Unit = { _, _ -> },
        onBytes: (fieldNumber: Int, bytes: ByteArray) -> Unit = { _, _ -> },
    ) {
        val source = Buffer().write(data)
        while (true) {
            val tag = readVarint(source) ?: break
            val wireType = (tag and 0x07).toInt()
            val fieldNumber = (tag ushr 3).toInt()

            when (wireType) {
                WIRE_TYPE_VARINT -> onVarint(fieldNumber, readVarint(source) ?: throw invalidBackup())
                WIRE_TYPE_LENGTH_DELIMITED -> {
                    val length = readVarint(source) ?: throw invalidBackup()
                    if (length > Int.MAX_VALUE) throw invalidBackup()
                    onBytes(fieldNumber, source.readByteArray(length))
                }
                WIRE_TYPE_64BIT -> source.skip(8)
                WIRE_TYPE_32BIT -> source.skip(4)
                else -> throw invalidBackup()
            }
        }
    }

    private fun scanMangaForTrackerIds(data: ByteArray, trackerIds: MutableSet<Long>) {
        forEachField(
            data,
            onBytes = { fieldNumber, bytes ->
                if (fieldNumber == MANGA_TRACKING_FIELD) {
                    forEachField(
                        bytes,
                        onVarint = { trackingField, value ->
                            if (trackingField == TRACKING_SYNC_ID_FIELD) trackerIds.add(value)
                        },
                    )
                }
            },
        )
    }

    private fun scanSource(data: ByteArray): Pair<Long, String>? {
        var sourceId: Long? = null
        var name = ""
        forEachField(
            data,
            onVarint = { fieldNumber, value ->
                if (fieldNumber == SOURCE_ID_FIELD) sourceId = value
            },
            onBytes = { fieldNumber, bytes ->
                if (fieldNumber == SOURCE_NAME_FIELD) name = bytes.toString(Charsets.UTF_8)
            },
        )
        return sourceId?.let { it to name }
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
    )

    private companion object {
        const val WIRE_TYPE_VARINT = 0
        const val WIRE_TYPE_64BIT = 1
        const val WIRE_TYPE_LENGTH_DELIMITED = 2
        const val WIRE_TYPE_32BIT = 5
        const val GZIP_MAGIC = 0x1f8b
        const val MAGIC_JSON_SIGNATURE1 = 0x7b7d
        const val MAGIC_JSON_SIGNATURE2 = 0x7b22
        const val MAGIC_JSON_SIGNATURE3 = 0x7b0a
        const val MANGA_TRACKING_FIELD = 18
        const val TRACKING_SYNC_ID_FIELD = 1
        const val SOURCE_NAME_FIELD = 1
        const val SOURCE_ID_FIELD = 2
    }
}
