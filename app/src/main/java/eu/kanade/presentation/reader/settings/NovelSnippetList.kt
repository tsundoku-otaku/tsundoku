package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

internal data class ManagedEntry(
    val id: String,
    val title: String,
    val detail: String?,
    val enabled: Boolean,
    val categoryId: String?,
)

internal class CategorizedSectionActions(
    val onAddEntry: (categoryId: String?) -> Unit,
    val onEditEntry: (id: String) -> Unit,
    val onDeleteEntry: (id: String) -> Unit,
    val onToggleEntry: (id: String) -> Unit,
    val onMoveEntry: (id: String, delta: Int) -> Unit,
    val onMoveEntryToEdge: (id: String, toTop: Boolean) -> Unit,
    val onMoveCategoryToEdge: (id: String, toTop: Boolean) -> Unit,
    val onSortEnabledFirst: () -> Unit,
    val onAddCategory: (name: String) -> Unit,
    val onRenameCategory: (id: String, name: String) -> Unit,
    val onDeleteCategory: (id: String) -> Unit,
    val onToggleCategory: (id: String) -> Unit,
)

private val collapsedSections = mutableStateMapOf<String, Boolean>()
private val expandedCategoryIds = mutableStateMapOf<String, Boolean>()

@Composable
internal fun CategorizedSection(
    stateKey: String,
    title: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    entries: List<ManagedEntry>,
    categories: List<SnippetCategory>,
    emptyText: String,
    addContentDescription: String,
    deleteConfirmText: String,
    loadFailed: Boolean,
    actions: CategorizedSectionActions,
) {
    val collapsed = collapsedSections[stateKey] == true
    var pendingDeleteEntry by remember { mutableStateOf<String?>(null) }
    var pendingDeleteCategory by remember { mutableStateOf<String?>(null) }
    var showNewCategory by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var renamingCategory by remember { mutableStateOf<SnippetCategory?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth().padding(
            horizontal = MaterialTheme.padding.medium,
            vertical = MaterialTheme.padding.small,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable { collapsedSections[stateKey] = !collapsed }
                    .padding(vertical = MaterialTheme.padding.small),
            ) {
                Icon(
                    imageVector = if (collapsed) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp,
                    contentDescription = null,
                    modifier = Modifier.padding(end = MaterialTheme.padding.small),
                )
                Text(
                    text = if (collapsed && entries.isNotEmpty()) "$title (${entries.size})" else title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                modifier = Modifier.semantics { contentDescription = title },
            )
            if (!loadFailed && !collapsed) {
                Column {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = stringResource(MR.strings.action_menu_overflow_description),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(addContentDescription) },
                            onClick = {
                                menuOpen = false
                                actions.onAddEntry(null)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(TDMR.strings.novel_new_category)) },
                            onClick = {
                                menuOpen = false
                                showNewCategory = true
                            },
                        )
                        if (entries.size > 1) {
                            DropdownMenuItem(
                                text = { Text(stringResource(TDMR.strings.novel_snippets_enabled_first)) },
                                onClick = {
                                    menuOpen = false
                                    actions.onSortEnabledFirst()
                                },
                            )
                        }
                    }
                }
            }
        }

        if (collapsed) return@Column
        if (loadFailed) {
            Text(
                text = stringResource(TDMR.strings.novel_snippets_load_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
            )
        } else {
            val byCategory = entries.groupBy { it.categoryId }
            categories.forEach { category ->
                val children = byCategory[category.id].orEmpty()
                val expanded = expandedCategoryIds[category.id] == true
                CategoryRow(
                    category = category,
                    canMoveUp = categories.first().id != category.id,
                    canMoveDown = categories.last().id != category.id,
                    onMoveToEdge = { toTop -> actions.onMoveCategoryToEdge(category.id, toTop) },
                    enabledCount = children.count { it.enabled && categoryGatedOff(it.categoryId, categories) == null },
                    totalCount = children.size,
                    expanded = expanded,
                    onToggleExpanded = { expandedCategoryIds[category.id] = !expanded },
                    onToggleEnabled = { actions.onToggleCategory(category.id) },
                    onAddEntry = {
                        expandedCategoryIds[category.id] = true
                        actions.onAddEntry(category.id)
                    },
                    onRename = { renamingCategory = category },
                    onDelete = { pendingDeleteCategory = category.id },
                )
                if (expanded) {
                    children.forEach { entry ->
                        EntryRow(
                            entry = entry,
                            gatedBy = categoryGatedOff(entry.categoryId, categories)?.name,
                            indented = true,
                            canMoveUp = children.first().id != entry.id,
                            canMoveDown = children.last().id != entry.id,
                            actions = actions,
                            onDelete = { pendingDeleteEntry = entry.id },
                        )
                    }
                }
            }
            val uncategorized = entries.filter { e -> categories.none { it.id == e.categoryId } }
            uncategorized.forEach { entry ->
                EntryRow(
                    entry = entry,
                    gatedBy = null,
                    indented = false,
                    canMoveUp = uncategorized.first().id != entry.id,
                    canMoveDown = uncategorized.last().id != entry.id,
                    actions = actions,
                    onDelete = { pendingDeleteEntry = entry.id },
                )
            }
            if (entries.isEmpty() && categories.isEmpty()) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
                )
            }
        }
    }

    // Dialogs write the whole list, so none may stay open over a list that can't be read
    LaunchedEffect(loadFailed) {
        if (loadFailed) {
            showNewCategory = false
            renamingCategory = null
            pendingDeleteEntry = null
            pendingDeleteCategory = null
        }
    }

    if (showNewCategory && !loadFailed) {
        CategoryNameDialog(
            title = stringResource(TDMR.strings.novel_new_category),
            initialName = "",
            categories = categories,
            exceptId = null,
            onDismiss = { showNewCategory = false },
            onConfirm = {
                actions.onAddCategory(it)
                showNewCategory = false
            },
        )
    }

    renamingCategory?.takeUnless { loadFailed }?.let { category ->
        CategoryNameDialog(
            title = stringResource(TDMR.strings.novel_rename_category),
            initialName = category.name,
            categories = categories,
            exceptId = category.id,
            onDismiss = { renamingCategory = null },
            onConfirm = {
                actions.onRenameCategory(category.id, it)
                renamingCategory = null
            },
        )
    }

    pendingDeleteEntry?.takeUnless { loadFailed }?.let { id ->
        ConfirmDeleteDialog(
            text = deleteConfirmText,
            onDismiss = { pendingDeleteEntry = null },
            onConfirm = {
                actions.onDeleteEntry(id)
                pendingDeleteEntry = null
            },
        )
    }

    pendingDeleteCategory?.takeUnless { loadFailed }?.let { id ->
        ConfirmDeleteDialog(
            text = stringResource(TDMR.strings.novel_delete_category_confirm),
            onDismiss = { pendingDeleteCategory = null },
            onConfirm = {
                actions.onDeleteCategory(id)
                pendingDeleteCategory = null
            },
        )
    }
}

