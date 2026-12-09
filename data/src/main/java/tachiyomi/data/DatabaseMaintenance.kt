package tachiyomi.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Every SqlDriver call here must be followed by .await(), or it's a silent no-op.
@Inject
@SingleIn(AppScope::class)
class DatabaseMaintenance(
    private val driver: SqlDriver,
) {

    /** Rebuild the database file, reclaiming unused space. Truncates WAL afterwards. */
    suspend fun vacuum() {
        withContext(Dispatchers.IO) {
            driver.execute(null, "VACUUM", 0, null).await()
            driver.execute(null, "PRAGMA wal_checkpoint(TRUNCATE)", 0, null).await()
        }
    }

    /** Rebuild all indexes. */
    suspend fun reindex() {
        withContext(Dispatchers.IO) {
            driver.execute(null, "REINDEX", 0, null).await()
        }
    }

    /** Update query-planner statistics. */
    suspend fun analyze() {
        withContext(Dispatchers.IO) {
            driver.execute(null, "ANALYZE", 0, null).await()
        }
    }

    /** Page size, page count, freelist count, total size. */
    suspend fun getDatabaseStats(): Map<String, Long> {
        return withContext(Dispatchers.IO) {
            val stats = mutableMapOf<String, Long>()

            driver.executeQuery(null, "PRAGMA page_size", { cursor ->
                if (cursor.next().value) stats["page_size"] = cursor.getLong(0) ?: 4096L
                QueryResult.Unit
            }, 0, null).await()

            driver.executeQuery(null, "PRAGMA page_count", { cursor ->
                if (cursor.next().value) stats["page_count"] = cursor.getLong(0) ?: 0L
                QueryResult.Unit
            }, 0, null).await()

            driver.executeQuery(null, "PRAGMA freelist_count", { cursor ->
                if (cursor.next().value) stats["freelist_count"] = cursor.getLong(0) ?: 0L
                QueryResult.Unit
            }, 0, null).await()

            val pageSize = stats["page_size"] ?: 4096L
            val pageCount = stats["page_count"] ?: 0L
            stats["total_size_bytes"] = pageSize * pageCount
            stats
        }
    }

    /** Detailed stats: per-table/index sizes (via dbstat), WAL info, average text sizes. */
    suspend fun getDetailedDatabaseStats(): Map<String, Any> {
        return withContext(Dispatchers.IO) {
            val result = mutableMapOf<String, Any>()
            var actualPageSize = 4096L

            driver.executeQuery(null, "PRAGMA page_size", { cursor ->
                if (cursor.next().value) {
                    actualPageSize = cursor.getLong(0) ?: 4096L
                    result["page_size"] = actualPageSize
                }
                QueryResult.Unit
            }, 0, null).await()

            driver.executeQuery(null, "PRAGMA page_count", { cursor ->
                if (cursor.next().value) {
                    val count = cursor.getLong(0) ?: 0L
                    result["page_count"] = count
                    result["total_size_bytes"] = actualPageSize * count
                }
                QueryResult.Unit
            }, 0, null).await()

            driver.executeQuery(null, "PRAGMA freelist_count", { cursor ->
                if (cursor.next().value) {
                    val count = cursor.getLong(0) ?: 0L
                    result["freelist_count"] = count
                    result["freelist_size_bytes"] = actualPageSize * count
                }
                QueryResult.Unit
            }, 0, null).await()

            val tableCounts = mutableMapOf<String, Long>()
            listOf(
                "chapter",
                "manga",
                "history",
                "category",
                "manga_category",
                "manga_track",
                "excluded_scanlator",
            ).forEach { table ->
                try {
                    driver.executeQuery(null, "SELECT count(*) FROM $table", { cursor ->
                        if (cursor.next().value) tableCounts[table] = cursor.getLong(0) ?: 0L
                        QueryResult.Unit
                    }, 0, null).await()
                } catch (e: Exception) {
                    tableCounts[table] = -1L
                }
            }
            result["table_row_counts"] = tableCounts

            val tableSizes = mutableMapOf<String, Long>()
            val indexSizes = mutableMapOf<String, Long>()
            try {
                driver.executeQuery(
                    null,
                    "SELECT name, SUM(pgsize) as size FROM dbstat GROUP BY name ORDER BY size DESC",
                    { cursor ->
                        while (cursor.next().value) {
                            val name = cursor.getString(0) ?: continue
                            val size = cursor.getLong(1) ?: 0L
                            if (name.contains("_index") || name.startsWith("sqlite_autoindex")) {
                                indexSizes[name] = size
                            } else {
                                tableSizes[name] = size
                            }
                        }
                        QueryResult.Unit
                    },
                    0,
                    null,
                ).await()
                result["table_sizes_bytes"] = tableSizes
                result["index_sizes_bytes"] = indexSizes
            } catch (e: Exception) {
                result["dbstat_available"] = false
            }

            driver.executeQuery(null, "PRAGMA wal_checkpoint", { cursor ->
                if (cursor.next().value) {
                    result["wal_frames_total"] = cursor.getLong(1) ?: 0L
                    result["wal_frames_checkpointed"] = cursor.getLong(2) ?: 0L
                }
                QueryResult.Unit
            }, 0, null).await()

            val chapterCount = tableCounts["chapter"] ?: 0L
            if (chapterCount > 0) {
                driver.executeQuery(
                    null,
                    "SELECT AVG(length(remote_url) + length(remote_name) + coalesce(length(remote_scanlator), 0)) " +
                        "FROM chapter LIMIT 1000",
                    { cursor ->
                        if (cursor.next().value) result["avg_chapter_text_bytes"] = cursor.getDouble(0) ?: 0.0
                        QueryResult.Unit
                    },
                    0,
                    null,
                ).await()
            }

            val mangaCount = tableCounts["manga"] ?: 0L
            if (mangaCount > 0) {
                driver.executeQuery(
                    null,
                    "SELECT AVG(coalesce(length(remote_description), 0)) FROM manga",
                    { cursor ->
                        if (cursor.next().value) result["avg_manga_description_bytes"] = cursor.getDouble(0) ?: 0.0
                        QueryResult.Unit
                    },
                    0,
                    null,
                ).await()
            }

            result
        }
    }
}
