package eu.kanade.presentation.util

import android.content.Context
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

// DecimalFormat is not thread-safe and is used from UI and download threads.
private val formatter = ThreadLocal.withInitial {
    DecimalFormat(
        "#.###",
        DecimalFormatSymbols().apply { decimalSeparator = '.' },
    )
}

fun formatChapterNumber(chapterNumber: Double): String {
    return formatter.get().format(chapterNumber)
}

fun Context.chapterTitleOrNumber(name: String, chapterNumber: Double): String = name.ifBlank {
    if (chapterNumber < 0) {
        stringResource(TDMR.strings.novel_status_bar_element_chapter)
    } else {
        stringResource(MR.strings.display_mode_chapter, formatChapterNumber(chapterNumber))
    }
}
