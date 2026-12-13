package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

internal class NovelWebViewPreferenceObserver(
    private val preferences: ReaderPreferences,
    private val scope: CoroutineScope,
    private val onStyleChanged: (keepPosition: Boolean) -> Unit,
    private val onScriptChanged: () -> Unit,
    private val onChapterReloadRequested: () -> Unit,
    private val onBlockMediaChanged: (Boolean) -> Unit,
    private val onTtsSettingsChanged: () -> Unit,
    private val onTtsImageModeChanged: () -> Unit,
    private val onTtsDetectionFixChanged: () -> Unit,
    private val onPagedDragCommitPercentChanged: (Int) -> Unit,
) {

    @OptIn(FlowPreview::class)
    fun observe() {
        scope.launch {
            merge(
                preferences.novelFontSize.changes().drop(1),
                preferences.novelFontFamily.changes().drop(1),
                preferences.novelTheme.changes().drop(1),
                preferences.novelLineHeight.changes().drop(1),
                preferences.novelTextAlign.changes().drop(1),
                preferences.novelMarginLeft.changes().drop(1),
                preferences.novelMarginRight.changes().drop(1),
                preferences.novelMarginTop.changes().drop(1),
                preferences.novelMarginBottom.changes().drop(1),
                preferences.novelFontColor.changes().drop(1),
                preferences.novelBackgroundColor.changes().drop(1),
                preferences.novelParagraphIndent.changes().drop(1),
                preferences.novelParagraphSpacing.changes().drop(1),
                preferences.novelCustomCss.changes().drop(1),
                preferences.novelCustomCssSnippets.changes().drop(1),
                preferences.novelCssCategories.changes().drop(1),
                preferences.novelHideChapterTitle.changes().drop(1),
                preferences.novelTextSelectable.changes().drop(1),
            ).debounce(STYLE_DEBOUNCE_MS).collect { onStyleChanged(false) }
        }

        // Collapsing the dividers above the viewport would shift the text being read
        scope.launch {
            preferences.novelHideChapterSeparator.changes().drop(1).collect { onStyleChanged(true) }
        }

        scope.launch {
            merge(
                preferences.novelCustomJs.changes().drop(1),
                preferences.novelCustomJsSnippets.changes().drop(1),
                preferences.novelJsCategories.changes().drop(1),
            ).collect { onScriptChanged() }
        }

        scope.launch {
            merge(
                preferences.enableEpubStyles.changes().drop(1),
                preferences.enableEpubJs.changes().drop(1),
                preferences.novelForceTextLowercase.changes().drop(1),
                preferences.novelRegexReplacements.changes().drop(1),
                preferences.novelRegexCategories.changes().drop(1),
                preferences.novelSourceCssPriority.changes().drop(1),
                preferences.novelUseOriginalFonts.changes().drop(1),
            ).collect { onChapterReloadRequested() }
        }

        scope.launch {
            preferences.novelBlockMedia.changes()
                .drop(1)
                .collect { blockMedia -> onBlockMediaChanged(blockMedia) }
        }

        scope.launch {
            // Infinite scroll and paged mode are both structural changes (single document vs.
            // multi-chapter appends; continuous scroll vs. CSS-column pagination), so reload the
            // whole view for a consistent state instead of patching either live.
            merge(
                preferences.novelInfiniteScroll.changes().drop(1),
                preferences.novelPagedMode.changes().drop(1),
            ).collect { onChapterReloadRequested() }
        }

        scope.launch {
            preferences.novelPagedDragCommitPercent.changes()
                .drop(1)
                .collect { percent -> onPagedDragCommitPercentChanged(percent) }
        }

        scope.launch {
            merge(
                preferences.novelTtsVoice.changes(),
                preferences.novelTtsSpeed.changes(),
                preferences.novelTtsPitch.changes(),
            )
                .drop(TTS_PREF_COUNT)
                .collect { onTtsSettingsChanged() }
        }

        scope.launch {
            // Changing what is spoken for images rebuilds the spoken text, so a running session
            // restarts from its current paragraph instead of finishing with the old announcements.
            preferences.novelTtsReadImages.changes()
                .drop(1)
                .collect { onTtsImageModeChanged() }
        }

        scope.launch {
            // Toggling the text-detection fix changes the collected paragraph list, so a running
            // session restarts from its current paragraph with the new segmentation.
            preferences.novelTtsTextDetectionFix.changes()
                .drop(1)
                .collect { onTtsDetectionFixChanged() }
        }
    }

    companion object {
        private const val TTS_PREF_COUNT = 3
        private const val STYLE_DEBOUNCE_MS = 120L
    }
}
