package eu.kanade.domain.chapter.model

import eu.kanade.tachiyomi.source.model.RefreshContext
import eu.kanade.tachiyomi.source.model.SChapter
import mihon.core.common.extensions.toEpochMillisOrZero
import mihon.core.common.extensions.toInstantOrNull
import tachiyomi.domain.chapter.model.Chapter

/**
 * Builds the chapter list for a [RefreshContext], sorted by sourceOrder.
 */
fun List<Chapter>.toRefreshContextChapters(): List<SChapter> =
    sortedBy { it.sourceOrder }.map { it.toSChapter() }

fun Chapter.toSChapter(): SChapter {
    return SChapter.create().also {
        it.url = url
        it.name = name
        it.date_upload = dateUpload.toEpochMillisOrZero()
        it.chapter_number = chapterNumber.toFloat()
        it.scanlator = scanlator
        it.locked = locked
        it.read = read
        it.last_page_read = lastPageRead
        it.memo = memo
    }
}

fun Chapter.copyFromSChapter(sChapter: SChapter): Chapter {
    return this.copy(
        name = sChapter.name,
        url = sChapter.url,
        dateUpload = sChapter.date_upload.toInstantOrNull(),
        chapterNumber = sChapter.chapter_number.toDouble(),
        scanlator = sChapter.scanlator?.ifBlank { null }?.trim(),
        locked = sChapter.locked,
        memo = sChapter.memo,
    )
}
