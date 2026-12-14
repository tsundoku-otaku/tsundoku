package tachiyomi.data.manga

import tachiyomi.core.common.util.lang.toLong
import tachiyomi.domain.library.model.LibraryPageCursor
import tachiyomi.domain.library.model.LibraryPageSpec

internal class LibraryPageQuery(val sql: String, val args: List<Any>)

/**
 * Paged library SQL. Each sort gets a static ORDER BY that its index in [indexes] can walk and stop
 * at the LIMIT. Ties break on id in the sort direction so one (state_is_novel, key) index serves both
 * directions.
 */
internal object LibraryPageSql {

    // Column order is what [MangaRepositoryImpl] reads by index.
    private const val COLUMNS = """
        M.id, M.source_id, M.remote_url, M.remote_genre, M.remote_title, M.remote_status, M.remote_cover, M.user_favorite_at,
        M.state_chapter_last_update, M.state_chapter_next_update, M.state_cover_last_modified, M.state_chapter_fetch_interval,
        M.state_is_novel, M.state_total_count, M.state_read_count, M.state_latest_upload, M.state_chapter_fetched_at, M.state_last_read,
        M.state_bookmark_count,
        coalesce((SELECT group_concat(category_id) FROM manga_category WHERE manga_id = M.id), '0')
    """

    // The index behind UNIQUE(source_id, remote_url)
    private const val SOURCE_INDEX = "sqlite_autoindex_manga_1"

    private const val UNREAD = "(M.state_total_count - M.state_read_count)"

    // Zero-unread entries go last in both directions, matching the in-memory comparator.
    private const val UNREAD_ASC_KEY = "CASE WHEN $UNREAD = 0 THEN 9223372036854775807 ELSE $UNREAD END"
    private const val UNREAD_DESC_KEY = "CASE WHEN $UNREAD = 0 THEN -1 ELSE $UNREAD END"

    val indexes: List<Pair<String, String>> = listOf(
        "idx_library_page_title" to "remote_title COLLATE NOCASE",
        "idx_library_page_last_read" to "state_last_read",
        "idx_library_page_last_update" to "coalesce(state_chapter_last_update, 0)",
        "idx_library_page_unread_asc" to UNREAD_ASC_KEY.unqualified(),
        "idx_library_page_unread_desc" to UNREAD_DESC_KEY.unqualified(),
        "idx_library_page_total" to "state_total_count",
        "idx_library_page_latest_upload" to "state_latest_upload",
        "idx_library_page_fetched_at" to "state_chapter_fetched_at",
        "idx_library_page_date_added" to "user_favorite_at",
    )

    fun normalizeDdl(sql: String): String = sql.replace("IF NOT EXISTS ", "").replace(Regex("""\s+"""), " ").trim()

    fun createIndexStatements(): List<String> = indexes.map { (name, key) ->
        "CREATE INDEX IF NOT EXISTS $name ON manga(state_is_novel, $key) WHERE user_favorite_at IS NOT NULL"
    }

    fun page(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        limit: Long?,
        offset: Long,
        smallCategory: Boolean = false,
    ): LibraryPageQuery = select(COLUMNS, categoryId, isNovel, spec, limit, offset, smallCategory, bySource = false)

    /**
     * [page] continuing after [after] when set, with each row's sort key as the last column. The
     * seek is a plain range on the sort key plus a tie check, so the sort index starts at the
     * cursor instead of walking every row before it the way OFFSET does.
     */
    fun keyedPage(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        limit: Long,
        offset: Long,
        after: LibraryPageCursor?,
        smallCategory: Boolean = false,
    ): LibraryPageQuery = select(
        COLUMNS,
        categoryId,
        isNovel,
        spec,
        limit,
        offset,
        smallCategory,
        bySource = false,
        after = after,
        withKey = true,
    )

    /** Whether [keyedPage]'s sort key column holds text rather than a number. */
    fun hasTextKey(spec: LibraryPageSpec): Boolean = spec.sortType == LibraryPageSpec.SORT_ALPHABETICAL

    /** The ids of [page] in the same order. */
    fun ids(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        limit: Long,
        smallCategory: Boolean = false,
        bySource: Boolean = false,
    ): LibraryPageQuery = select("M.id", categoryId, isNovel, spec, limit, 0, smallCategory, bySource)

