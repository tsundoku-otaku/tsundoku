package eu.kanade.presentation.reader.settings

import android.speech.tts.TextToSpeech
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatAlignJustify
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.font.FontManager
import eu.kanade.tachiyomi.ui.reader.setting.NovelReaderLimits
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.VOLUME_KEYS_SCROLL_AMOUNT_RANGE
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.RegexDisabledException
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.RegexReplacementsProcessor
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.RegexTimeoutException
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsImageAnnouncement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.InlineSettingsChipRow
import tachiyomi.presentation.core.components.RadioSelectItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.components.StepperItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

private val novelThemes = listOf(
    TDMR.strings.novel_theme_app to "app",
    TDMR.strings.novel_theme_light to "light",
    TDMR.strings.novel_theme_dark to "dark",
    TDMR.strings.novel_theme_sepia to "sepia",
    TDMR.strings.novel_theme_black to "black",
    TDMR.strings.novel_theme_grey to "grey",
    TDMR.strings.novel_theme_custom to "custom",
)

// System fonts - always available
private val systemFonts = listOf(
    TDMR.strings.novel_font_sans_serif to "sans-serif",
    TDMR.strings.novel_font_serif to "serif",
    TDMR.strings.novel_font_monospace to "monospace",
    TDMR.strings.novel_font_georgia to "Georgia, serif",
    TDMR.strings.novel_font_times to "Times New Roman, serif",
    TDMR.strings.novel_font_arial to "Arial, sans-serif",
)

private val textAlignments = listOf(
    Icons.AutoMirrored.Outlined.FormatAlignLeft to "left",
    Icons.Outlined.FormatAlignCenter to "center",
    Icons.AutoMirrored.Outlined.FormatAlignRight to "right",
    Icons.Outlined.FormatAlignJustify to "justify",
)

private val renderingModes = listOf(
    TDMR.strings.novel_render_default to "default",
    TDMR.strings.novel_render_webview to "webview",
)

// Predefined font colors (ARGB int format, 0 = theme default, Int.MIN_VALUE = custom)
private val fontColors = listOf(
    TDMR.strings.novel_color_default to 0,
    TDMR.strings.novel_color_black to 0xFF000000.toInt(),
    TDMR.strings.novel_color_white to 0xFFFFFFFF.toInt(),
    TDMR.strings.novel_color_gray to 0xFF808080.toInt(),
    TDMR.strings.novel_color_dark_gray to 0xFF404040.toInt(),
    TDMR.strings.novel_color_light_gray to 0xFFC0C0C0.toInt(),
    TDMR.strings.novel_color_off_white to 0xFFCCCCCC.toInt(),
    TDMR.strings.novel_color_sepia to 0xFF5C4033.toInt(),
    TDMR.strings.novel_color_custom to Int.MIN_VALUE,
)

// Predefined background colors (ARGB int format, 0 = theme default, Int.MIN_VALUE = custom)
private val backgroundColors = listOf(
    TDMR.strings.novel_color_default to 0,
    TDMR.strings.novel_color_white to 0xFFFFFFFF.toInt(),
    TDMR.strings.novel_color_black to 0xFF000000.toInt(),
    TDMR.strings.novel_color_light_gray to 0xFFF5F5F5.toInt(),
    TDMR.strings.novel_color_dark_gray to 0xFF1A1A1A.toInt(),
    TDMR.strings.novel_color_sepia to 0xFFF4ECD8.toInt(),
    TDMR.strings.novel_color_cream to 0xFFFFFDD0.toInt(),
    TDMR.strings.novel_color_charcoal to 0xFF292832.toInt(),
    TDMR.strings.novel_color_custom to Int.MIN_VALUE,
)

@Composable
internal fun ColumnScope.NovelReadingTab(viewModel: ReaderSettingsViewModel, renderingMode: String) {
    val context = LocalContext.current
    val fontFamily by viewModel.preferences.novelFontFamily.collectAsState()
    val textAlign by viewModel.preferences.novelTextAlign.collectAsState()
    val autoSplitEnabled by viewModel.preferences.novelAutoSplitText.collectAsState()

    // Load custom fonts from FontManager
    val fontManager = remember { context.appGraph.fontManager }
    val resolvedSystemFonts = systemFonts.map { (labelRes, value) -> stringResource(labelRes) to value }
    val allFonts by produceState(initialValue = resolvedSystemFonts) {
        val customFonts = fontManager.getInstalledFonts().map { font ->
            font.name to font.path
        }
        value = resolvedSystemFonts + customFonts
    }

    // Rendering Mode
    InlineSettingsChipRow(TDMR.strings.pref_novel_rendering_mode) {
        renderingModes.forEach { (labelRes, value) ->
            FilterChip(
                selected = renderingMode == value,
                onClick = { viewModel.preferences.novelRenderingMode.set(value) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }

    // Font Family
    RadioSelectItem(
        label = stringResource(TDMR.strings.pref_font_family),
        options = allFonts,
        selected = fontFamily,
        onSelect = { viewModel.preferences.novelFontFamily.set(it) },
        defaultValue = viewModel.preferences.novelFontFamily.defaultValue(),
    )

    // Use Original Fonts (WebView mode only)
    if (renderingMode == "webview") {
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_use_original_fonts),
            pref = viewModel.preferences.novelUseOriginalFonts,
        )
    }

    // Text Alignment
    InlineSettingsChipRow(TDMR.strings.pref_novel_text_align) {
        textAlignments.forEach { (icon, value) ->
            IconToggleButton(
                checked = textAlign == value,
                onCheckedChange = { viewModel.preferences.novelTextAlign.set(value) },
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Icon(imageVector = icon, contentDescription = value)
            }
        }
    }

    // Font Size
    StepperItem(
        label = stringResource(TDMR.strings.pref_font_size),
        pref = viewModel.preferences.novelFontSize,
        valueRange = NovelReaderLimits.FONT_SIZE,
        unit = "px",
    )

    // Line Height: below ~0.5x both TextView and WebView collapse lines so they
    // overlap (text becomes unreadable but not crashy).
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_line_height),
        pref = viewModel.preferences.novelLineHeight,
        valueRange = NovelReaderLimits.LINE_HEIGHT_TENTHS,
        multiplier = NovelReaderLimits.SCALE_TENTHS,
        unit = "x",
    )

    // Paragraph Indentation
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_paragraph_indent),
        pref = viewModel.preferences.novelParagraphIndent,
        valueRange = NovelReaderLimits.PARAGRAPH_INDENT_TENTHS,
        multiplier = NovelReaderLimits.SCALE_TENTHS,
        unit = "em",
    )

    // Paragraph Spacing
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_paragraph_spacing),
        pref = viewModel.preferences.novelParagraphSpacing,
        valueRange = NovelReaderLimits.PARAGRAPH_SPACING_TENTHS,
        multiplier = NovelReaderLimits.SCALE_TENTHS,
        unit = "em",
    )

    // Margins
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_margin_left),
        pref = viewModel.preferences.novelMarginLeft,
        valueRange = NovelReaderLimits.MARGIN_HORIZONTAL,
        unit = "dp",
    )
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_margin_right),
        pref = viewModel.preferences.novelMarginRight,
        valueRange = NovelReaderLimits.MARGIN_HORIZONTAL,
        unit = "dp",
    )
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_margin_top),
        pref = viewModel.preferences.novelMarginTop,
        valueRange = NovelReaderLimits.MARGIN_VERTICAL,
        unit = "dp",
    )
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_margin_bottom),
        pref = viewModel.preferences.novelMarginBottom,
        valueRange = NovelReaderLimits.MARGIN_VERTICAL,
        unit = "dp",
    )

    HorizontalDivider()

    // Auto-split paragraphs
    CheckboxItem(
        label = stringResource(TDMR.strings.novel_auto_split),
        pref = viewModel.preferences.novelAutoSplitText,
    )

    // Word count threshold (only shown when enabled)
    if (autoSplitEnabled) {
        StepperItem(
            label = stringResource(TDMR.strings.novel_split_word_count),
            pref = viewModel.preferences.novelAutoSplitWordCount,
            valueRange = NovelReaderLimits.AUTO_SPLIT_WORD_COUNT,
            step = NovelReaderLimits.AUTO_SPLIT_WORD_COUNT_STEP,
        )
    }
}

