package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourcePinGroupsDialog
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.TravelExplore
import tachiyomi.domain.source.model.Pin
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun Screen.sourcesTab(): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = metroViewModel<SourcesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    return TabContent(
        titleRes = TDMR.strings.label_manga_sources,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = MaterialSymbols.Rounded.TravelExplore,
                onClick = { navigator.push(GlobalSearchScreen()) },
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = MaterialSymbols.Rounded.FilterList,
                onClick = { navigator.push(SourcesFilterScreen(isNovel = false)) },
            ),
        ),
        content = { contentPadding, snackbarHostState ->
            SourcesScreen(
                state = state,
                contentPadding = contentPadding,
                onClickItem = { source, listing ->
                    navigator.push(BrowseSourceScreen(source.id, listing.query))
                },
                onClickPin = viewModel::togglePin,
                onLongClickItem = viewModel::showSourceDialog,
                onLongClickPin = viewModel::showPinGroupsDialog,
                onRemoveFromGroup = viewModel::removeSourceFromGroup,
            )

            val currentDialog = state.dialog

            if (currentDialog != null) {
                when (currentDialog) {
                    is SourcesViewModel.Dialog.SourceOptions -> {
                        val source = currentDialog.source
                        SourceOptionsDialog(
                            source = source,
                            onClickPin = {
                                viewModel.togglePin(source)
                                viewModel.closeDialog()
                            },
                            onClickPinGroups = {
                                viewModel.showPinGroupsDialog(source)
                            },
                            onClickDisable = {
                                viewModel.toggleSource(source)
                                viewModel.closeDialog()
                            },
                            onDismiss = viewModel::closeDialog,
                        )
                    }
                    is SourcesViewModel.Dialog.PinGroups -> {
                        val source = currentDialog.source
                        SourcePinGroupsDialog(
                            source = source,
                            pinGroups = viewModel.getSourcePinGroups(source),
                            isPinned = Pin.Pinned in source.pin,
                            onTogglePin = { viewModel.togglePin(source) },
                            onConfirm = { selectedGroups ->
                                viewModel.setSourcePinGroups(source, selectedGroups)
                                viewModel.closeDialog()
                            },
                            onDeleteGroup = viewModel::deleteSourcePinGroup,
                            onDismiss = viewModel::closeDialog,
                        )
                    }
                }
            }

            val internalErrString = stringResource(MR.strings.internal_error)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        SourcesViewModel.Event.FailedFetchingSources -> {
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        }
                    }
                }
            }
        },
    )
}
