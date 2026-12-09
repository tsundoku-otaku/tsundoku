package tachiyomi.data

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager

/** Upgrades a database as shipped before the 0.21 merge (version 37) and compares it with a fresh install. */
class MigrationTest {

    private lateinit var db: Connection

    @BeforeEach
    fun setUp() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        resource("v37-schema.sql").split("\n--;;\n").forEach { db.exec(it) }
    }

    @AfterEach
    fun tearDown() {
        db.close()
    }

    @Test
    fun `an upgraded database has the same schema as a fresh install`() {
        migrate()

        DriverManager.getConnection("jdbc:sqlite::memory:").use { fresh ->
            runBlocking { Database.Schema.create(ExecuteOnlyDriver(fresh)).await() }
            db.objects() shouldContainExactly fresh.objects()
            fresh.tables().forEach { table ->
                db.columns(table) shouldContainExactly fresh.columns(table)
                db.rows("PRAGMA foreign_key_list($table)") shouldContainExactly
                    fresh.rows("PRAGMA foreign_key_list($table)")
            }
        }
    }

    @Test
    fun `library state survives the upgrade`() {
        seed()
        migrate()

        db.rows("PRAGMA foreign_key_check").shouldBeEmpty()
        db.rows("PRAGMA integrity_check") shouldContainExactly listOf("ok")
        db.rows("SELECT _id, favorite_at FROM mangas ORDER BY _id") shouldContainExactly
            listOf("1|1111", "2|0", "3|null", "4|4444", "5|5555")
        db.rows("SELECT alternative_titles, is_novel, chapter_flags FROM mangas WHERE _id = 1") shouldContainExactly
            listOf("First\u001fSecond, with comma|1|${0x00200000}")
        db.rows("SELECT url FROM mangas WHERE _id IN (4, 5) ORDER BY _id") shouldContainExactly listOf("/d", "/d/")
        db.rows("SELECT name, content_type FROM categories WHERE _id > 0 ORDER BY _id") shouldContainExactly
            listOf("Reading|1", "Reading|2")
        db.rows("SELECT sync_id, score FROM manga_sync ORDER BY sync_id") shouldContainExactly
            listOf("3|15.0", "100|7.5")
        db.rows("SELECT is_novel, is_js FROM sources ORDER BY _id") shouldContainExactly listOf("0|0", "1|1", "1|0")
    }

    @Test
    fun `aggregates match the library view after the upgrade and after each write`() {
        seed()
        migrate()
        aggregates() shouldBe viewAggregates()

        chapter(id = 10, manga = 1, read = 1, fetched = 4000, uploaded = 5000)
        aggregates() shouldBe viewAggregates()

        db.exec("UPDATE chapters SET read = 1, bookmark = 1 WHERE _id = 2")
        aggregates() shouldBe viewAggregates()

        db.exec("UPDATE history SET last_read = 8888 WHERE chapter_id = 1")
        aggregates() shouldBe viewAggregates()

        db.exec("DELETE FROM chapters WHERE _id = 10")
        aggregates() shouldBe viewAggregates()
    }

    @Test
    fun `deletes skip the recompute only while aggregates are suspended`() {
        seed()
        migrate()
        val before = aggregates()

        db.exec("INSERT INTO tsundoku_aggregate_suspension(manga_id) VALUES (1)")
        db.exec("DELETE FROM chapters WHERE _id = 2")
        aggregates() shouldBe before

        db.exec("DELETE FROM tsundoku_aggregate_suspension")
        db.exec("DELETE FROM chapters WHERE _id = 3")
        aggregates() shouldBe viewAggregates()
    }

    private fun migrate() {
        db.exec("PRAGMA foreign_keys = OFF")
        db.autoCommit = false
        runBlocking { Database.Schema.migrate(ExecuteOnlyDriver(db), 37, Database.Schema.version).await() }
        db.commit()
        db.autoCommit = true
        db.exec("PRAGMA foreign_keys = ON")
    }

    private fun seed() {
        db.exec(
            "INSERT INTO sources(_id, lang, name, is_novel, is_js) " +
                "VALUES (10, 'en', 'Manga', 0, 0), (11, 'en', 'JS novel', 1, 1), (12, 'en', 'Kotlin novel', 1, 0)",
        )
        manga(
            id = 1,
            url = "/a",
            favorite = 1,
            added = 1111,
            novel = 1,
            flags = 0x00200000,
            alt = "First\u001fSecond, with comma",
        )
        manga(id = 2, url = "/b", favorite = 1, added = 0)
        manga(id = 3, url = "/c", favorite = 0, added = 3333)
        manga(id = 4, url = "/d", favorite = 1, added = 4444)
        manga(id = 5, url = "/d/", favorite = 1, added = 5555)
        db.exec("INSERT INTO excluded_scanlators(manga_id, scanlator) VALUES (1, 'excluded')")
        chapter(id = 1, manga = 1, read = 1, bookmark = 1)
        chapter(id = 2, manga = 1)
        chapter(id = 3, manga = 1, uploaded = 0)
        chapter(id = 4, manga = 1, scanlator = "excluded", fetched = 9000, uploaded = 9000)
        chapter(id = 5, manga = 2)
        chapter(id = 6, manga = 3)
        db.exec("INSERT INTO history(chapter_id, last_read, time_read) VALUES (1, 7777, 5), (2, 0, 0), (5, NULL, 0)")
        db.exec("UPDATE mangas SET is_syncing = 1 WHERE _id = 2")
        db.exec(
            "INSERT INTO categories(_id, name, sort, flags, content_type) " +
                "VALUES (1, 'Reading', 1, 0, 1), (2, 'Reading', 2, 0, 2)",
        )
        db.exec("INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 2), (2, 1)")
        listOf(3, 100).forEach { tracker ->
            db.exec(
                "INSERT INTO manga_sync(manga_id, sync_id, remote_id, title, last_chapter_read, total_chapters, " +
                    "status, score, remote_url, start_date, finish_date) " +
                    "VALUES (1, $tracker, 1, 'A', 1, 2, 1, 7.5, '', 0, 0)",
            )
        }
    }

    private fun manga(
        id: Int,
        url: String,
        favorite: Int,
        added: Long,
        novel: Int = 0,
        flags: Int = 0,
        alt: String? = null,
    ) {
        db.prepareStatement(
            "INSERT INTO mangas(_id, source, url, title, alternative_titles, status, favorite, initialized, viewer, " +
                "chapter_flags, cover_last_modified, date_added, is_novel, favorite_modified_at) " +
                "VALUES (?, 10, ?, ?, ?, 0, ?, 1, 0, ?, 0, ?, ?, 999)",
        ).use {
            listOf(id, url, "Title $id", alt, favorite, flags, added, novel)
                .forEachIndexed { index, value -> it.setObject(index + 1, value) }
            it.executeUpdate()
        }
    }

    private fun chapter(
        id: Int,
        manga: Int,
        read: Int = 0,
        bookmark: Int = 0,
        scanlator: String? = null,
        fetched: Long = 2000,
        uploaded: Long = 3000,
    ) {
        val quoted = scanlator?.let { "'$it'" } ?: "NULL"
        db.exec(
            "INSERT INTO chapters(_id, manga_id, url, name, scanlator, read, bookmark, last_page_read, " +
                "chapter_number, source_order, date_fetch, date_upload) " +
                "VALUES ($id, $manga, '/$id', '$id', $quoted, $read, $bookmark, 0, 1, 0, $fetched, $uploaded)",
        )
    }

    private fun aggregates() = db.rows(
        "SELECT _id, total_count, read_count, latest_upload, chapter_fetched_at, last_read, bookmark_count " +
            "FROM mangas WHERE favorite_at IS NOT NULL ORDER BY _id",
    )

    private fun viewAggregates() = db.rows(
        "SELECT _id, totalCount, readCount, latestUpload, chapterFetchedAt, lastRead, bookmarkCount " +
            "FROM libraryView ORDER BY _id",
    )

    private fun resource(name: String) =
        checkNotNull(javaClass.getResource("/migrations/$name")).readText().replace("\r\n", "\n")

    private fun Connection.exec(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.rows(sql: String): List<String> = createStatement().use { statement ->
        statement.executeQuery(sql).use { result ->
            buildList {
                while (result.next()) {
                    add((1..result.metaData.columnCount).joinToString("|") { result.getString(it) ?: "null" })
                }
            }
        }
    }

    // DROP COLUMN makes SQLite rewrite double-quoted strings in stored triggers, so quoting is normalised
    private fun Connection.objects() = rows(
        "SELECT type, name, tbl_name, CASE WHEN type = 'table' THEN '' ELSE sql END FROM sqlite_master " +
            "WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name",
    ).map {
        it.replace("IF NOT EXISTS ", "")
            .replace("''", "'")
            .replace('"', '\'')
            .replace(Regex("\\s+"), " ")
    }

    private fun Connection.tables() =
        rows("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")

    private fun Connection.columns(table: String) = rows("PRAGMA table_info($table)")

    /** The generated schema only runs statements without arguments or results. */
    private class ExecuteOnlyDriver(private val connection: Connection) : SqlDriver {
        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            connection.createStatement().use { it.execute(sql) }
            return QueryResult.Value(0L)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> = throw UnsupportedOperationException()

        override fun newTransaction(): QueryResult<Transacter.Transaction> = throw UnsupportedOperationException()
        override fun currentTransaction(): Transacter.Transaction? = null
        override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun notifyListeners(vararg queryKeys: String) = Unit
        override fun close() = Unit
    }
}