    /** Rows of [ids] that still match the page, so entries changed since a snapshot drop out. */
    fun rows(ids: List<Long>, categoryId: Long, isNovel: Boolean?, spec: LibraryPageSpec): LibraryPageQuery {
        val args = ArrayList<Any>(ids)
        val where = where(categoryId, isNovel, spec, args, Membership.WALK)
        return LibraryPageQuery(
            "SELECT $COLUMNS FROM manga M WHERE M.id IN (${placeholders(ids.size)}) AND $where",
            args,
        )
    }

    /** Count of rows of [sourceIds], favorite or not, capped at [limit]. */
    fun countSourceRows(sourceIds: List<Long>, limit: Long): LibraryPageQuery = LibraryPageQuery(
        "SELECT count(*) FROM (SELECT 1 FROM manga INDEXED BY $SOURCE_INDEX " +
            "WHERE source_id IN (${placeholders(sourceIds.size)}) LIMIT ?)",
        sourceIds + limit,
    )

    /** The sources a search is pinned to, when it matches nothing but them. */
    fun pinnedSources(spec: LibraryPageSpec): List<Long>? {
        val search = spec.search ?: return null
        val matchesText = search.likeTerm.isNotEmpty() && (search.matchTitle || search.matchUrl || search.matchGenre)
        return search.sourceIds.takeIf { it.isNotEmpty() && search.mangaIds.isEmpty() && !matchesText }
    }

    fun count(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        smallCategory: Boolean = false,
        bySource: Boolean = false,
    ): LibraryPageQuery {
        val args = ArrayList<Any>()
        // Probing membership per row beats random row lookups for every member of a big category.
        val membership = if (smallCategory || categoryId == 0L) Membership.LOOKUP else Membership.WALK
        val where = where(categoryId, isNovel, spec, args, membership)
        return LibraryPageQuery("SELECT count(*) FROM ${from(bySource)} WHERE $where", args)
    }

    private fun select(
        columns: String,
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        limit: Long?,
        offset: Long,
        smallCategory: Boolean,
        bySource: Boolean,
        after: LibraryPageCursor? = null,
        withKey: Boolean = false,
    ): LibraryPageQuery {
        val args = ArrayList<Any>()
        val membership = if (smallCategory) Membership.LOOKUP else Membership.WALK
        val direction = if (spec.sortAscending) "ASC" else "DESC"
        if (isNovel == null && limit != null) {
            return mergedSelect(
                columns,
                categoryId,
                spec,
                limit,
                offset,
                membership,
                bySource,
                direction,
                after,
                withKey,
            )
        }
        val where = where(categoryId, isNovel, spec, args, membership)
        val sql = buildString {
            append("SELECT ").append(columns)
            if (withKey) append(", ").append(sortKey(spec))
            append(" FROM ").append(from(bySource)).append(" WHERE ").append(where)
            if (after != null) append(" AND ").append(seek(sortKey(spec), direction, after, args))
            append(" ORDER BY ").append(sortKey(spec)).append(' ').append(direction)
            append(", M.id ").append(direction)
            if (limit != null) {
                append(" LIMIT ? OFFSET ?")
                args.add(limit)
                args.add(offset)
            }
        }
        return LibraryPageQuery(sql, args)
    }

    // The indexes lead with state_is_novel, so a mixed library walks each half separately and merges the heads.
    private fun mergedSelect(
        columns: String,
        categoryId: Long,
        spec: LibraryPageSpec,
        limit: Long,
        offset: Long,
        membership: Membership,
        bySource: Boolean,
        direction: String,
        after: LibraryPageCursor?,
        withKey: Boolean,
    ): LibraryPageQuery {
        val args = ArrayList<Any>()
        val key = sortKey(spec)
        val branches = listOf(false, true).joinToString(" UNION ALL ") { novel ->
            var where = where(categoryId, novel, spec, args, membership)
            if (after != null) where += " AND " + seek(key, direction, after, args)
            args.add(limit + offset)
            "SELECT * FROM (SELECT M.id, $key AS _k FROM ${from(bySource)} WHERE $where " +
                "ORDER BY $key $direction, M.id $direction LIMIT ?)"
        }
        args.add(limit)
        args.add(offset)
        // Only the final page is read whole, so deep offsets skip the category lookup per skipped row.
        val head = "SELECT id, _k FROM ($branches) ORDER BY _k $direction, id $direction LIMIT ? OFFSET ?"
        val outer = if (withKey) "$columns, P._k" else columns
        return LibraryPageQuery(
            "SELECT $outer FROM ($head) P JOIN manga M ON M.id = P.id ORDER BY P._k $direction, P.id $direction",
            args,
        )
    }

