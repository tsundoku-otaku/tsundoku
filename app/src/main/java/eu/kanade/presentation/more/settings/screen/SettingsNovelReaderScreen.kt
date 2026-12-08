package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.reader.settings.NovelScrollbarMode
import eu.kanade.presentation.reader.settings.applyScrollbarMode
import eu.kanade.tachiyomi.ui.reader.setting.NovelReaderLimits
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.VOLUME_KEYS_SCROLL_AMOUNT_RANGE
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsImageAnnouncement
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.core.common.preference.Preference as PreferenceData

object SettingsNovelReaderScreen : SearchableSettings {

    override val supportsReset: Boolean get() = true

    @Composable
    override fun getAdditionalResetPreferences(): List<PreferenceData<*>> {
        val context = LocalContext.current
        val readerPref = remember { context.appGraph.readerPreferences }
        return listOf(
            readerPref.novelFontSize,
            readerPref.novelLineHeight,
            readerPref.novelAutoScrollSpeed,
            readerPref.novelParagraphIndent,
            readerPref.novelParagraphSpacing,
            readerPref.novelMarginLeft,
            readerPref.novelMarginRight,
            readerPref.novelMarginTop,
            readerPref.novelMarginBottom,
            readerPref.novelAutoLoadNextChapterAt,
            readerPref.novelSourceCssPriority,
            readerPref.novelTtsSpeed,
            readerPref.novelTtsPitch,
            readerPref.novelStatusBarOrder,
            readerPref.novelVolumeKeysScrollAmount,
            readerPref.novelHideWebViewScrollbar,
            readerPref.novelShowProgressSlider,
            readerPref.novelVerticalScrollbar,
            readerPref.novelVerticalScrollbarPosition,
            readerPref.novelVerticalProgressSliderSize,
        )
    }

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = TDMR.strings.pref_category_novel

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val readerPref = remember { context.appGraph.readerPreferences }
        val navigator = LocalNavigator.currentOrThrow
        LaunchedEffect(Unit) {
            // Older installs may have saved 0, which the readers treat as the 95% default.
            if (readerPref.novelAutoLoadNextChapterAt.get() <= 0) readerPref.novelAutoLoadNextChapterAt.set(95)
        }

