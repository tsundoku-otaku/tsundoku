package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.util.fastAll
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.MarkReadConfirmationDialog
import eu.kanade.presentation.library.UpdateSelectedDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryPaging
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.library.components.MassImportDialog
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.NovelGlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.library.duplicate.DuplicateDetectionScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data object NovelsTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_library_enter)
            val libraryPreferences = remember { Injekt.get<tachiyomi.domain.library.service.LibraryPreferences>() }
            val isJoined by libraryPreferences.joinedLibrary.collectAsState()
            return TabOptions(
                index = 0u,
                title = if (isJoined) stringResource(MR.strings.label_library) else "Novels",
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current

        val libraryPreferences = remember { Injekt.get<tachiyomi.domain.library.service.LibraryPreferences>() }
        val isJoined by libraryPreferences.joinedLibrary.collectAsState()
        val libraryType = if (isJoined) LibraryViewModel.LibraryType.All else LibraryViewModel.LibraryType.Novel
        val viewModel = viewModel<LibraryViewModel>(
            factory = LibraryViewModel.Factory,
            extras = CreationExtras {
                set(LibraryViewModel.TYPE_KEY, libraryType)
            },
        )
        val settingsViewModel = viewModel<LibrarySettingsViewModel>(
            factory = LibrarySettingsViewModel.Factory,
            extras = CreationExtras {
                set(LibrarySettingsViewModel.TYPE_KEY, libraryType)
            },
        )
        val state by viewModel.state.collectAsState()

        if (viewModel.paginationEnabled) {
            LifecycleStartEffect(viewModel) {
                viewModel.setPagedActive(true)
                onStopOrDispose { viewModel.setPagedActive(false) }
            }
        }
        val titleMaxLines by settingsViewModel.libraryPreferences.titleMaxLines.changes().collectAsState(
            settingsViewModel.libraryPreferences.titleMaxLines.get(),
        )
        val showUrlInList by settingsViewModel.libraryPreferences.showUrlInList.changes().collectAsState(
            settingsViewModel.libraryPreferences.showUrlInList.get(),
        )

        val snackbarHostState = remember { SnackbarHostState() }

        // Local reload from database - doesn't fetch from sources
        val onLocalRefresh: () -> Unit = {
            viewModel.reloadLibraryFromDB()
            scope.launch {
                snackbarHostState.showSnackbar("Reloading library from database...")
            }
        }

        // Global update - fetches from sources
        val restrictToNovel = if (isJoined) null else true
        val onGlobalUpdate: (Category?) -> Boolean = { category ->
            val started = LibraryUpdateJob.startNow(context, category, restrictToNovel = restrictToNovel)
            scope.launch {
                val msgRes = when {
                    !started -> MR.strings.update_already_running
                    category != null -> MR.strings.updating_category
                    else -> MR.strings.updating_library
                }
                snackbarHostState.showSnackbar(context.stringResource(msgRes))
            }
            started
        }

        Scaffold(
            topBar = { scrollBehavior ->
                val title = state.getToolbarTitle(
                    defaultTitle = if (isJoined) stringResource(MR.strings.label_library) else "Novels",
                    defaultCategoryTitle = stringResource(MR.strings.label_default),
                    page = state.coercedActiveCategoryIndex,
                )
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    onClickUnselectAll = viewModel::clearSelection,
                    onClickSelectAll = viewModel::selectAll,
                    onClickInvertSelection = viewModel::invertSelection,
                    onClickFilter = viewModel::showSettingsDialog,
                    onClickRefresh = onLocalRefresh,
                    onClickGlobalUpdate = { onGlobalUpdate(null) },
                    onClickOpenRandomManga = {
                        scope.launch {
                            val randomItem = viewModel.getRandomLibraryItemForCurrentCategory()
                            if (randomItem != null) {
                                navigator.push(MangaScreen(randomItem.libraryManga.manga.id))
                            } else {
                                snackbarHostState.showSnackbar(
                                    context.stringResource(MR.strings.information_no_entries_found),
                                )
                            }
                        }
                    },
                    searchQuery = state.toolbarQuery,
                    onSearchQueryChange = viewModel::search,
                    onSearch = viewModel::commitSearch,
                    onSearchClear = viewModel::clearSearch,
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { !state.showCategoryTabs },
                    onClickMassImport = viewModel::openMassImportDialog,
                    onClickImportEpub = { navigator.push(ImportEpubScreen()) },
                    onClickFindDuplicates = { navigator.push(DuplicateDetectionScreen()) },
                    onClickCategoryActions = {
                        state.activeCategory?.let(viewModel::openCategoryActionsDialog)
                    },
                )
            },
            bottomBar = {
                LibraryBottomActionMenu(
                    visible = state.selectionMode,
                    isPinned = state.selectedManga.fastAll { it.isPinned },
                    onPinClicked = viewModel::togglePinSelection,
                    onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                    onMarkAsReadClicked = { viewModel.showMarkReadConfirmation(true) },
                    onMarkAsUnreadClicked = { viewModel.showMarkReadConfirmation(false) },
                    onDownloadClicked = viewModel::performDownloadAction
                        .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                    onDeleteClicked = viewModel::openDeleteMangaDialog,
                    onMigrateClicked = {
                        val selection = state.selection
                        viewModel.clearSelection()
                        navigator.push(MigrationConfigScreen(selection))
                    },
                    onCopyLinksClicked = {
                        val urls = viewModel.getSelectedMangaUrls()
                        if (urls.isNotEmpty()) {
                            context.copyToClipboard("Novel Links", urls.joinToString("\n"))
                        }
                        viewModel.clearSelection()
                    },
                    onUpdateClicked = viewModel::openUpdateSelectedDialog,
                    onTranslateClicked = {
                        viewModel.translateSelectedNovels()
                    },
                    onExportEpubClicked = viewModel::openExportEpubDialog,
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { contentPadding ->
            when {
                state.isLoading -> {
                    LoadingScreen(Modifier.padding(contentPadding))
                }
                state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters && state.isLibraryEmpty -> {
                    val handler = LocalUriHandler.current
                    EmptyScreen(
                        stringRes = MR.strings.information_empty_library,
                        modifier = Modifier.padding(contentPadding),
                        actions = listOf(
                            EmptyScreenAction(
                                stringRes = MR.strings.getting_started_guide,
                                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                                onClick = { handler.openUri(GETTING_STARTED_URL) },
                            ),
                        ),
                    )
                }
                else -> {
                    LibraryContent(
                        categories = state.displayedCategories,
                        searchQuery = state.searchQuery,
                        selection = state.selection,
                        contentPadding = contentPadding,
                        currentPage = state.coercedActiveCategoryIndex,
                        hasActiveFilters = state.hasActiveFilters,
                        isQueryRunning = state.isQueryRunning,
                        showPageTabs = state.showCategoryTabs || !state.searchQuery.isNullOrEmpty(),
                        onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onContinueReadingClicked = { it: LibraryManga ->
                            scope.launchIO {
                                val chapter = viewModel.getNextUnreadChapter(it.manga)
                                if (chapter != null) {
                                    context.startActivity(
                                        ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                                    )
                                } else {
                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                                }
                            }
                            Unit
                        }.takeIf { state.showMangaContinueButton },
                        onToggleSelection = viewModel::toggleSelection,
                        onToggleRangeSelection = { category, manga ->
                            viewModel.toggleRangeSelection(category, manga)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onRefresh = { onGlobalUpdate(state.activeCategory) },
                        onGlobalSearchClicked = {
                            navigator.push(NovelGlobalSearchScreen(viewModel.state.value.searchQuery ?: ""))
                        },
                        getItemCountForCategory = { state.getItemCountForCategory(it) },
                        getDisplayMode = { viewModel.getDisplayMode() },
                        getColumnsForOrientation = { viewModel.getColumnsForOrientation(it) },
                        getItemsForCategory = { state.getItemsForCategory(it) },
                        titleMaxLines = titleMaxLines,
                        showUrlInList = showUrlInList,
                        paging = if (viewModel.paginationEnabled) {
                            LibraryPaging(
                                items = viewModel::pagedItems,
                                wholeCategoryNotice = { state.pagedPlans[it.id]?.wholeCategoryNotice },
                                toItem = viewModel::pagedItem,
                                badgeVersion = state.pagedBadgeVersion,
                                buildingIndexes = state.pagedBuildingIndexes,
                                onLongClick = { category, manga, loaded ->
                                    viewModel.toggleRangeSelection(category, manga, loaded)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                            )
                        } else {
                            null
                        },
                    )
                }
            }
        }

        val onDismissRequest = viewModel::closeDialog
        when (val dialog = state.dialog) {
            is LibraryViewModel.Dialog.SettingsSheet -> run {
                LibrarySettingsDialog(
                    onDismissRequest = onDismissRequest,
                    viewModel = settingsViewModel,
                    category = state.activeCategory,
                )
            }
            is LibraryViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = {
                        viewModel.clearSelection()
                        navigator.push(CategoryScreen())
                    },
                    onConfirm = { include, exclude ->
                        viewModel.clearSelection()
                        viewModel.setMangaCategories(dialog.manga, include, exclude)
                    },
                )
            }
            is LibraryViewModel.Dialog.UpdateSelected -> {
                UpdateSelectedDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = { fetchChapters, fetchDetails, ignoreSkipRecentlyUpdated ->
                        viewModel.updateSelected(
                            dialog.manga,
                            fetchChapters,
                            fetchDetails,
                            ignoreSkipRecentlyUpdated,
                        )
                    },
                )
            }
            is LibraryViewModel.Dialog.DeleteManga -> {
                DeleteLibraryMangaDialog(
                    containsLocalManga = dialog.manga.any(Manga::isLocal),
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                            deleteManga,
                            deleteChapter,
                            clearChaptersFromDb,
                            deleteTranslations,
                            clearCovers,
                            clearDescriptions,
                            clearTags,
                        ->
                        viewModel.removeMangas(
                            dialog.manga,
                            deleteManga,
                            deleteChapter,
                            clearChaptersFromDb,
                            deleteTranslations,
                            clearCovers,
                            clearDescriptions,
                            clearTags,
                        )
                        viewModel.clearSelection()
                    },
                )
            }
            is LibraryViewModel.Dialog.CategoryAction -> {
                DeleteLibraryMangaDialog(
                    containsLocalManga = false,
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                            deleteManga,
                            deleteChapter,
                            clearChaptersFromDb,
                            deleteTranslations,
                            clearCovers,
                            clearDescriptions,
                            clearTags,
                        ->
                        viewModel.removeCategoryMangas(
                            categoryId = dialog.category.id,
                            deleteFromLibrary = deleteManga,
                            deleteChapters = deleteChapter,
                            clearChaptersFromDb = clearChaptersFromDb,
                            deleteTranslations = deleteTranslations,
                            clearCovers = clearCovers,
                            clearDescriptions = clearDescriptions,
                            clearTags = clearTags,
                        )
                    },
                )
            }
            is LibraryViewModel.Dialog.MarkReadConfirmation -> {
                MarkReadConfirmationDialog(
                    read = dialog.read,
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        viewModel.markReadSelection(dialog.read)
                    },
                )
            }
            is LibraryViewModel.Dialog.MassImport -> {
                MassImportDialog(
                    onDismissRequest = onDismissRequest,
                )
            }
            is LibraryViewModel.Dialog.ImportEpub -> {
                // EPUB import now uses full-screen navigation from the toolbar action.
                onDismissRequest()
            }
            is LibraryViewModel.Dialog.ExportEpub -> {
                eu.kanade.presentation.library.components.BatchExportEpubDialog(
                    mangaList = dialog.manga,
                    onDismissRequest = onDismissRequest,
                    onExport = { uri, options ->
                        viewModel.exportNovelsAsEpub(dialog.manga, uri, options)
                    },
                )
            }
            // DuplicateDetection now navigates to new screen, not a dialog
            is LibraryViewModel.Dialog.DuplicateDetection -> {
                // Navigation handled by toolbar click, dismiss dialog
                onDismissRequest()
            }
            null -> {}
        }

        BackHandler(enabled = state.selectionMode || state.toolbarQuery != null) {
            when {
                state.selectionMode -> viewModel.clearSelection()
                state.toolbarQuery != null -> viewModel.clearSearch()
            }
        }

        LaunchedEffect(state.selectionMode, state.dialog) {
            HomeScreen.showBottomNav(!state.selectionMode)
        }

        LaunchedEffect(state.isLoading) {
            if (!state.isLoading) {
                (context as? MainActivity)?.ready = true
            }
        }

        LaunchedEffect(Unit) {
            launch { queryEvent.receiveAsFlow().collect(viewModel::search) }
            launch { requestSettingsSheetEvent.receiveAsFlow().collectLatest { viewModel.showSettingsDialog() } }
        }
    }

    // For invoking search from other screen
    private val queryEvent = Channel<String>()
    suspend fun search(query: String) = queryEvent.send(query)

    // For opening settings sheet in LibraryController
    private val requestSettingsSheetEvent = Channel<Unit>()
    private suspend fun requestOpenSettingsSheet() = requestSettingsSheetEvent.send(Unit)
}