@Composable
private fun ConfirmDeleteDialog(text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.action_delete)) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(MR.strings.action_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_cancel)) }
        },
    )
}

@Composable
private fun CategoryRow(
    category: SnippetCategory,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveToEdge: (toTop: Boolean) -> Unit,
    enabledCount: Int,
    totalCount: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleEnabled: () -> Unit,
    onAddEntry: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(start = MaterialTheme.padding.small, end = MaterialTheme.padding.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TriStateCheckbox(
                state = when {
                    totalCount == 0 -> ToggleableState.Off
                    enabledCount == 0 -> ToggleableState.Off
                    enabledCount == totalCount -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                },
                onClick = onToggleEnabled,
                // Nothing to switch until the category holds an item
                enabled = totalCount > 0,
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.padding(end = MaterialTheme.padding.extraSmall),
            )
            Column(modifier = Modifier.weight(1f).padding(vertical = MaterialTheme.padding.small)) {
                Text(
                    text = category.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (enabledCount > 0 || totalCount == 0) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    },
                )
                Text(
                    text = stringResource(TDMR.strings.novel_category_counts, enabledCount, totalCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
            Column {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Outlined.MoreVert,
                        contentDescription = stringResource(MR.strings.action_menu_overflow_description),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(TDMR.strings.novel_category_add_item)) },
                        onClick = {
                            menuOpen = false
                            onAddEntry()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(TDMR.strings.novel_rename_category)) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_move_to_top)) },
                        enabled = canMoveUp,
                        onClick = {
                            menuOpen = false
                            onMoveToEdge(true)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_move_to_bottom)) },
                        enabled = canMoveDown,
                        onClick = {
                            menuOpen = false
                            onMoveToEdge(false)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_delete)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: ManagedEntry,
    gatedBy: String?,
    indented: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    actions: CategorizedSectionActions,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val active = entry.enabled && gatedBy == null
    val textAlpha = if (active) 1f else 0.5f
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indented) 20.dp else 0.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { actions.onToggleEntry(entry.id) }
                .padding(start = 12.dp, end = MaterialTheme.padding.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
                )
                val detail = if (gatedBy != null) {
                    stringResource(TDMR.strings.novel_category_off_via, gatedBy)
                } else {
                    entry.detail
                }
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f * textAlpha),
                    )
                }
            }
            IconButton(onClick = { actions.onEditEntry(entry.id) }) {
                Icon(Icons.Outlined.Edit, contentDescription = stringResource(MR.strings.action_edit))
            }
            Column {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Outlined.MoreVert,
                        contentDescription = stringResource(MR.strings.action_menu_overflow_description),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_move_to_top)) },
                        enabled = canMoveUp,
                        onClick = {
                            menuOpen = false
                            actions.onMoveEntryToEdge(entry.id, true)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(TDMR.strings.novel_snippet_move_up)) },
                        enabled = canMoveUp,
                        onClick = {
                            menuOpen = false
                            actions.onMoveEntry(entry.id, -1)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(TDMR.strings.novel_snippet_move_down)) },
                        enabled = canMoveDown,
                        onClick = {
                            menuOpen = false
                            actions.onMoveEntry(entry.id, 1)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_move_to_bottom)) },
                        enabled = canMoveDown,
                        onClick = {
                            menuOpen = false
                            actions.onMoveEntryToEdge(entry.id, false)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_delete)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun CategoryNameDialog(
    title: String,
    initialName: String,
    categories: List<SnippetCategory>,
    exceptId: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    val taken = categories.hasName(name.trim(), exceptId)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(TDMR.strings.novel_category_name)) },
                singleLine = true,
                isError = taken,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !taken, onClick = { onConfirm(name.trim()) }) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategoryPicker(
    categories: List<SnippetCategory>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onCreate: (String) -> SnippetCategory,
) {
    var expanded by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val selectedName = categories.firstOrNull { it.id == selectedId }?.name ?: stringResource(MR.strings.none)

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.padding(top = MaterialTheme.padding.small),
    ) {
        OutlinedTextField(
            value = selectedName,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(TDMR.strings.novel_category_picker_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.none)) },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            categories.forEach { category ->
                DropdownMenuItem(
                    text = { Text(category.name) },
                    onClick = {
                        onSelect(category.id)
                        expanded = false
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(TDMR.strings.novel_category_new_option)) },
                onClick = {
                    expanded = false
                    creating = true
                },
            )
        }
    }

    if (creating) {
        CategoryNameDialog(
            title = stringResource(TDMR.strings.novel_new_category),
            initialName = "",
            categories = categories,
            exceptId = null,
            onDismiss = { creating = false },
            onConfirm = {
                onSelect(onCreate(it).id)
                creating = false
            },
        )
    }
}
