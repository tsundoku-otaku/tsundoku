package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.source.model.FilterPreset
import eu.kanade.presentation.components.AdaptiveSheet
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun FilterPresetsDialog(
    onDismissRequest: () -> Unit,
    presets: List<FilterPreset>,
    onLoadPreset: (Long) -> Unit,
    onDeletePreset: (Long) -> Unit,
    onSetDefaultPreset: (Long?) -> Unit,
    onSetFavoritePreset: (Long, Boolean) -> Unit,
    onMovePreset: (Long, Int) -> Unit,
) {
    val ordered = remember { presets.toMutableStateList() }
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromIndex = ordered.indexOfFirst { it.id == from.key }
        val toIndex = ordered.indexOfFirst { it.id == to.key }
        if (fromIndex < 0 || toIndex < 0) return@rememberReorderableLazyListState
        val item = ordered.removeAt(fromIndex)
        ordered.add(toIndex, item)
        onMovePreset(item.id, toIndex)
    }
    LaunchedEffect(presets, reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            ordered.clear()
            ordered.addAll(presets)
        }
    }

    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.padding(vertical = 16.dp),
        ) {
            item(key = "header") {
                Text(
                    text = stringResource(TDMR.strings.filter_presets_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }

            items(ordered, key = { it.id }) { preset ->
                ReorderableItem(reorderableState, preset.id) {
                    Surface {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onLoadPreset(preset.id) }
                                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DragHandle,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(12.dp)
                                    .draggableHandle(),
                            )
                            PresetLabel(preset, Modifier.weight(1f))
                            PresetActions(
                                preset = preset,
                                onSetDefault = { onSetDefaultPreset(preset.id.takeUnless { preset.isDefault }) },
                                onSetFavorite = { onSetFavoritePreset(preset.id, !preset.isFavorite) },
                                onDelete = { onDeletePreset(preset.id) },
                            )
                        }
                    }
                }
            }

            if (presets.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(TDMR.strings.filter_preset_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetLabel(preset: FilterPreset, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(
            text = preset.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (preset.isDefault) {
            Text(
                text = stringResource(TDMR.strings.filter_preset_default),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        preset.searchQuery?.let { query ->
            Text(
                text = stringResource(TDMR.strings.filter_preset_search_text, query),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PresetActions(
    preset: FilterPreset,
    onSetDefault: () -> Unit,
    onSetFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    Row {
        // The default only restores filters, so a preset with search text can't be it
        IconButton(
            onClick = onSetDefault,
            enabled = preset.isDefault || preset.searchQuery == null,
        ) {
            Icon(
                imageVector = Icons.Outlined.FilterList,
                contentDescription = stringResource(
                    if (preset.isDefault) {
                        TDMR.strings.filter_preset_remove_default
                    } else {
                        TDMR.strings.filter_preset_set_default
                    },
                ),
                tint = if (preset.isDefault) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalContentColor.current.copy(alpha = 0.38f)
                },
            )
        }
        IconButton(onClick = onSetFavorite) {
            Icon(
                imageVector = if (preset.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = stringResource(
                    if (preset.isFavorite) {
                        TDMR.strings.filter_preset_unfavorite
                    } else {
                        TDMR.strings.filter_preset_favorite
                    },
                ),
                tint = if (preset.isFavorite) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = stringResource(TDMR.strings.filter_preset_delete),
            )
        }
    }
}

@Composable
internal fun SavePresetDialog(
    hasSearchText: Boolean,
    findDuplicate: (name: String, setAsDefault: Boolean, includeSearchText: Boolean) -> FilterPreset?,
    onDismiss: () -> Unit,
    onSave: (name: String, setAsDefault: Boolean, includeSearchText: Boolean, favorite: Boolean) -> Unit,
) {
    var duplicate by remember { mutableStateOf<FilterPreset?>(null) }
    var presetName by remember { mutableStateOf("") }
    var favorite by remember { mutableStateOf(true) }
    var setAsDefault by remember { mutableStateOf(false) }
    var includeSearchText by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(TDMR.strings.filter_preset_save_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text(stringResource(TDMR.strings.filter_preset_name)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                )
                CheckboxRow(TDMR.strings.filter_preset_favorite, favorite) { favorite = it }
                CheckboxRow(TDMR.strings.filter_preset_set_default, setAsDefault) { setAsDefault = it }
                if (hasSearchText && !setAsDefault) {
                    CheckboxRow(TDMR.strings.filter_preset_include_search_text, includeSearchText) {
                        includeSearchText = it
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    duplicate = findDuplicate(presetName, setAsDefault, includeSearchText)
                    if (duplicate == null) onSave(presetName, setAsDefault, includeSearchText, favorite)
                },
                enabled = presetName.isNotBlank(),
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

    duplicate?.let { existing ->
        val sameName = existing.name.trim().equals(presetName.trim(), ignoreCase = true)
        AlertDialog(
            onDismissRequest = { duplicate = null },
            title = { Text(stringResource(TDMR.strings.filter_preset_duplicate_title)) },
            text = {
                Text(
                    stringResource(
                        if (sameName) {
                            TDMR.strings.filter_preset_duplicate_name
                        } else {
                            TDMR.strings.filter_preset_duplicate_filters
                        },
                        existing.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        duplicate = null
                        onSave(presetName, setAsDefault, includeSearchText, favorite)
                    },
                ) {
                    Text(stringResource(TDMR.strings.filter_preset_add_anyway))
                }
            },
            dismissButton = {
                TextButton(onClick = { duplicate = null }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun CheckboxRow(
    label: StringResource,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(text = stringResource(label), modifier = Modifier.padding(start = 8.dp))
    }
}