@Composable
internal fun ColumnScope.NovelAppearanceTab(viewModel: ReaderSettingsViewModel, renderingMode: String) {
    val theme by viewModel.preferences.novelTheme.collectAsState()
    val fontColor by viewModel.preferences.novelFontColor.collectAsState()
    val backgroundColor by viewModel.preferences.novelBackgroundColor.collectAsState()
    var showFontColorPicker by remember { mutableStateOf(false) }
    var showBgColorPicker by remember { mutableStateOf(false) }

    // Color picker dialogs
    if (showFontColorPicker) {
        ColorPickerDialog(
            title = stringResource(TDMR.strings.pref_novel_font_color),
            initialColor = if (fontColor != 0) fontColor else 0xFF000000.toInt(),
            onDismiss = { showFontColorPicker = false },
            onConfirm = { color ->
                viewModel.preferences.novelFontColor.set(color)
                showFontColorPicker = false
            },
        )
    }

    if (showBgColorPicker) {
        ColorPickerDialog(
            title = stringResource(TDMR.strings.pref_novel_background_color),
            initialColor = if (backgroundColor != 0) backgroundColor else 0xFFFFFFFF.toInt(),
            onDismiss = { showBgColorPicker = false },
            onConfirm = { color ->
                viewModel.preferences.novelBackgroundColor.set(color)
                viewModel.preferences.novelTheme.set("custom")
                showBgColorPicker = false
            },
        )
    }

    // Theme
    SettingsChipRow(TDMR.strings.pref_novel_theme) {
        novelThemes.forEach { (labelRes, value) ->
            FilterChip(
                selected = theme == value,
                // The font color is kept since getThemeColors ignores it when unreadable.
                onClick = {
                    if (value == "custom" && backgroundColor == 0) {
                        showBgColorPicker = true
                    } else {
                        viewModel.preferences.novelTheme.set(value)
                    }
                },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }

    // Font Color
    SettingsChipRow(TDMR.strings.pref_novel_font_color) {
        fontColors.forEach { (labelRes, colorValue) ->
            val isCustom = colorValue == Int.MIN_VALUE
            val isSelected = if (isCustom) {
                fontColors.none { it.second == fontColor } && fontColor != 0
            } else {
                fontColor == colorValue
            }
            FilterChip(
                selected = isSelected,
                onClick = {
                    if (isCustom) {
                        showFontColorPicker = true
                    } else {
                        viewModel.preferences.novelFontColor.set(colorValue)
                    }
                },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val displayColor = when {
                            isCustom && isSelected && fontColor != 0 -> Color(fontColor)
                            !isCustom && colorValue != 0 -> Color(colorValue)
                            else -> null
                        }
                        if (displayColor != null) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(displayColor)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                            )
                        }
                        if (isCustom) {
                            Icon(
                                Icons.Outlined.Palette,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            stringResource(labelRes),
                            modifier = Modifier.padding(
                                start = if (displayColor != null ||
                                    isCustom
                                ) {
                                    4.dp
                                } else {
                                    0.dp
                                },
                            ),
                        )
                    }
                },
            )
        }
    }

    // Background Color
    SettingsChipRow(TDMR.strings.pref_novel_background_color) {
        backgroundColors.forEach { (labelRes, colorValue) ->
            val isCustom = colorValue == Int.MIN_VALUE
            val isSelected = if (isCustom) {
                backgroundColors.none { it.second == backgroundColor } && backgroundColor != 0
            } else {
                backgroundColor == colorValue
            }
            FilterChip(
                selected = isSelected,
                onClick = {
                    if (isCustom) {
                        showBgColorPicker = true
                    } else {
                        viewModel.preferences.novelBackgroundColor.set(colorValue)
                        if (colorValue != 0) {
                            viewModel.preferences.novelTheme.set("custom")
                        } else if (theme == "custom") {
                            viewModel.preferences.novelTheme.set("app")
                        }
                    }
                },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val displayColor = when {
                            isCustom && isSelected && backgroundColor != 0 -> Color(backgroundColor)
                            !isCustom && colorValue != 0 -> Color(colorValue)
                            else -> null
                        }
                        if (displayColor != null) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(displayColor)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                            )
                        }
                        if (isCustom) {
                            Icon(
                                Icons.Outlined.Palette,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            stringResource(labelRes),
                            modifier = Modifier.padding(
                                start = if (displayColor != null ||
                                    isCustom
                                ) {
                                    4.dp
                                } else {
                                    0.dp
                                },
                            ),
                        )
                    }
                },
            )
        }
    }

    // Hide Chapter Title in Content
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_hide_chapter_title),
        pref = viewModel.preferences.novelHideChapterTitle,
    )

    // Force Lowercase Text
    CheckboxItem(
        label = stringResource(TDMR.strings.novel_force_lowercase),
        pref = viewModel.preferences.novelForceTextLowercase,
    )

    // Chapter Title Display Format
    val chapterTitleDisplay by viewModel.preferences.novelChapterTitleDisplay.collectAsState()
    val titleDisplayOptions = listOf(
        stringResource(MR.strings.name) to 0,
        stringResource(TDMR.strings.novel_chapter_display_number) to 1,
        stringResource(TDMR.strings.novel_chapter_display_both) to 2,
    )
    InlineSettingsChipRow(TDMR.strings.pref_novel_chapter_title_display) {
        titleDisplayOptions.forEach { (label, value) ->
            FilterChip(
                selected = chapterTitleDisplay == value,
                onClick = { viewModel.preferences.novelChapterTitleDisplay.set(value) },
                label = { Text(label) },
            )
        }
    }

    // Custom Brightness
    val novelCustomBrightness by viewModel.preferences.novelCustomBrightness.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_custom_brightness),
        pref = viewModel.preferences.novelCustomBrightness,
    )

    if (novelCustomBrightness) {
        val novelCustomBrightnessValue by viewModel.preferences.novelCustomBrightnessValue.collectAsState()
        SliderItem(
            value = novelCustomBrightnessValue,
            valueRange = NovelReaderLimits.BRIGHTNESS,
            steps = 0,
            label = stringResource(MR.strings.pref_custom_brightness),
            onChange = { viewModel.preferences.novelCustomBrightnessValue.set(it) },
        )
    }

    // Keep Screen On
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_keep_screen_on),
        pref = viewModel.preferences.novelKeepScreenOn,
    )

    // Block Media (images, videos, audio)
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_block_media),
        pref = viewModel.preferences.novelBlockMedia,
    )

    // Show Raw HTML (TextView only) - for debugging
    if (renderingMode == "default") {
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_show_raw_html),
            pref = viewModel.preferences.novelShowRawHtml,
        )
    }
}

