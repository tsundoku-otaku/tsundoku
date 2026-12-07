package eu.kanade.tachiyomi.ui.reader.setting

internal object NovelReaderLimits {
    const val SCALE_TENTHS = 10

    val FONT_SIZE = 6..200
    val LINE_HEIGHT_TENTHS = 1..50
    val PARAGRAPH_INDENT_TENTHS = 0..100
    val PARAGRAPH_SPACING_TENTHS = 0..50
    val MARGIN_HORIZONTAL = 0..200
    val MARGIN_VERTICAL = 0..500

    val AUTO_SCROLL_HALF_STEPS = 2..20
    const val AUTO_SCROLL_SCALE = 2

    val AUTO_LOAD_NEXT_PERCENT = 1..100
    val MARK_AS_READ_PERCENT = 1..100
    val BOTTOM_ZONE_HEIGHT_PERCENT = 5..50
    val PAGED_DRAG_COMMIT_PERCENT = 5..50

    // TextSplitter never splits below 20 words.
    val AUTO_SPLIT_WORD_COUNT = 20..5000
    const val AUTO_SPLIT_WORD_COUNT_STEP = 5

    val TTS_SPEED_TENTHS = 1..100
    val TTS_PITCH_TENTHS = 1..60

    val BRIGHTNESS = -75..100
}