        return listOf(
            getDisplayGroup(readerPref),
            getTextGroup(readerPref, navigator),
            getFormattingGroup(readerPref),
            getNavigationGroup(readerPref),
            getAutoScrollGroup(readerPref),
            getContentGroup(readerPref),
            getStatusBarGroup(readerPref, navigator),
            getTtsGroup(readerPref),
        )
    }

    @Composable
    private fun getStatusBarGroup(
        readerPreferences: ReaderPreferences,
        navigator: Navigator,
    ): Preference.PreferenceGroup {
        val enabled = readerPreferences.novelStatusBarEnabled.collectAsState().value

        val items = buildList {
            add(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelStatusBarEnabled,
                    title = stringResource(TDMR.strings.pref_novel_status_bar),
                ),
            )
            if (enabled) {
                add(
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.novelStatusBarPosition,
                        entries = mapOf(
                            "bottom" to stringResource(TDMR.strings.novel_status_bar_position_bottom),
                            "top" to stringResource(TDMR.strings.novel_status_bar_position_top),
                        ),
                        title = stringResource(TDMR.strings.pref_novel_status_bar_position),
                    ),
                )
                add(
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.novelStatusBarSize,
                        entries = mapOf(
                            "small" to stringResource(TDMR.strings.novel_status_bar_size_small),
                            "medium" to stringResource(TDMR.strings.novel_status_bar_size_medium),
                        ),
                        title = stringResource(TDMR.strings.pref_novel_status_bar_size),
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelStatusBarShowChapterNumber,
                        title = stringResource(TDMR.strings.pref_novel_status_bar_show_chapter_number),
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelStatusBarShowChapterTitle,
                        title = stringResource(TDMR.strings.pref_novel_status_bar_show_chapter_title),
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelStatusBarShowCharging,
                        title = stringResource(TDMR.strings.pref_novel_status_bar_show_charging),
                        subtitle = stringResource(TDMR.strings.pref_novel_status_bar_show_charging_summary),
                    ),
                )
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(TDMR.strings.pref_novel_status_bar_customize),
                        subtitle = stringResource(TDMR.strings.pref_novel_status_bar_customize_summary),
                        onClick = { navigator.push(StatusBarElementsScreen()) },
                    ),
                )
            }
        }

        return Preference.PreferenceGroup(
            title = stringResource(TDMR.strings.pref_novel_status_bar),
            preferenceItems = items,
        )
    }

    @Composable
    private fun intStepper(
        pref: PreferenceData<Int>,
        title: String,
        range: IntRange,
        unit: String = "",
        subtitle: String? = null,
    ): Preference.PreferenceItem.StepperPreference {
        val value = pref.collectAsState().value
        return Preference.PreferenceItem.StepperPreference(
            value = value,
            title = title,
            subtitle = subtitle,
            valueRange = range,
            unit = unit,
            defaultValue = pref.defaultValue(),
            onValueChanged = { pref.set(it) },
            preference = pref,
        )
    }

    @Composable
    private fun floatStepper(
        pref: PreferenceData<Float>,
        title: String,
        range: IntRange,
        unit: String = "",
    ): Preference.PreferenceItem.StepperPreference {
        val scale = NovelReaderLimits.SCALE_TENTHS
        val value = pref.collectAsState().value
        return Preference.PreferenceItem.StepperPreference(
            value = Math.round(value * scale),
            title = title,
            valueRange = range,
            scale = scale,
            unit = unit,
            defaultValue = Math.round(pref.defaultValue() * scale),
            onValueChanged = { pref.set(it / scale.toFloat()) },
            preference = pref,
        )
    }

    @Composable
    private fun getDisplayGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val showSlider = readerPreferences.novelShowProgressSlider.collectAsState().value
        val vertical = readerPreferences.novelVerticalScrollbar.collectAsState().value
        val position = readerPreferences.novelVerticalScrollbarPosition.collectAsState().value
        val mode = NovelScrollbarMode.from(showSlider, vertical, position)

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOfNotNull(
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.novelTheme,
                    entries = mapOf(
                        "app" to "App",
                        "light" to "Light",
                        "dark" to "Dark",
                        "sepia" to "Sepia",
                        "black" to "Black",
                        "grey" to "Grey",
                        "custom" to "Custom",
                    ).toMap(),
                    title = stringResource(TDMR.strings.pref_novel_theme),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.novelRenderingMode,
                    entries = mapOf(
                        "default" to "Native (TextView)",
                        "webview" to "WebView",
                    ).toMap(),
                    title = "Rendering mode",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.fullscreen,
                    title = stringResource(MR.strings.pref_fullscreen),
                ),
                Preference.PreferenceItem.BasicListPreference(
                    value = mode.key,
                    entries = mapOf(
                        NovelScrollbarMode.NONE.key to stringResource(TDMR.strings.novel_scrollbar_none),
                        NovelScrollbarMode.HORIZONTAL.key to stringResource(TDMR.strings.novel_scrollbar_horizontal),
                        NovelScrollbarMode.VERTICAL_LEFT.key to
                            stringResource(TDMR.strings.novel_vertical_scrollbar_left),
                        NovelScrollbarMode.VERTICAL_RIGHT.key to
                            stringResource(TDMR.strings.novel_vertical_scrollbar_right),
                    ),
                    title = stringResource(TDMR.strings.pref_novel_scrollbar_mode),
                    onValueChanged = { key ->
                        readerPreferences.applyScrollbarMode(NovelScrollbarMode.entries.first { it.key == key })
                    },
                ),
                if (mode.isVertical) {
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.novelVerticalProgressSliderSize,
                        entries = mapOf(
                            "half" to stringResource(TDMR.strings.novel_vertical_progress_slider_half),
                            "full" to stringResource(TDMR.strings.novel_vertical_progress_slider_full),
                        ),
                        title = stringResource(TDMR.strings.pref_novel_vertical_progress_slider_size),
                    )
                } else {
                    null
                },
                if (mode != NovelScrollbarMode.NONE) {
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelHideWebViewScrollbar,
                        title = stringResource(TDMR.strings.pref_novel_hide_webview_scrollbar),
                    )
                } else {
                    null
                },
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelKeepScreenOn,
                    title = "Keep screen on",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelCustomBrightness,
                    title = "Custom brightness",
                ),
            ),
        )
    }

    @Composable
    private fun getTextGroup(
        readerPreferences: ReaderPreferences,
        navigator: cafe.adriel.voyager.navigator.Navigator,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Text",
            preferenceItems = listOf(
                intStepper(
                    pref = readerPreferences.novelFontSize,
                    title = stringResource(TDMR.strings.pref_font_size),
                    range = NovelReaderLimits.FONT_SIZE,
                    unit = "px",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.novelFontFamily,
                    entries = mapOf(
                        "sans-serif" to "Sans Serif",
                        "serif" to "Serif",
                        "monospace" to "Monospace",
                        "Georgia, serif" to "Georgia",
                        "Times New Roman, serif" to "Times New Roman",
                        "Arial, sans-serif" to "Arial",
                    ).toMap(),
                    title = stringResource(TDMR.strings.pref_font_family),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = "Font Manager",
                    subtitle = "Download or import custom fonts",
                    onClick = { navigator.push(FontManagerScreen()) },
                ),
                floatStepper(
                    pref = readerPreferences.novelLineHeight,
                    title = stringResource(TDMR.strings.pref_novel_line_height),
                    range = NovelReaderLimits.LINE_HEIGHT_TENTHS,
                    unit = "x",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.novelTextAlign,
                    entries = mapOf(
                        "left" to "Left",
                        "center" to "Center",
                        "right" to "Right",
                        "justify" to "Justify",
                    ).toMap(),
                    title = stringResource(TDMR.strings.pref_novel_text_align),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelForceTextLowercase,
                    title = "Force lowercase",
                    subtitle = "Convert all text to lowercase",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelUseOriginalFonts,
                    title = "Use original fonts (WebView only)",
                    subtitle = "Preserve fonts from the source website",
                ),
            ),
        )
    }

    @Composable
    private fun getNavigationGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val volumeKeys = readerPreferences.novelVolumeKeysScroll.collectAsState().value
        val volumeKeysAmount = readerPreferences.novelVolumeKeysScrollAmount.collectAsState().value

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_reader_navigation),
            // This screen is a global default with no per-series rendering-mode context (see the
            // Content group below), and paged mode only ever applies to WebView-rendered novels -
            // so Swipe navigation stays visible regardless of the paged-mode toggle, since it
            // remains fully functional for TextView-rendered novels either way.
            preferenceItems = listOfNotNull(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelVolumeKeysScroll,
                    title = stringResource(TDMR.strings.pref_novel_volume_keys_scroll),
                ),
                if (volumeKeys) {
                    Preference.PreferenceItem.SliderPreference(
                        value = volumeKeysAmount,
                        valueRange = VOLUME_KEYS_SCROLL_AMOUNT_RANGE,
                        title = stringResource(TDMR.strings.pref_novel_volume_keys_scroll_amount),
                        valueString = if (volumeKeysAmount <= 0) {
                            stringResource(MR.strings.label_default)
                        } else {
                            "${volumeKeysAmount * 10}%"
                        },
                        onValueChanged = {
                            readerPreferences.novelVolumeKeysScrollAmount.set(it)
                        },
                    )
                } else {
                    null
                },
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelTapToScroll,
                    title = stringResource(TDMR.strings.pref_novel_tap_to_scroll),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelSwipeNavigation,
                    title = "Swipe navigation",
                    subtitle = "Swipe left/right to change chapters",
                ),
            ),
        )
    }

    @Composable
    private fun getAutoScrollGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val pref = readerPreferences.novelAutoScrollSpeed
        val speed = pref.collectAsState().value

        return Preference.PreferenceGroup(
            title = stringResource(TDMR.strings.pref_novel_auto_scroll),
            preferenceItems = listOf(
                Preference.PreferenceItem.StepperPreference(
                    value = speed,
                    title = stringResource(TDMR.strings.pref_novel_auto_scroll_speed),
                    valueRange = NovelReaderLimits.AUTO_SCROLL_HALF_STEPS,
                    scale = NovelReaderLimits.AUTO_SCROLL_SCALE,
                    unit = "x",
                    defaultValue = pref.defaultValue(),
                    onValueChanged = { pref.set(it) },
                    preference = pref,
                ),
            ),
        )
    }

    @Composable
    private fun getFormattingGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Formatting",
            preferenceItems = listOf(
                floatStepper(
                    pref = readerPreferences.novelParagraphIndent,
                    title = "Paragraph indent",
                    range = NovelReaderLimits.PARAGRAPH_INDENT_TENTHS,
                    unit = "em",
                ),
                floatStepper(
                    pref = readerPreferences.novelParagraphSpacing,
                    title = "Paragraph spacing",
                    range = NovelReaderLimits.PARAGRAPH_SPACING_TENTHS,
                    unit = "em",
                ),
                intStepper(
                    pref = readerPreferences.novelMarginLeft,
                    title = "Margin left",
                    range = NovelReaderLimits.MARGIN_HORIZONTAL,
                    unit = "dp",
                ),
                intStepper(
                    pref = readerPreferences.novelMarginRight,
                    title = "Margin right",
                    range = NovelReaderLimits.MARGIN_HORIZONTAL,
                    unit = "dp",
                ),
                intStepper(
                    pref = readerPreferences.novelMarginTop,
                    title = "Margin top",
                    range = NovelReaderLimits.MARGIN_VERTICAL,
                    unit = "dp",
                ),
                intStepper(
                    pref = readerPreferences.novelMarginBottom,
                    title = "Margin bottom",
                    range = NovelReaderLimits.MARGIN_VERTICAL,
                    unit = "dp",
                ),
            ),
        )
    }

    @Composable
    private fun getContentGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val infiniteScrollEnabled = readerPreferences.novelInfiniteScroll.collectAsState().value
        val pagedModeEnabled = readerPreferences.novelPagedMode.collectAsState().value

        return Preference.PreferenceGroup(
            title = "Content",
            // This screen is a global default with no per-series rendering-mode context (unlike
            // the per-series reader settings, which correctly gate on renderingMode == "webview"),
            // and paged mode only ever applies to WebView-rendered novels - so Infinite scroll /
            // Auto-load next chapter stay visible here regardless of the paged-mode toggle, since
            // they remain fully functional for TextView-rendered novels either way.
            preferenceItems = buildList {
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelInfiniteScroll,
                        title = "Infinite scroll",
                        subtitle = "Load next chapter automatically while scrolling (non-paged reading only)",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelHideChapterSeparator,
                        title = stringResource(TDMR.strings.pref_novel_hide_chapter_separator),
                        subtitle = stringResource(TDMR.strings.pref_novel_hide_chapter_separator_summary),
                        enabled = infiniteScrollEnabled,
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelPagedMode,
                        title = "Paged mode (WebView only, experimental)",
                        subtitle = "Swipe/tap turns a page instead of scrolling; " +
                            "chapter changes only past the first/last page",
                    ),
                )
                if (pagedModeEnabled) {
                    add(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = readerPreferences.novelPagedSwipeEnabled,
                            title = "Swipe to turn pages",
                            subtitle = "Turn off to navigate paged mode with tap zones only",
                        ),
                    )
                    add(
                        intStepper(
                            pref = readerPreferences.novelPagedDragCommitPercent,
                            title = stringResource(TDMR.strings.pref_novel_paged_drag_commit),
                            subtitle = stringResource(TDMR.strings.pref_novel_paged_drag_commit_summary),
                            range = NovelReaderLimits.PAGED_DRAG_COMMIT_PERCENT,
                            unit = "%",
                        ),
                    )
                }
                add(
                    intStepper(
                        pref = readerPreferences.novelAutoLoadNextChapterAt,
                        title = "Auto-load next chapter at",
                        range = NovelReaderLimits.AUTO_LOAD_NEXT_PERCENT,
                        unit = "%",
                    ),
                )
                add(
                    intStepper(
                        pref = readerPreferences.novelMarkAsReadThreshold,
                        title = "Mark chapter as read at",
                        range = NovelReaderLimits.MARK_AS_READ_PERCENT,
                        unit = "%",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelMarkShortChapterAsRead,
                        title = "Auto-mark short chapters as read",
                        subtitle = "If a chapter fits the screen without scrolling, mark it read immediately",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelHideChapterTitle,
                        title = "Hide chapter title",
                        subtitle = "Strip chapter title from content",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelBlockMedia,
                        title = "Block media",
                        subtitle = "Block images and media loading in both readers",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelTextSelectable,
                        title = "Text selectable",
                        subtitle = "Allow selecting and copying text in the reader",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelForceDictionaryAction,
                        title = stringResource(TDMR.strings.pref_novel_force_dictionary_action),
                        subtitle = stringResource(TDMR.strings.pref_novel_force_dictionary_action_summary),
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelShowRawHtml,
                        title = "Show raw HTML",
                        subtitle = "Display HTML source instead of rendered content",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelSourceCssPriority,
                        title = "Source CSS priority",
                        subtitle = "Allow embedded/source CSS to override reader theme colors",
                    ),
                )
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.novelWebViewStorageEnabled,
                        title = stringResource(TDMR.strings.pref_novel_webview_storage_enabled),
                        subtitle = stringResource(TDMR.strings.pref_novel_webview_storage_enabled_summary),
                    ),
                )
            },
        )
    }

    @Composable
    private fun getTtsGroup(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Text-to-Speech",
            preferenceItems = listOf(
                floatStepper(
                    pref = readerPreferences.novelTtsSpeed,
                    title = "TTS speed",
                    range = NovelReaderLimits.TTS_SPEED_TENTHS,
                    unit = "x",
                ),
                floatStepper(
                    pref = readerPreferences.novelTtsPitch,
                    title = "TTS pitch",
                    range = NovelReaderLimits.TTS_PITCH_TENTHS,
                    unit = "x",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.novelTtsAutoNextChapter,
                    title = "TTS auto-next chapter",
                    subtitle = "Automatically continue to next chapter when TTS finishes",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.novelTtsReadImages,
                    entries = mapOf(
                        TtsImageAnnouncement.MODE_OFF to "Off",
                        TtsImageAnnouncement.MODE_IMAGE to "\"Image\"",
                        TtsImageAnnouncement.MODE_ALT to "Image + alt text",
                    ).toMap(),
                    title = "Read images",
                    subtitle = "What TTS speaks when a chapter contains an image",
                ),
            ),
        )
    }
}