@Composable
internal fun ColumnScope.NovelControlsTab(viewModel: ReaderSettingsViewModel, renderingMode: String) {
    val autoScrollSpeed by viewModel.preferences.novelAutoScrollSpeed.collectAsState()
    val pagedMode by viewModel.preferences.novelPagedMode.collectAsState()
    val isWebviewPaged = renderingMode == "webview" && pagedMode

    // Auto-scroll has no paged-mode equivalent (continuous scroll vs. discrete page turns), so
    // hide it rather than leave a control that does nothing while paged mode is on.
    if (!isWebviewPaged) {
        StepperItem(
            label = stringResource(TDMR.strings.pref_novel_auto_scroll_speed),
            value = autoScrollSpeed,
            onChange = { viewModel.preferences.novelAutoScrollSpeed.set(it) },
            valueRange = NovelReaderLimits.AUTO_SCROLL_HALF_STEPS,
            defaultValue = viewModel.preferences.novelAutoScrollSpeed.defaultValue(),
            scale = NovelReaderLimits.AUTO_SCROLL_SCALE,
            unit = "x",
        )
    }

    // Volume Keys to Scroll
    val volumeKeysScroll by viewModel.preferences.novelVolumeKeysScroll.collectAsState()
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_volume_keys_scroll),
        pref = viewModel.preferences.novelVolumeKeysScroll,
    )
    // Paged mode always turns exactly one page per volume-key press regardless of this amount.
    if (volumeKeysScroll && !isWebviewPaged) {
        val volumeKeysScrollAmount by viewModel.preferences.novelVolumeKeysScrollAmount.collectAsState()
        SliderItem(
            label = stringResource(TDMR.strings.pref_novel_volume_keys_scroll_amount),
            value = volumeKeysScrollAmount,
            valueRange = VOLUME_KEYS_SCROLL_AMOUNT_RANGE,
            valueString = if (volumeKeysScrollAmount <= 0) {
                stringResource(MR.strings.label_default)
            } else {
                "${volumeKeysScrollAmount * 10}%"
            },
            onChange = { viewModel.preferences.novelVolumeKeysScrollAmount.set(it) },
        )
    }

    // Tap-zone navigation settings for novel viewer
    val navigationModeNovel by viewModel.preferences.navigationModeNovel.collectAsState()
    val novelNavInverted by viewModel.preferences.novelNavInverted.collectAsState()
    val effectiveNavigationModeNovel = if (navigationModeNovel == ReaderPreferences.TAPZONE_DISABLED_INDEX) {
        0
    } else {
        navigationModeNovel
    }
    SettingsChipRow(MR.strings.pref_viewer_nav) {
        ReaderPreferences.TapZones.forEachIndexed { idx, res ->
            if (idx == 0) {
                FilterChip(
                    selected = effectiveNavigationModeNovel == 0,
                    onClick = {
                        viewModel.preferences.navigationModeNovel.set(ReaderPreferences.TAPZONE_DISABLED_INDEX)
                    },
                    label = { Text(stringResource(res)) },
                )
            } else if (idx != ReaderPreferences.TAPZONE_DISABLED_INDEX) {
                FilterChip(
                    selected = effectiveNavigationModeNovel == idx,
                    onClick = { viewModel.preferences.navigationModeNovel.set(idx) },
                    label = { Text(stringResource(res)) },
                )
            }
        }

        FilterChip(
            selected = navigationModeNovel == ReaderPreferences.TAPZONE_CENTER_INDEX,
            onClick = { viewModel.preferences.navigationModeNovel.set(ReaderPreferences.TAPZONE_CENTER_INDEX) },
            label = { Text(stringResource(TDMR.strings.novel_nav_center_only)) },
        )
        FilterChip(
            selected = navigationModeNovel == ReaderPreferences.TAPZONE_CENTER_LARGE_INDEX,
            onClick = { viewModel.preferences.navigationModeNovel.set(ReaderPreferences.TAPZONE_CENTER_LARGE_INDEX) },
            label = { Text(stringResource(TDMR.strings.novel_nav_center_large)) },
        )
        FilterChip(
            selected = navigationModeNovel == ReaderPreferences.TAPZONE_BOTTOM_INDEX,
            onClick = { viewModel.preferences.navigationModeNovel.set(ReaderPreferences.TAPZONE_BOTTOM_INDEX) },
            label = { Text(stringResource(TDMR.strings.novel_status_bar_position_bottom)) },
        )
    }

    val invertOptions = when {
        effectiveNavigationModeNovel == 0 -> emptyList()
        navigationModeNovel == ReaderPreferences.TAPZONE_CENTER_INDEX ||
            navigationModeNovel == ReaderPreferences.TAPZONE_CENTER_LARGE_INDEX -> emptyList()
        navigationModeNovel == ReaderPreferences.TAPZONE_BOTTOM_INDEX -> listOf(
            ReaderPreferences.TappingInvertMode.NONE to TDMR.strings.novel_status_bar_position_bottom,
            ReaderPreferences.TappingInvertMode.VERTICAL to TDMR.strings.novel_status_bar_position_top,
        )
        else -> ReaderPreferences.TappingInvertMode.entries.map { it to it.titleRes }
    }
    if (invertOptions.isNotEmpty()) {
        SettingsChipRow(MR.strings.pref_read_with_tapping_inverted) {
            invertOptions.forEach { (entry, label) ->
                FilterChip(
                    selected = entry == novelNavInverted,
                    onClick = { viewModel.preferences.novelNavInverted.set(entry) },
                    label = { Text(stringResource(label)) },
                )
            }
        }
    }

    if (navigationModeNovel == ReaderPreferences.TAPZONE_BOTTOM_INDEX) {
        StepperItem(
            label = stringResource(TDMR.strings.novel_nav_zone_height),
            pref = viewModel.preferences.novelBottomZoneHeight,
            valueRange = NovelReaderLimits.BOTTOM_ZONE_HEIGHT_PERCENT,
            unit = "%",
        )
    }

    // Swipe Navigation - paged mode's swipe IS the page-turn gesture, so this has no meaning
    // while it's on. Gated on isWebviewPaged, not the raw pref: paged mode only ever applies to
    // webview, so this setting must stay visible for a textview-rendered novel either way.
    if (!isWebviewPaged) {
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_swipe_navigation),
            pref = viewModel.preferences.novelSwipeNavigation,
        )
    }

    // Text Selection
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_text_selectable),
        pref = viewModel.preferences.novelTextSelectable,
    )

    // Progress slider mode
    val showProgressSlider by viewModel.preferences.novelShowProgressSlider.collectAsState()
    val showVerticalScrollbar by viewModel.preferences.novelVerticalScrollbar.collectAsState()
    val verticalScrollbarPosition by viewModel.preferences.novelVerticalScrollbarPosition.collectAsState()
    val scrollbarMode = NovelScrollbarMode.from(showProgressSlider, showVerticalScrollbar, verticalScrollbarPosition)
    val scrollbarModeOptions = listOf(
        NovelScrollbarMode.NONE to TDMR.strings.novel_scrollbar_none,
        NovelScrollbarMode.HORIZONTAL to TDMR.strings.novel_scrollbar_horizontal,
        NovelScrollbarMode.VERTICAL_LEFT to TDMR.strings.novel_vertical_scrollbar_left,
        NovelScrollbarMode.VERTICAL_RIGHT to TDMR.strings.novel_vertical_scrollbar_right,
    )
    SettingsChipRow(TDMR.strings.pref_novel_scrollbar_mode) {
        scrollbarModeOptions.forEach { (mode, labelRes) ->
            FilterChip(
                selected = scrollbarMode == mode,
                onClick = { viewModel.preferences.applyScrollbarMode(mode) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }

    val verticalProgressSliderSize by viewModel.preferences.novelVerticalProgressSliderSize.collectAsState()
    if (scrollbarMode.isVertical) {
        val verticalSizeOptions = listOf(
            stringResource(TDMR.strings.novel_vertical_progress_slider_half) to "half",
            stringResource(TDMR.strings.novel_vertical_progress_slider_full) to "full",
        )
        InlineSettingsChipRow(TDMR.strings.pref_novel_vertical_progress_slider_size) {
            verticalSizeOptions.forEach { (label, value) ->
                FilterChip(
                    selected = verticalProgressSliderSize == value,
                    onClick = { viewModel.preferences.novelVerticalProgressSliderSize.set(value) },
                    label = { Text(label) },
                )
            }
        }
    }

    // Infinite Scroll - gated on isWebviewPaged (see Swipe Navigation above): stays fully
    // functional, and visible, for a textview-rendered novel regardless of the paged-mode pref.
    val infiniteScrollEnabled by viewModel.preferences.novelInfiniteScroll.collectAsState()
    if (!isWebviewPaged) {
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_infinite_scroll),
            checked = infiniteScrollEnabled,
            onClick = { viewModel.preferences.novelInfiniteScroll.set(!infiniteScrollEnabled) },
        )
        if (infiniteScrollEnabled) {
            CheckboxItem(
                label = stringResource(TDMR.strings.pref_novel_hide_chapter_separator),
                pref = viewModel.preferences.novelHideChapterSeparator,
            )
        }
    }

    // Paged Mode (WebView only, experimental) - swipe/tap turns a page instead of scrolling.
    // The page-number display only means anything once this is on, so it's shown right here
    // rather than in the unrelated Display group.
    if (renderingMode == "webview") {
        CheckboxItem(
            label = "Paged mode (experimental)",
            checked = pagedMode,
            onClick = { viewModel.preferences.novelPagedMode.set(!pagedMode) },
        )
        if (pagedMode) {
            CheckboxItem(
                label = "Swipe to turn pages",
                pref = viewModel.preferences.novelPagedSwipeEnabled,
            )
        }
    }

    // Auto-load next chapter at percentage (only relevant when infinite scroll is enabled)
    val autoLoadAt by viewModel.preferences.novelAutoLoadNextChapterAt.collectAsState()
    LaunchedEffect(autoLoadAt) {
        // Older installs may have persisted 0; treat it as legacy/unset and normalize to default.
        if (autoLoadAt <= 0) {
            viewModel.preferences.novelAutoLoadNextChapterAt.set(95)
        }
    }
    if (infiniteScrollEnabled && !isWebviewPaged) {
        StepperItem(
            label = stringResource(TDMR.strings.pref_novel_auto_load_next_at),
            pref = viewModel.preferences.novelAutoLoadNextChapterAt,
            valueRange = NovelReaderLimits.AUTO_LOAD_NEXT_PERCENT,
            unit = "%",
        )
    }

    // Status Bar
    HorizontalDivider()
    val statusBarEnabled by viewModel.preferences.novelStatusBarEnabled.collectAsState()
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_status_bar),
        pref = viewModel.preferences.novelStatusBarEnabled,
    )
    if (statusBarEnabled) {
        val statusBarPosition by viewModel.preferences.novelStatusBarPosition.collectAsState()
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_at_top),
            checked = statusBarPosition == "top",
            onClick = {
                viewModel.preferences.novelStatusBarPosition.set(
                    if (statusBarPosition == "top") "bottom" else "top",
                )
            },
        )
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_show_time),
            pref = viewModel.preferences.novelStatusBarShowTime,
        )
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_show_battery),
            pref = viewModel.preferences.novelStatusBarShowBattery,
        )
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_show_chapter_number),
            pref = viewModel.preferences.novelStatusBarShowChapterNumber,
        )
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_show_chapter_title),
            pref = viewModel.preferences.novelStatusBarShowChapterTitle,
        )
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_status_bar_show_progress),
            pref = viewModel.preferences.novelStatusBarShowProgress,
        )
        val statusBarSize by viewModel.preferences.novelStatusBarSize.collectAsState()
        val statusBarSizeOptions = listOf(
            stringResource(TDMR.strings.novel_status_bar_size_small) to "small",
            stringResource(TDMR.strings.novel_status_bar_size_medium) to "medium",
        )
        InlineSettingsChipRow(TDMR.strings.pref_novel_status_bar_size) {
            statusBarSizeOptions.forEach { (label, value) ->
                FilterChip(
                    selected = statusBarSize == value,
                    onClick = { viewModel.preferences.novelStatusBarSize.set(value) },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
internal fun ColumnScope.NovelAdvancedTab(viewModel: ReaderSettingsViewModel, renderingMode: String) {
    RegexReplacementSection(viewModel)

    if (renderingMode != "webview") {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(TDMR.strings.novel_advanced_webview_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(TDMR.strings.novel_no_cssjs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
        return
    }

    // Show embedded CSS/JS toggles even when not an EPUB source — these control embedded styles/scripts
    CheckboxItem(
        label = "Enable embedded CSS",
        pref = viewModel.preferences.enableEpubStyles,
    )

    CheckboxItem(
        label = "Enable embedded JS",
        pref = viewModel.preferences.enableEpubJs,
    )

    // Allow user to choose whether source CSS has priority over reader theme
    CheckboxItem(
        label = "Source CSS priority",
        pref = viewModel.preferences.novelSourceCssPriority,
    )

    SnippetSection(
        title = stringResource(TDMR.strings.pref_novel_css_snippets),
        snippetsPref = viewModel.preferences.novelCustomCssSnippets,
        categoriesPref = viewModel.preferences.novelCssCategories,
        isJs = false,
    )
    SnippetSection(
        title = stringResource(TDMR.strings.pref_novel_js_snippets),
        snippetsPref = viewModel.preferences.novelCustomJsSnippets,
        categoriesPref = viewModel.preferences.novelJsCategories,
        isJs = true,
    )
}

private fun <T> buildSectionActions(
    items: List<T>,
    categories: List<SnippetCategory>,
    idOf: (T) -> String,
    enabledOf: (T) -> Boolean,
    categoryOf: (T) -> String?,
    withEnabled: (T, Boolean) -> T,
    withoutCategory: (List<T>, String) -> List<T>,
    saveItems: (List<T>) -> Unit,
    saveCategories: (List<SnippetCategory>) -> Unit,
    onAddEntry: (String?) -> Unit,
    onEditEntry: (String) -> Unit,
): CategorizedSectionActions {
    val knownIds = categories.mapTo(HashSet()) { it.id }
    val groupOf: (T) -> String? = { categoryOf(it)?.takeIf { id -> id in knownIds } }
    return CategorizedSectionActions(
        onAddEntry = onAddEntry,
        onEditEntry = onEditEntry,
        onDeleteEntry = { id -> saveItems(items.filterNot { idOf(it) == id }) },
        onToggleEntry = { id ->
            saveItems(items.map { if (idOf(it) == id) withEnabled(it, !enabledOf(it)) else it })
        },
        onMoveEntry = { id, delta -> saveItems(items.moveWithinGroup(id, delta, idOf, groupOf)) },
        onMoveEntryToEdge = { id, toTop -> saveItems(items.moveToGroupEdge(id, toTop, idOf, groupOf)) },
        onMoveCategoryToEdge = { id, toTop -> saveCategories(categories.moveCategoryToEdge(id, toTop)) },
        onSortEnabledFirst = { saveItems(items.sortedByDescending(enabledOf)) },
        onAddCategory = { name -> saveCategories(categories + SnippetCategory(name = name)) },
        onRenameCategory = { id, name -> saveCategories(renameCategory(categories, id, name)) },
        onDeleteCategory = { id ->
            saveCategories(removeCategory(categories, id))
            saveItems(withoutCategory(items, id))
        },
        onToggleCategory = { id ->
            val gateOpen = categories.firstOrNull { it.id == id }?.manuallyEnabled != false
            val children = items.filter { groupOf(it) == id }
            val allActive = gateOpen && children.isNotEmpty() && children.all(enabledOf)
            if (!gateOpen) saveCategories(toggleCategoryEnabled(categories, id))
            saveItems(items.map { if (groupOf(it) == id) withEnabled(it, !allActive) else it })
        },
    )
}

private fun createCategory(
    categories: List<SnippetCategory>,
    name: String,
    categoriesPref: Preference<String>,
): SnippetCategory {
    val category = SnippetCategory(name = name)
    categoriesPref.set(SnippetJson.encodeToString(categories + category))
    return category
}

@Composable
private fun SnippetSection(
    title: String,
    snippetsPref: Preference<String>,
    categoriesPref: Preference<String>,
    isJs: Boolean,
) {
    val snippetsJson by snippetsPref.collectAsState()
    val categoriesJson by categoriesPref.collectAsState()
    val decoded = remember(snippetsJson) { decodeSnippetsOrNull(snippetsJson) }
    val snippets = decoded.orEmpty()
    val decodedCategories = remember(categoriesJson) { decodeCategoriesOrNull(categoriesJson) }
    val categories = decodedCategories.orEmpty()

    val loadFailed = decoded == null || decodedCategories == null

    var showDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CodeSnippet?>(null) }
    var newInCategory by remember { mutableStateOf<String?>(null) }

    val entries = remember(snippets) {
        snippets.map {
            ManagedEntry(
                id = it.id,
                title = it.title,
                detail = it.code.lineSequence().firstOrNull { line -> line.isNotBlank() }?.trim(),
                enabled = it.enabled,
                categoryId = it.categoryId,
            )
        }
    }

    val actions = buildSectionActions(
        items = snippets,
        categories = categories,
        idOf = { it.id },
        enabledOf = { it.enabled },
        categoryOf = { it.categoryId },
        withEnabled = { item, enabled -> item.copy(enabled = enabled) },
        withoutCategory = { list, id -> list.withoutCategory(id) },
        saveItems = { snippetsPref.set(SnippetJson.encodeToString(it)) },
        saveCategories = { categoriesPref.set(SnippetJson.encodeToString(it)) },
        onAddEntry = {
            newInCategory = it
            showDialog = true
        },
        onEditEntry = { id -> editing = snippets.firstOrNull { it.id == id } },
    )

    CategorizedSection(
        stateKey = if (isJs) "js" else "css",
        title = title,
        icon = Icons.Outlined.Code,
        entries = entries,
        categories = categories,
        emptyText = stringResource(TDMR.strings.novel_no_snippets),
        addContentDescription = stringResource(TDMR.strings.novel_add_snippet),
        deleteConfirmText = stringResource(TDMR.strings.novel_delete_snippet_confirm),
        loadFailed = loadFailed,
        actions = actions,
    )

    // A list that can't be read must not be saved over with just the edited item
    if ((showDialog || editing != null) && !loadFailed) {
        val current = editing
        SnippetEditDialog(
            title = stringResource(
                when {
                    current != null && isJs -> TDMR.strings.novel_edit_js_snippet
                    current != null -> TDMR.strings.novel_edit_css_snippet
                    isJs -> TDMR.strings.novel_add_js_snippet
                    else -> TDMR.strings.novel_add_css_snippet
                },
            ),
            initialSnippet = current,
            initialCategoryId = newInCategory,
            focusCodeFieldByDefault = current != null,
            showRunOnAppend = isJs,
            existingSafeTitles = snippets
                .filterNot { it.id == current?.id }
                .mapTo(mutableSetOf()) { it.safeTitle() },
            categories = categories,
            onCreateCategory = { name -> createCategory(categories, name, categoriesPref) },
            onDismiss = {
                showDialog = false
                editing = null
                newInCategory = null
            },
            onConfirm = { snippet ->
                val updated = if (current != null) {
                    snippets.map { if (it.id == current.id) snippet else it }
                } else {
                    val enabled =
                        newItemEnabled(snippet.categoryId, snippets, categories, { it.categoryId }) { it.enabled }
                    snippets + snippet.copy(enabled = enabled)
                }
                snippetsPref.set(SnippetJson.encodeToString(updated))
                showDialog = false
                editing = null
                newInCategory = null
            },
        )
    }
}

@Composable
private fun SnippetEditDialog(
    title: String,
    initialSnippet: CodeSnippet?,
    initialCategoryId: String?,
    focusCodeFieldByDefault: Boolean,
    showRunOnAppend: Boolean,
    existingSafeTitles: Set<String>,
    categories: List<SnippetCategory>,
    onCreateCategory: (String) -> SnippetCategory,
    onDismiss: () -> Unit,
    onConfirm: (CodeSnippet) -> Unit,
) {
    var snippetTitle by remember { mutableStateOf(initialSnippet?.title ?: "") }
    var snippetCode by remember { mutableStateOf(initialSnippet?.code ?: "") }
    var runOnAppend by remember { mutableStateOf(initialSnippet?.runOnAppend ?: false) }
    var categoryId by remember { mutableStateOf(initialSnippet?.categoryId ?: initialCategoryId) }
    val codeFocusRequester = remember { FocusRequester() }
    val trimmedSafeTitle = safeTitleOf(snippetTitle.trim())
    val isDuplicateTitle = existingSafeTitles.contains(trimmedSafeTitle)

    LaunchedEffect(focusCodeFieldByDefault) {
        if (focusCodeFieldByDefault) {
            codeFocusRequester.requestFocus()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = snippetTitle,
                    onValueChange = { snippetTitle = it },
                    label = { Text(stringResource(TDMR.strings.novel_snippet_title)) },
                    singleLine = true,
                    isError = isDuplicateTitle,
                    supportingText = if (isDuplicateTitle) {
                        { Text(stringResource(TDMR.strings.novel_snippet_duplicate_title, trimmedSafeTitle)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = snippetCode,
                    onValueChange = { snippetCode = it },
                    label = { Text(stringResource(TDMR.strings.novel_snippet_code)) },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .focusRequester(codeFocusRequester),
                )
                if (showRunOnAppend) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runOnAppend = !runOnAppend }
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = runOnAppend,
                            onCheckedChange = { runOnAppend = it },
                        )
                        Text(
                            text = stringResource(TDMR.strings.novel_snippet_run_on_append),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
                CategoryPicker(
                    categories = categories,
                    selectedId = categoryId,
                    onSelect = { categoryId = it },
                    onCreate = onCreateCategory,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = snippetTitle.isNotBlank() && snippetCode.isNotBlank() && !isDuplicateTitle,
                onClick = {
                    onConfirm(
                        CodeSnippet(
                            title = snippetTitle.trim(),
                            code = snippetCode,
                            enabled = initialSnippet?.enabled ?: true,
                            runOnAppend = runOnAppend,
                            id = initialSnippet?.id ?: java.util.UUID.randomUUID().toString(),
                            categoryId = categoryId,
                        ),
                    )
                },
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun RegexReplacementSection(viewModel: ReaderSettingsViewModel) {
    val rulesPref = viewModel.preferences.novelRegexReplacements
    val categoriesPref = viewModel.preferences.novelRegexCategories
    val rulesJson by rulesPref.collectAsState()
    val categoriesJson by categoriesPref.collectAsState()
    val decoded = remember(rulesJson) { decodeRegexRulesOrNull(rulesJson) }
    val rules = decoded.orEmpty()
    val decodedCategories = remember(categoriesJson) { decodeCategoriesOrNull(categoriesJson) }
    val categories = decodedCategories.orEmpty()

    val loadFailed = decoded == null || decodedCategories == null

    var showDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<RegexReplacement?>(null) }
    var newInCategory by remember { mutableStateOf<String?>(null) }

    val kindRegex = stringResource(TDMR.strings.novel_rule_kind_regex)
    val kindText = stringResource(TDMR.strings.novel_rule_kind_text)
    val removeLabel = stringResource(TDMR.strings.novel_rule_remove)
    val flagWholeWord = stringResource(TDMR.strings.novel_rule_flag_whole_word)
    val flagCaseSensitive = stringResource(TDMR.strings.novel_rule_flag_case_sensitive)
    val entries = rules.map {
        val flags = buildList {
            if (!it.isRegex && it.matchWholeWord) add(flagWholeWord)
            if (it.caseSensitive) add(flagCaseSensitive)
        }
        ManagedEntry(
            id = it.id,
            title = it.title,
            detail = stringResource(
                TDMR.strings.novel_rule_detail_format,
                if (it.isRegex) kindRegex else kindText,
                if (it.isRegex) "/${it.pattern}/" else it.pattern,
                it.replacement.ifEmpty { removeLabel },
                if (flags.isEmpty()) {
                    ""
                } else {
                    stringResource(TDMR.strings.novel_rule_flags_format, flags.joinToString(", "))
                },
            ),
            enabled = it.enabled,
            categoryId = it.categoryId,
        )
    }

    val actions = buildSectionActions(
        items = rules,
        categories = categories,
        idOf = { it.id },
        enabledOf = { it.enabled },
        categoryOf = { it.categoryId },
        withEnabled = { item, enabled -> item.copy(enabled = enabled) },
        withoutCategory = { list, id -> list.withoutCategory(id) },
        saveItems = { rulesPref.set(SnippetJson.encodeToString(it)) },
        saveCategories = { categoriesPref.set(SnippetJson.encodeToString(it)) },
        onAddEntry = {
            newInCategory = it
            showDialog = true
        },
        onEditEntry = { id -> editing = rules.firstOrNull { it.id == id } },
    )

    CategorizedSection(
        stateKey = "regex",
        title = stringResource(TDMR.strings.novel_regex_find_replace),
        icon = Icons.Outlined.FindReplace,
        entries = entries,
        categories = categories,
        emptyText = stringResource(TDMR.strings.novel_no_rules),
        addContentDescription = stringResource(TDMR.strings.novel_add_rule),
        deleteConfirmText = stringResource(TDMR.strings.novel_delete_rule_confirm),
        loadFailed = loadFailed,
        actions = actions,
    )

    // A list that can't be read must not be saved over with just the edited item
    if ((showDialog || editing != null) && !loadFailed) {
        val current = editing
        RegexEditDialog(
            initialRule = current,
            initialCategoryId = newInCategory,
            categories = categories,
            onCreateCategory = { name -> createCategory(categories, name, categoriesPref) },
            onDismiss = {
                showDialog = false
                editing = null
                newInCategory = null
            },
            onConfirm = { rule ->
                val updated = if (current != null) {
                    rules.map { if (it.id == current.id) rule else it }
                } else {
                    val enabled = newItemEnabled(rule.categoryId, rules, categories, { it.categoryId }) { it.enabled }
                    rules + rule.copy(enabled = enabled)
                }
                rulesPref.set(SnippetJson.encodeToString(updated))
                showDialog = false
                editing = null
                newInCategory = null
            },
        )
    }
}

@Composable
private fun RegexEditDialog(
    initialRule: RegexReplacement?,
    initialCategoryId: String?,
    categories: List<SnippetCategory>,
    onCreateCategory: (String) -> SnippetCategory,
    onDismiss: () -> Unit,
    onConfirm: (RegexReplacement) -> Unit,
) {
    var title by remember { mutableStateOf(initialRule?.title ?: "") }
    var pattern by remember { mutableStateOf(initialRule?.pattern ?: "") }
    var replacement by remember { mutableStateOf(initialRule?.replacement ?: "") }
    var isRegex by remember { mutableStateOf(initialRule?.isRegex ?: true) }
    var matchWholeWord by remember { mutableStateOf(initialRule?.matchWholeWord ?: false) }
    var caseSensitive by remember { mutableStateOf(initialRule?.caseSensitive ?: false) }
    var categoryId by remember { mutableStateOf(initialRule?.categoryId ?: initialCategoryId) }
    var testInput by remember { mutableStateOf("") }
    var testOutput by remember { mutableStateOf<String?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    var testRunning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun testSnapshot() = listOf(pattern, replacement, isRegex, matchWholeWord, caseSensitive, testInput)

    // Pre-compute strings for non-composable onClick callbacks
    val patternEmptyText = stringResource(TDMR.strings.novel_pattern_empty)
    val invalidRegexText = stringResource(TDMR.strings.novel_invalid_regex)
    val regexTimedOutText = stringResource(TDMR.strings.novel_regex_timed_out)
    val regexDisabledText = stringResource(TDMR.strings.novel_regex_disabled)
    val invalidRegexFormatText = stringResource(TDMR.strings.novel_invalid_regex_format, "%s")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initialRule !=
                    null
                ) {
                    stringResource(TDMR.strings.novel_edit_rule)
                } else {
                    stringResource(TDMR.strings.novel_add_rule_title)
                },
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(TDMR.strings.novel_rule_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pattern,
                    onValueChange = {
                        pattern = it
                        testOutput = null
                        testError = null
                    },
                    label = {
                        Text(
                            if (isRegex) {
                                stringResource(
                                    TDMR.strings.novel_regex_pattern,
                                )
                            } else {
                                stringResource(TDMR.strings.novel_find_text)
                            },
                        )
                    },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                OutlinedTextField(
                    value = replacement,
                    onValueChange = {
                        replacement = it
                        testOutput = null
                    },
                    label = { Text(stringResource(TDMR.strings.novel_replace_with)) },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = isRegex,
                        onCheckedChange = {
                            isRegex = it
                            testOutput = null
                            testError = null
                            // Reset whole-word/case-sensitive when switching regex mode
                            if (it) {
                                matchWholeWord = false
                                caseSensitive = false
                            }
                        },
                    )
                    Text(stringResource(TDMR.strings.novel_use_regex), modifier = Modifier.padding(start = 4.dp))
                }

                // Hint text for current mode
                Text(
                    text = stringResource(
                        if (isRegex) TDMR.strings.novel_regex_pattern else TDMR.strings.novel_find_text,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 4.dp),
                )

                if (!isRegex) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = matchWholeWord,
                            onCheckedChange = {
                                matchWholeWord = it
                                testOutput = null
                                testError = null
                            },
                        )
                        Text(
                            stringResource(TDMR.strings.novel_match_whole_word),
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = caseSensitive,
                            onCheckedChange = {
                                caseSensitive = it
                                testOutput = null
                                testError = null
                            },
                        )
                        Text(
                            stringResource(TDMR.strings.novel_case_sensitive_matching),
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }

                CategoryPicker(
                    categories = categories,
                    selectedId = categoryId,
                    onSelect = { categoryId = it },
                    onCreate = onCreateCategory,
                )

                // Test section
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = stringResource(TDMR.strings.novel_test),
                    style = MaterialTheme.typography.titleSmall,
                )
                OutlinedTextField(
                    value = testInput,
                    onValueChange = {
                        testInput = it
                        testOutput = null
                        testError = null
                    },
                    label = { Text(stringResource(TDMR.strings.novel_sample_input)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                TextButton(
                    onClick = {
                        if (pattern.isBlank()) {
                            testError = patternEmptyText
                            return@TextButton
                        }
                        val rule = RegexReplacement(
                            title = title,
                            pattern = pattern,
                            replacement = replacement,
                            isRegex = isRegex,
                            matchWholeWord = if (isRegex) false else matchWholeWord,
                            caseSensitive = if (isRegex) false else caseSensitive,
                        )
                        val input = testInput
                        val snapshot = testSnapshot()
                        testRunning = true
                        scope.launch {
                            val (output, error) = try {
                                val result = withContext(Dispatchers.Default) {
                                    RegexReplacementsProcessor.test(rule, input)
                                }
                                Pair<String?, String?>(result, null)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: RegexTimeoutException) {
                                null to regexTimedOutText
                            } catch (e: RegexDisabledException) {
                                null to regexDisabledText
                            } catch (e: StackOverflowError) {
                                null to regexTimedOutText
                            } catch (e: Exception) {
                                null to (e.message ?: invalidRegexText)
                            } finally {
                                testRunning = false
                            }
                            if (testSnapshot() == snapshot) {
                                testOutput = output
                                testError = error
                            }
                        }
                    },
                    enabled = !testRunning,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(stringResource(TDMR.strings.novel_run_test))
                }
                testOutput?.let {
                    Text(
                        text = stringResource(TDMR.strings.novel_output_format, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                testError?.let {
                    Text(
                        text = stringResource(TDMR.strings.novel_error_format, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (title.isNotBlank() && pattern.isNotBlank()) {
                        if (isRegex) {
                            try {
                                Regex(pattern)
                            } catch (e: Exception) {
                                testError = invalidRegexFormatText.replace("%s", e.message ?: "")
                                return@TextButton
                            }
                        }
                        onConfirm(
                            RegexReplacement(
                                title = title.trim(),
                                pattern = pattern,
                                replacement = replacement,
                                enabled = initialRule?.enabled ?: true,
                                isRegex = isRegex,
                                matchWholeWord = if (isRegex) false else matchWholeWord,
                                caseSensitive = if (isRegex) false else caseSensitive,
                                id = initialRule?.id ?: java.util.UUID.randomUUID().toString(),
                                categoryId = categoryId,
                            ),
                        )
                    }
                },
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.NovelTtsTab(viewModel: ReaderSettingsViewModel, renderingMode: String) {
    val context = LocalContext.current
    val ttsVoice by viewModel.preferences.novelTtsVoice.collectAsState()
    val ttsEnableHighlight by viewModel.preferences.novelTtsEnableHighlight.collectAsState()
    val ttsHighlightStyle by viewModel.preferences.novelTtsHighlightStyle.collectAsState()
    val ttsHighlightColor by viewModel.preferences.novelTtsHighlightColor.collectAsState()
    val ttsHighlightTextColor by viewModel.preferences.novelTtsHighlightTextColor.collectAsState()
    val ttsReadImages by viewModel.preferences.novelTtsReadImages.collectAsState()
    var showHighlightBgColorPicker by remember { mutableStateOf(false) }
    var showHighlightTextColorPicker by remember { mutableStateOf(false) }

    if (showHighlightBgColorPicker) {
        ColorPickerDialog(
            title = "TTS Highlight Background",
            initialColor = ttsHighlightColor,
            onDismiss = { showHighlightBgColorPicker = false },
            onConfirm = { color ->
                viewModel.preferences.novelTtsHighlightColor.set(color)
                showHighlightBgColorPicker = false
            },
        )
    }

    if (showHighlightTextColorPicker) {
        ColorPickerDialog(
            title = "TTS Highlight Text",
            initialColor = ttsHighlightTextColor,
            onDismiss = { showHighlightTextColorPicker = false },
            onConfirm = { color ->
                viewModel.preferences.novelTtsHighlightTextColor.set(color)
                showHighlightTextColorPicker = false
            },
        )
    }

    // Load available voices using TTS
    val availableVoices = remember { mutableStateListOf<Pair<String, String>>() }

    DisposableEffect(Unit) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val voices = tts?.voices ?: emptySet()
                availableVoices.clear()
                availableVoices.add("" to context.stringResource(TDMR.strings.novel_tts_default_voice))
                voices.filter { !it.isNetworkConnectionRequired }
                    .sortedBy { "${it.locale.displayLanguage} (${it.name})" }
                    .forEach { voice ->
                        val displayName = "${voice.locale.displayLanguage} (${voice.name})"
                        availableVoices.add(voice.name to displayName)
                    }
            }
        }
        onDispose {
            tts.shutdown()
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    // Section Header
    Text(
        text = stringResource(TDMR.strings.pref_novel_tts_section),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    // Voice Selection Dropdown
    if (availableVoices.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        val selectedVoiceDisplay = availableVoices.find { it.first == ttsVoice }?.second
            ?: "Default (System)"

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                text = stringResource(TDMR.strings.pref_novel_tts_voice),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = !expanded },
            ) {
                OutlinedTextField(
                    value = selectedVoiceDisplay,
                    onValueChange = { },
                    readOnly = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    availableVoices.forEach { (voiceName, displayName) ->
                        DropdownMenuItem(
                            text = { Text(displayName) },
                            onClick = {
                                viewModel.preferences.novelTtsVoice.set(voiceName)
                                expanded = false
                            },
                        )
                    }
                }
            }
        }
    }

    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_tts_speed),
        pref = viewModel.preferences.novelTtsSpeed,
        valueRange = NovelReaderLimits.TTS_SPEED_TENTHS,
        multiplier = NovelReaderLimits.SCALE_TENTHS,
        unit = "x",
    )
    StepperItem(
        label = stringResource(TDMR.strings.pref_novel_tts_pitch),
        pref = viewModel.preferences.novelTtsPitch,
        valueRange = NovelReaderLimits.TTS_PITCH_TENTHS,
        multiplier = NovelReaderLimits.SCALE_TENTHS,
        unit = "x",
    )

    // Auto-play next chapter
    CheckboxItem(
        label = stringResource(TDMR.strings.pref_novel_tts_auto_next),
        pref = viewModel.preferences.novelTtsAutoNextChapter,
    )

    // What TTS speaks when the chapter contains an image
    SettingsChipRow("Read images") {
        listOf(
            TtsImageAnnouncement.MODE_OFF to "Off",
            TtsImageAnnouncement.MODE_IMAGE to "\"Image\"",
            TtsImageAnnouncement.MODE_ALT to "Image + alt text",
        ).forEach { (value, label) ->
            FilterChip(
                selected = ttsReadImages == value,
                onClick = { viewModel.preferences.novelTtsReadImages.set(value) },
                label = { Text(label) },
            )
        }
    }

    // TTS text detection for degraded chapter markup (bare div/span lines, nested boxes).
    // WebView-only: the TextView renderer speaks its already-extracted text directly.
    if (renderingMode == "webview") {
        CheckboxItem(
            label = stringResource(TDMR.strings.pref_novel_tts_text_detection_fix),
            pref = viewModel.preferences.novelTtsTextDetectionFix,
        )
    }

    // Enable TTS highlighting
    CheckboxItem(
        label = "Enable paragraph highlighting during TTS",
        pref = viewModel.preferences.novelTtsEnableHighlight,
    )

    // Highlight style selector (pill chips)
    if (ttsEnableHighlight) {
        SettingsChipRow("Highlight style") {
            listOf(
                "background" to "Background",
                "underline" to "Underline",
                "outline" to "Outline",
            ).forEach { (value, label) ->
                FilterChip(
                    selected = ttsHighlightStyle == value,
                    onClick = { viewModel.preferences.novelTtsHighlightStyle.set(value) },
                    label = { Text(label) },
                )
            }
        }

        SettingsChipRow(TDMR.strings.pref_novel_background_color) {
            listOf(
                0xFFFFD54F.toInt() to "Amber",
                0xFF90CAF9.toInt() to "Blue",
                0xFFA5D6A7.toInt() to "Green",
                0xFFF48FB1.toInt() to "Pink",
                Int.MIN_VALUE to "Custom",
            ).forEach { (colorValue, label) ->
                val selected = if (colorValue == Int.MIN_VALUE) {
                    listOf(0xFFFFD54F.toInt(), 0xFF90CAF9.toInt(), 0xFFA5D6A7.toInt(), 0xFFF48FB1.toInt()).none {
                        it ==
                            ttsHighlightColor
                    }
                } else {
                    ttsHighlightColor == colorValue
                }
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (colorValue == Int.MIN_VALUE) {
                            showHighlightBgColorPicker = true
                        } else {
                            viewModel.preferences.novelTtsHighlightColor.set(colorValue)
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        SettingsChipRow(TDMR.strings.pref_novel_font_color) {
            listOf(
                0xFF111111.toInt() to "Dark",
                0xFFFFFFFF.toInt() to "White",
                0xFF1E3A8A.toInt() to "Navy",
                0xFF7F1D1D.toInt() to "Maroon",
                Int.MIN_VALUE to "Custom",
            ).forEach { (colorValue, label) ->
                val selected = if (colorValue == Int.MIN_VALUE) {
                    listOf(0xFF111111.toInt(), 0xFFFFFFFF.toInt(), 0xFF1E3A8A.toInt(), 0xFF7F1D1D.toInt()).none {
                        it ==
                            ttsHighlightTextColor
                    }
                } else {
                    ttsHighlightTextColor == colorValue
                }
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (colorValue == Int.MIN_VALUE) {
                            showHighlightTextColorPicker = true
                        } else {
                            viewModel.preferences.novelTtsHighlightTextColor.set(colorValue)
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        CheckboxItem(
            label = "Keep highlighted paragraph in view",
            pref = viewModel.preferences.novelTtsKeepHighlightInView,
        )
    }

    CheckboxItem(
        label = "Auto-start TTS when opening controls panel",
        pref = viewModel.preferences.novelTtsAutoStartOnPanelOpen,
    )

    CheckboxItem(
        label = "Keep TTS running in background",
        pref = viewModel.preferences.novelTtsBackgroundPlayback,
    )
}

/**
 * A simple RGB color picker dialog with sliders.
 */
@Composable
private fun ColorPickerDialog(
    title: String,
    initialColor: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var red by remember { mutableIntStateOf((initialColor shr 16) and 0xFF) }
    var green by remember { mutableIntStateOf((initialColor shr 8) and 0xFF) }
    var blue by remember { mutableIntStateOf(initialColor and 0xFF) }
    var hexInput by remember { mutableStateOf(String.format("%06X", initialColor and 0xFFFFFF)) }

    val currentColor = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                // Color preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(currentColor))
                        .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Hex input
                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { input ->
                        val sanitized = input.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                        hexInput = sanitized
                        if (sanitized.length == 6) {
                            try {
                                val parsed = sanitized.toLong(16).toInt()
                                red = (parsed shr 16) and 0xFF
                                green = (parsed shr 8) and 0xFF
                                blue = parsed and 0xFF
                            } catch (_: Exception) {}
                        }
                    },
                    label = { Text("Hex Color") },
                    prefix = { Text("#") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Red slider
                Text("Red: $red", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = red.toFloat(),
                    onValueChange = {
                        val newRed = it.toInt()
                        red = newRed
                        hexInput =
                            String.format(
                                "%06X",
                                ((0xFF shl 24) or (newRed shl 16) or (green shl 8) or blue) and 0xFFFFFF,
                            )
                    },
                    valueRange = 0f..255f,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Green slider
                Text("Green: $green", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = green.toFloat(),
                    onValueChange = {
                        val newGreen = it.toInt()
                        green = newGreen
                        hexInput =
                            String.format(
                                "%06X",
                                ((0xFF shl 24) or (red shl 16) or (newGreen shl 8) or blue) and 0xFFFFFF,
                            )
                    },
                    valueRange = 0f..255f,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Blue slider
                Text("Blue: $blue", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = blue.toFloat(),
                    onValueChange = {
                        val newBlue = it.toInt()
                        blue = newBlue
                        hexInput =
                            String.format(
                                "%06X",
                                ((0xFF shl 24) or (red shl 16) or (green shl 8) or newBlue) and 0xFFFFFF,
                            )
                    },
                    valueRange = 0f..255f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(currentColor) }) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}
