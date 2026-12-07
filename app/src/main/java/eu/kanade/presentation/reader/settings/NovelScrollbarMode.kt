package eu.kanade.presentation.reader.settings

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences

internal enum class NovelScrollbarMode(val key: String) {
    NONE("none"),
    HORIZONTAL("horizontal"),
    VERTICAL_LEFT("vertical_left"),
    VERTICAL_RIGHT("vertical_right"),
    ;

    val isVertical: Boolean get() = this == VERTICAL_LEFT || this == VERTICAL_RIGHT

    companion object {
        fun from(showSlider: Boolean, vertical: Boolean, position: String): NovelScrollbarMode = when {
            !showSlider -> NONE
            vertical && position == "left" -> VERTICAL_LEFT
            vertical && position == "right" -> VERTICAL_RIGHT
            else -> HORIZONTAL
        }
    }
}

internal fun ReaderPreferences.applyScrollbarMode(mode: NovelScrollbarMode) {
    when (mode) {
        NovelScrollbarMode.NONE -> {
            novelShowProgressSlider.set(false)
            novelVerticalScrollbar.set(false)
        }
        NovelScrollbarMode.HORIZONTAL -> {
            novelShowProgressSlider.set(true)
            novelVerticalScrollbar.set(false)
        }
        NovelScrollbarMode.VERTICAL_LEFT -> {
            novelShowProgressSlider.set(true)
            novelVerticalScrollbarPosition.set("left")
            novelVerticalScrollbar.set(true)
        }
        NovelScrollbarMode.VERTICAL_RIGHT -> {
            novelShowProgressSlider.set(true)
            novelVerticalScrollbarPosition.set("right")
            novelVerticalScrollbar.set(true)
        }
    }
}