    private fun seek(key: String, direction: String, after: LibraryPageCursor, args: MutableList<Any>): String {
        val op = if (direction == "ASC") ">" else "<"
        args.add(after.key)
        args.add(after.key)
        args.add(after.id)
        // Only the key bound can seek the index; SQLite doesn't use a (key, id) row value on these
        // expression indexes, so ties of the cursor's key are filtered after the seek.
        return "$key $op= ? AND ($key $op ? OR M.id $op ?)"
    }

    private fun from(bySource: Boolean): String =
        if (bySource) "manga M INDEXED BY $SOURCE_INDEX" else "manga M"

    fun countFavorites(isNovel: Boolean?): LibraryPageQuery {
        val args = ArrayList<Any>()
        val sql = buildString {
            append("SELECT count(*) FROM manga M WHERE M.user_favorite_at IS NOT NULL")
            if (isNovel != null) {
                append(" AND M.state_is_novel = ?")
                args.add(isNovel.toLong())
            }
        }
        return LibraryPageQuery(sql, args)
    }

    /** Favorites of [categoryId] a tab of [isNovel] can show, capped at [limit]. */
    fun categoryMembers(categoryId: Long, isNovel: Boolean?, limit: Long): LibraryPageQuery {
        val args = ArrayList<Any>()
        val sql = buildString {
            append("SELECT count(*) FROM (SELECT 1 FROM manga_category MC JOIN manga M ON M.id = MC.manga_id ")
            append("WHERE MC.category_id = ? AND M.user_favorite_at IS NOT NULL")
            args.add(categoryId)
            if (isNovel != null) {
                append(" AND M.state_is_novel = ?")
                args.add(isNovel.toLong())
            }
            append(" LIMIT ?)")
            args.add(limit)
        }
        return LibraryPageQuery(sql, args)
    }

    /** With a [scanLimit], only that many favorites are checked. */
    fun hasUncategorized(isNovel: Boolean?, scanLimit: Long? = null): LibraryPageQuery {
        val args = ArrayList<Any>()
        val sql = buildString {
            append("SELECT EXISTS (SELECT 1 FROM ")
            append(if (scanLimit != null) "(SELECT id FROM manga M" else "manga M")
            append(" WHERE M.user_favorite_at IS NOT NULL")
            if (isNovel != null) {
                append(" AND M.state_is_novel = ?")
                args.add(isNovel.toLong())
            }
            if (scanLimit != null) {
                append(" LIMIT ?) M")
                args.add(scanLimit)
                append(" WHERE ")
            } else {
                append(" AND ")
            }
            append(membership(0L, args, Membership.WALK)).append(")")
        }
        return LibraryPageQuery(sql, args)
    }

    private fun sortKey(spec: LibraryPageSpec): String = when (spec.sortType) {
        LibraryPageSpec.SORT_ALPHABETICAL -> "M.remote_title COLLATE NOCASE"
        LibraryPageSpec.SORT_LAST_READ -> "M.state_last_read"
        LibraryPageSpec.SORT_LAST_UPDATE -> "coalesce(M.state_chapter_last_update, 0)"
        LibraryPageSpec.SORT_UNREAD_COUNT -> if (spec.sortAscending) UNREAD_ASC_KEY else UNREAD_DESC_KEY
        LibraryPageSpec.SORT_TOTAL_CHAPTERS -> "M.state_total_count"
        LibraryPageSpec.SORT_LATEST_CHAPTER -> "M.state_latest_upload"
        LibraryPageSpec.SORT_CHAPTER_FETCH_DATE -> "M.state_chapter_fetched_at"
        else -> "M.user_favorite_at"
    }

    private enum class Membership {
        // A correlated EXISTS can't drive the scan, so the planner walks the sort index.
        WALK,

        // An IN list drives the query from the category's membership rows.
        LOOKUP,
    }

