package eu.kanade.tachiyomi.ui.download

import android.view.LayoutInflater
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.NestedMenuItem
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.translation.TranslationService
import eu.kanade.tachiyomi.databinding.DownloadListBinding
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Sort
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.DeleteSweep
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import kotlin.math.roundToInt

private enum class DownloadQueueFilter {
    All,
    Active,
    Errors,
}

class DownloadQueueScreen(private val initialTab: Int = 0) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val viewModel = metroViewModel<DownloadQueueViewModel>()
        val mangaList by viewModel.state.collectAsStateWithLifecycle()
        val novelList by viewModel.novelState.collectAsStateWithLifecycle()
        val pausedGroups by viewModel.pausedNovelMangaIds.collectAsStateWithLifecycle()
        val titleMaxLines by viewModel.titleMaxLines.collectAsStateWithLifecycle()

        val context = LocalContext.current
        val translationService = remember { context.appGraph.translationService }
        val translationProgress by translationService.progressState.collectAsStateWithLifecycle()
        val translationPaused by translationService.isPaused.collectAsStateWithLifecycle()
        val translationQueue by translationService.queueState.collectAsStateWithLifecycle()
        val currentTranslatingChapterId by translationService.currentTranslatingChapterId.collectAsStateWithLifecycle()

        var selectedTab by remember { mutableStateOf(initialTab.coerceIn(0, 2)) }
        var filterMode by remember { mutableStateOf(DownloadQueueFilter.All) }
        val canReorder = filterMode == DownloadQueueFilter.All

        val filteredMangaList by remember(mangaList, filterMode) {
            derivedStateOf {
                if (filterMode == DownloadQueueFilter.All) return@derivedStateOf mangaList

                mangaList.mapNotNull { header ->
                    val filteredDownloads = header.subItems
                        .map { it.download }
                        .filter {
                            when (filterMode) {
                                DownloadQueueFilter.Active ->
                                    it.status == Download.State.DOWNLOADING ||
                                        it.status == Download.State.QUEUE
                                DownloadQueueFilter.Errors -> it.status == Download.State.ERROR
                                DownloadQueueFilter.All -> true
                            }
                        }

                    if (filteredDownloads.isEmpty()) return@mapNotNull null

                    DownloadHeaderItem(
                        id = header.id,
                        name = header.name,
                        size = filteredDownloads.size,
                    ).apply {
                        addSubItems(0, filteredDownloads.map { DownloadItem(it, this) })
                    }
                }
            }
        }

        val filteredNovelList by remember(novelList, filterMode) {
            derivedStateOf {
                when (filterMode) {
                    DownloadQueueFilter.All -> novelList
                    DownloadQueueFilter.Active -> novelList.filter {
                        it.isActive ||
                            it.subItems.any { d -> d.status == Download.State.QUEUE }
                    }
                    DownloadQueueFilter.Errors -> novelList.filter { it.hasError }
                }
            }
        }

        val mangaCount by remember {
            derivedStateOf { mangaList.sumOf { it.subItems.size } }
        }
        val novelCount by remember {
            derivedStateOf { novelList.sumOf { it.totalChapters } }
        }

        val tabs = listOf(
            "${stringResource(TDMR.strings.label_novels)} ($novelCount)",
            "${stringResource(TDMR.strings.label_manga)} ($mangaCount)",
            "${stringResource(TDMR.strings.label_translations)} (${translationQueue.size})",
        )

        val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
        var fabExpanded by remember { mutableStateOf(true) }
        val nestedScrollConnection = remember {
            // All this lines just for fab state :/
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    fabExpanded = available.y >= 0
                    return scrollBehavior.nestedScrollConnection.onPreScroll(available, source)
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    return scrollBehavior.nestedScrollConnection.onPostScroll(consumed, available, source)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    return scrollBehavior.nestedScrollConnection.onPreFling(available)
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    return scrollBehavior.nestedScrollConnection.onPostFling(consumed, available)
                }
            }
        }

        Scaffold(
            topBar = {
                AppBar(
                    titleContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(MR.strings.label_download_queue),
                                maxLines = 1,
                                modifier = Modifier.weight(1f, false),
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigateUp = navigator::pop,
                    actions = {
                        if (selectedTab == 2) {
                            val translationActions = buildList {
                                if (translationProgress.isRunning && !translationProgress.isCancelling) {
                                    add(
                                        AppBar.Action(
                                            title = stringResource(
                                                if (translationPaused) {
                                                    MR.strings.pref_translation_resume
                                                } else {
                                                    MR.strings.pref_translation_pause
                                                },
                                            ),
                                            icon = if (translationPaused) {
                                                MaterialSymbols.RoundedFilled.PlayArrow
                                            } else {
                                                MaterialSymbols.RoundedFilled.Pause
                                            },
                                            onClick = {
                                                if (translationPaused) {
                                                    translationService.resume()
                                                } else {
                                                    translationService.pause()
                                                }
                                            },
                                        ),
                                    )
                                    add(
                                        AppBar.Action(
                                            title = stringResource(MR.strings.pref_translation_cancel),
                                            icon = Icons.Filled.Stop,
                                            onClick = { translationService.cancel() },
                                        ),
                                    )
                                }
                                if (translationQueue.isNotEmpty()) {
                                    add(
                                        AppBar.Action(
                                            title = stringResource(MR.strings.pref_translation_clear_queue),
                                            icon = MaterialSymbols.Rounded.DeleteSweep,
                                            onClick = { translationService.clearQueue() },
                                        ),
                                    )
                                }
                            }
                            AppBarActions(translationActions.toList())
                        } else if ((selectedTab == 1 && filteredMangaList.isNotEmpty()) ||
                            (selectedTab == 0 && filteredNovelList.isNotEmpty())
                        ) {
                            var sortExpanded by remember { mutableStateOf(false) }
                            var filterExpanded by remember { mutableStateOf(false) }
                            val onDismissRequest = { sortExpanded = false }

                            DropdownMenu(
                                expanded = filterExpanded,
                                onDismissRequest = { filterExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(MR.strings.all)) },
                                    onClick = {
                                        filterMode = DownloadQueueFilter.All
                                        filterExpanded = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(MR.strings.ext_downloading)) },
                                    onClick = {
                                        filterMode = DownloadQueueFilter.Active
                                        filterExpanded = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(MR.strings.channel_errors)) },
                                    onClick = {
                                        filterMode = DownloadQueueFilter.Errors
                                        filterExpanded = false
                                    },
                                )
                            }

                            DropdownMenu(
                                expanded = sortExpanded && canReorder,
                                onDismissRequest = onDismissRequest,
                            ) {
                                if (selectedTab == 0) {
                                    // Novel queue sorts (series-level)
                                    DropdownMenuItem(
                                        text = {
                                            Text(text = stringResource(TDMR.strings.action_order_by_progress))
                                        },
                                        onClick = {
                                            val order = novelList
                                                .sortedByDescending { it.overallProgress }
                                                .map { it.mangaId }
                                            viewModel.reorderNovelQueueByGroupOrder(order)
                                            onDismissRequest()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(text = stringResource(TDMR.strings.action_order_by_total_chapters))
                                        },
                                        onClick = {
                                            val order = novelList
                                                .sortedByDescending { it.totalChapters }
                                                .map { it.mangaId }
                                            viewModel.reorderNovelQueueByGroupOrder(order)
                                            onDismissRequest()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(text = stringResource(TDMR.strings.action_order_by_extension))
                                        },
                                        onClick = {
                                            val order = novelList
                                                .sortedWith(
                                                    compareBy<NovelDownloadItem>(
                                                        { it.sourceName.lowercase() },
                                                        { it.mangaTitle.lowercase() },
                                                    ),
                                                )
                                                .map { it.mangaId }
                                            viewModel.reorderNovelQueueByGroupOrder(order)
                                            onDismissRequest()
                                        },
                                    )
                                } else {
                                    NestedMenuItem(
                                        text = {
                                            Text(text = stringResource(MR.strings.action_order_by_upload_date))
                                        },
                                        children = { closeMenu ->
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_newest)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.chapterDateUpload },
                                                        true,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_oldest)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.chapterDateUpload },
                                                        false,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                        },
                                    )
                                    NestedMenuItem(
                                        text = {
                                            Text(text = stringResource(MR.strings.action_order_by_chapter_number))
                                        },
                                        children = { closeMenu ->
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_asc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.chapterNumber },
                                                        false,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_desc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.chapterNumber },
                                                        true,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                        },
                                    )

                                    NestedMenuItem(
                                        text = {
                                            Text(text = stringResource(TDMR.strings.action_order_by_progress))
                                        },
                                        children = { closeMenu ->
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_desc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.progress },
                                                        true,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_asc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.progress },
                                                        false,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                        },
                                    )

                                    NestedMenuItem(
                                        text = {
                                            Text(text = stringResource(TDMR.strings.action_order_by_extension))
                                        },
                                        children = { closeMenu ->
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_asc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.source.name.lowercase() },
                                                        false,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(text = stringResource(MR.strings.action_desc)) },
                                                onClick = {
                                                    viewModel.reorderQueue(
                                                        { it.download.source.name.lowercase() },
                                                        true,
                                                    )
                                                    closeMenu()
                                                },
                                            )
                                        },
                                    )
                                }
                            }

                            AppBarActions(
                                listOf(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_filter),
                                        icon = MaterialSymbols.Rounded.FilterList,
                                        onClick = { filterExpanded = true },
                                    ),
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_sort),
                                        icon = MaterialSymbols.AutoMirroredRounded.Sort,
                                        onClick = { if (canReorder) sortExpanded = true },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_cancel_all),
                                        onClick = { viewModel.clearQueue() },
                                    ),
                                ),
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            floatingActionButton = {
                val isRunning by viewModel.isDownloaderRunning.collectAsStateWithLifecycle()
                SmallExtendedFloatingActionButton(
                    text = {
                        val id = if (isRunning) {
                            MR.strings.action_pause
                        } else {
                            MR.strings.action_resume
                        }
                        Text(text = stringResource(id))
                    },
                    icon = {
                        val icon = if (isRunning) {
                            MaterialSymbols.RoundedFilled.Pause
                        } else {
                            MaterialSymbols.RoundedFilled.PlayArrow
                        }
                        Icon(imageVector = icon, contentDescription = null)
                    },
                    onClick = {
                        if (isRunning) {
                            viewModel.pauseDownloads()
                        } else {
                            viewModel.startDownloads()
                        }
                    },
                    expanded = fabExpanded,
                    modifier = Modifier.animateFloatingActionButton(
                        visible = (selectedTab == 1 && mangaList.isNotEmpty()) ||
                            (selectedTab == 0 && novelList.isNotEmpty()),
                        alignment = Alignment.BottomEnd,
                    ),
                )
            },
        ) { contentPadding ->
            Column(modifier = Modifier.padding(top = contentPadding.calculateTopPadding())) {
                TabRow(selectedTabIndex = selectedTab) {
                    tabs.forEachIndexed { index, titleRes ->
                        Tab(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            text = { Text(titleRes) },
                        )
                    }
                }

                if ((selectedTab == 1 && filteredMangaList.isEmpty()) ||
                    (selectedTab == 0 && filteredNovelList.isEmpty()) ||
                    (selectedTab == 2 && translationQueue.isEmpty() && !translationProgress.isRunning)
                ) {
                    EmptyScreen(
                        stringRes = if (selectedTab == 2) {
                            MR.strings.pref_translation_status_idle
                        } else {
                            MR.strings.information_no_downloads
                        },
                    )
                } else {
                    val density = LocalDensity.current
                    val layoutDirection = LocalLayoutDirection.current
                    val left = with(density) {
                        contentPadding.calculateLeftPadding(layoutDirection).toPx().roundToInt()
                    }
                    val right = with(density) {
                        contentPadding.calculateRightPadding(layoutDirection).toPx().roundToInt()
                    }
                    val bottom = with(density) { contentPadding.calculateBottomPadding().toPx().roundToInt() }

                    Box(modifier = Modifier.nestedScroll(nestedScrollConnection)) {
                        if (selectedTab == 2) {
                            TranslationQueueContent(
                                progress = translationProgress,
                                isPaused = translationPaused,
                                queueItems = translationQueue,
                                currentTranslatingChapterId = currentTranslatingChapterId,
                                onMoveMangaToTop = translationService::moveMangaToFront,
                                onRemoveAllForManga = translationService::dequeueAllForManga,
                                onRemoveTask = translationService::dequeue,
                            )
                        } else if (selectedTab == 1) {
                            AndroidView(
                                modifier = Modifier.fillMaxWidth(),
                                factory = { context ->
                                    viewModel.controllerBinding =
                                        DownloadListBinding.inflate(LayoutInflater.from(context))
                                    viewModel.adapter = DownloadAdapter(viewModel.listener)
                                    viewModel.controllerBinding.root.adapter = viewModel.adapter
                                    viewModel.adapter?.isHandleDragEnabled = canReorder
                                    viewModel.controllerBinding.root.layoutManager =
                                        LinearLayoutManager(context)

                                    ViewCompat.setNestedScrollingEnabled(
                                        viewModel.controllerBinding.root,
                                        true,
                                    )

                                    scope.launch(Dispatchers.Main) {
                                        viewModel.getDownloadStatusFlow()
                                            .collect(viewModel::onStatusChange)
                                    }
                                    scope.launch(Dispatchers.Main) {
                                        viewModel.getDownloadProgressFlow()
                                            .collect(viewModel::onUpdateDownloadedPages)
                                    }

                                    viewModel.controllerBinding.root
                                },
                                update = {
                                    viewModel.controllerBinding.root
                                        .updatePadding(
                                            left = left,
                                            top = 0,
                                            right = right,
                                            bottom = bottom,
                                        )

                                    viewModel.adapter?.isHandleDragEnabled = canReorder
                                    viewModel.adapter?.updateDataSet(filteredMangaList)
                                },
                            )
                        } else {
                            androidx.compose.foundation.lazy.LazyColumn(
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    top = 8.dp,
                                    bottom = 80.dp,
                                    start = 16.dp,
                                    end = 16.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(
                                    items = filteredNovelList,
                                    key = { it.mangaId },
                                ) { item ->
                                    NovelDownloadCard(
                                        item = item,
                                        titleMaxLines = titleMaxLines,
                                        isPaused = item.mangaId in pausedGroups,
                                        onPauseResume = {
                                            if (item.mangaId in pausedGroups) {
                                                viewModel.resumeNovelGroup(item.mangaId)
                                            } else {
                                                viewModel.pauseNovelGroup(item.mangaId)
                                            }
                                        },
                                        onCancel = { viewModel.cancel(item.subItems) },
                                        onMoveToTop = {
                                            viewModel.reorder(
                                                item.subItems + (
                                                    novelList.flatMap {
                                                        it.subItems
                                                    } - item.subItems.toSet()
                                                    ),
                                            )
                                        },
                                        onMoveToBottom = {
                                            viewModel.reorder(
                                                (
                                                    novelList.flatMap {
                                                        it.subItems
                                                    } - item.subItems.toSet()
                                                    ) + item.subItems,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NovelDownloadCard(
    item: NovelDownloadItem,
    titleMaxLines: Int,
    isPaused: Boolean,
    onPauseResume: () -> Unit,
    onCancel: () -> Unit,
    onMoveToTop: () -> Unit,
    onMoveToBottom: () -> Unit,
) {
    val context = LocalContext.current
    val errorLabel = stringResource(MR.strings.download_notifier_title_error)
    var showMenu by remember { mutableStateOf(false) }
    var errorsExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (item.isActive) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.sourceName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = item.mangaTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${item.downloadedChapters}/${item.totalChapters} chapters",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.MoreVert,
                            contentDescription = "More options",
                        )
                    }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (isPaused) MR.strings.action_resume else MR.strings.action_pause,
                                    ),
                                )
                            },
                            onClick = {
                                onPauseResume()
                                showMenu = false
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isPaused) {
                                        MaterialSymbols.RoundedFilled.PlayArrow
                                    } else {
                                        MaterialSymbols.RoundedFilled.Pause
                                    },
                                    contentDescription = null,
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(TDMR.strings.novel_downloads_move_top)) },
                            onClick = {
                                onMoveToTop()
                                showMenu = false
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowUp,
                                    contentDescription = null,
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(TDMR.strings.novel_downloads_move_bottom)) },
                            onClick = {
                                onMoveToBottom()
                                showMenu = false
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_cancel)) },
                            onClick = {
                                onCancel()
                                showMenu = false
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Close,
                                    contentDescription = null,
                                )
                            },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Progress bar
            LinearProgressIndicator(
                progress = { item.overallProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(MaterialTheme.shapes.small),
                color = when {
                    item.hasError -> MaterialTheme.colorScheme.error
                    item.isActive -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.secondary
                },
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Status row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isPaused) stringResource(MR.strings.paused) else item.statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        item.hasError -> MaterialTheme.colorScheme.error
                        isPaused -> MaterialTheme.colorScheme.onSurfaceVariant
                        item.isActive -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                val currentDownload = item.currentDownload
                if (currentDownload != null) {
                    Text(
                        text = if (currentDownload.chapterName.isBlank()) {
                            context.chapterTitleOrNumber(currentDownload.chapterName, currentDownload.chapterNumber)
                        } else {
                            "Chapter: ${currentDownload.chapterName}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp),
                    )
                }

                Text(
                    text = "${(item.overallProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (item.hasError) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            TDMR.strings.novel_downloads_failed_chapters,
                            item.erroredDownloads.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    IconButton(
                        onClick = { context.copyToClipboard(errorLabel, item.fullErrorReport(context)) },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.ContentCopy,
                            contentDescription = stringResource(TDMR.strings.novel_downloads_copy_error),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                val collapsedLimit = 2
                val visibleErrors = if (errorsExpanded) {
                    item.errorDetails(context)
                } else {
                    item.errorDetails(context).take(collapsedLimit)
                }
                visibleErrors.forEach { (chapter, reason) ->
                    Text(
                        text = "$chapter: $reason",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val hiddenCount = item.errorDetails(context).size - collapsedLimit
                if (hiddenCount > 0) {
                    Text(
                        text = if (errorsExpanded) {
                            stringResource(TDMR.strings.novel_downloads_show_less)
                        } else {
                            stringResource(TDMR.strings.novel_downloads_more_errors, hiddenCount)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { errorsExpanded = !errorsExpanded }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}
