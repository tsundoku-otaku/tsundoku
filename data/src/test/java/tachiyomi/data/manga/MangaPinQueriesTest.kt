package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.AlternativeTitlesColumnAdapter
import tachiyomi.data.Database
import tachiyomi.data.Mangas
import tachiyomi.data.MangasQueries
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter

class MangaPinQueriesTest {

    private lateinit var driver: JdbcSqliteDriver
    private lateinit var queries: MangasQueries

    @BeforeEach
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        Database.Schema.synchronous().create(driver)
        queries = MangasQueries(
            driver,
            Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                alternative_titlesAdapter = AlternativeTitlesColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
        )
        insert(id = 1, favorite = true)
        insert(id = 2, favorite = false)
    }

    @AfterEach
    fun tearDown() {
        driver.close()
    }

    private fun insert(id: Long, favorite: Boolean) {
        driver.execute(
            null,
            "INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags, " +
                "cover_last_modified, date_added, update_strategy, calculate_interval, version, notes) " +
                "VALUES (?, 0, ?, ?, 0, ?, 0, 0, 0, 0, 0, 0, 0, 0, '')",
            4,
        ) {
            bindLong(0, id)
            bindString(1, "/$id")
            bindString(2, "Title $id")
            bindBoolean(3, favorite)
        }
    }

    private fun isPinned(id: Long): Boolean = driver.executeQuery(
        null,
        "SELECT is_pinned FROM mangas WHERE _id = ?",
        { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0) == 1L)
        },
        1,
    ) { bindLong(0, id) }.value

    @Test
    fun `pinning a library entry pins it`() = runBlocking<Unit> {
        queries.pinForIds(listOf(1L))

        isPinned(1) shouldBe true
    }

    @Test
    fun `pinning an entry that left the library leaves it unpinned`() = runBlocking<Unit> {
        // An entry unfavorited while a pin write was queued must not end up pinned: the reset trigger
        // has already run, so nothing would clear it again before the entry is re-added.
        queries.pinForIds(listOf(1L, 2L))

        isPinned(1) shouldBe true
        isPinned(2) shouldBe false
    }

    @Test
    fun `unpinning clears the pin`() = runBlocking<Unit> {
        queries.pinForIds(listOf(1L))

        queries.unpinForIds(listOf(1L))

        isPinned(1) shouldBe false
    }
}