    private fun membership(categoryId: Long, args: MutableList<Any>, mode: Membership): String {
        return when {
            categoryId == LibraryPageSpec.ALL_CATEGORIES -> "1"
            categoryId == 0L && mode == Membership.WALK ->
                "NOT EXISTS (SELECT 1 FROM manga_category MC WHERE MC.manga_id = M.id AND MC.category_id <> 0)"
            categoryId == 0L -> "M.id NOT IN (SELECT manga_id FROM manga_category WHERE category_id <> 0)"
            mode == Membership.WALK -> {
                args.add(categoryId)
                "EXISTS (SELECT 1 FROM manga_category MC WHERE MC.manga_id = M.id AND MC.category_id = ?)"
            }
            else -> {
                args.add(categoryId)
                "M.id IN (SELECT manga_id FROM manga_category WHERE category_id = ?)"
            }
        }
    }

    private fun where(
        categoryId: Long,
        isNovel: Boolean?,
        spec: LibraryPageSpec,
        args: MutableList<Any>,
        mode: Membership,
    ): String {
        val clauses = ArrayList<String>()
        clauses.add("M.user_favorite_at IS NOT NULL")
        if (isNovel != null) {
            clauses.add("M.state_is_novel = ?")
            args.add(isNovel.toLong())
        }
        clauses.add(membership(categoryId, args, mode))

        triState(spec.filterUnread, "$UNREAD > 0")?.let(clauses::add)
        triState(spec.filterStarted, "M.state_read_count > 0")?.let(clauses::add)
        triState(spec.filterBookmarked, "M.state_bookmark_count > 0")?.let(clauses::add)
        triState(spec.filterCompleted, "M.remote_status = 2")?.let(clauses::add)
        triState(spec.filterIntervalCustom, "M.state_chapter_fetch_interval < 0")?.let(clauses::add)
        triState(spec.filterChapterCount, "M.state_total_count >= ?")?.let {
            clauses.add(it)
            args.add(spec.filterChapterCountThreshold.toLong())
        }

        if (spec.excludedSourceIds.isNotEmpty()) {
            clauses.add("M.source_id NOT IN (${placeholders(spec.excludedSourceIds.size)})")
            args.addAll(spec.excludedSourceIds)
        }

        if (spec.includedTags.isNotEmpty()) {
            clauses.add(
                spec.includedTags.joinToString(" OR ", "(", ")") {
                    "lower(${foldToAscii("coalesce(M.remote_genre, '')")}) LIKE ?"
                },
            )
            spec.includedTags.forEach { args.add("%$it%") }
        }

        spec.search?.let { clauses.add(search(it, args)) }

        return clauses.joinToString(" AND ")
    }

    // LIKE only folds ASCII case, while the in-memory matcher also matches the four non-ASCII letters whose
    // case maps onto an ASCII one; mapping them first keeps paged results the same as in-memory ones.
    private fun foldToAscii(expr: String): String =
        "replace(replace(replace(replace($expr, 'İ', 'i'), 'ı', 'i'), 'ſ', 's'), 'K', 'k')"

    private fun search(search: LibraryPageSpec.Search, args: MutableList<Any>): String {
        val parts = ArrayList<String>()
        val pattern = "%${search.likeTerm}%"
        if (search.likeTerm.isNotEmpty()) {
            if (search.matchTitle) {
                parts.add("${foldToAscii("M.remote_title")} LIKE ? ESCAPE '\\'")
                args.add(pattern)
            }
            if (search.matchUrl) {
                parts.add("${foldToAscii("M.remote_url")} LIKE ? ESCAPE '\\'")
                args.add(pattern)
            }
            if (search.matchGenre) {
                parts.add("${foldToAscii("coalesce(M.remote_genre, '')")} LIKE ? ESCAPE '\\'")
                args.add(pattern)
            }
        }
        if (search.sourceIds.isNotEmpty()) {
            parts.add("M.source_id IN (${placeholders(search.sourceIds.size)})")
            args.addAll(search.sourceIds)
        }
        if (search.mangaIds.isNotEmpty()) {
            parts.add("M.id IN (${placeholders(search.mangaIds.size)})")
            args.addAll(search.mangaIds)
        }
        return if (parts.isEmpty()) "0" else parts.joinToString(" OR ", "(", ")")
    }

    private fun triState(value: Int, condition: String): String? = when (value) {
        1 -> condition
        2 -> "NOT ($condition)"
        else -> null
    }

    internal fun placeholders(count: Int): String = List(count) { "?" }.joinToString(", ")

    private fun String.unqualified(): String = replace("M.", "")
}
