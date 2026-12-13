package eu.kanade.tachiyomi.ui.browse.extension

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.jsplugin.model.JsPluginRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.RemoveExtensionStore
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.i18n.MR

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class NovelExtensionReposViewModel(
    private val jsPluginManager: JsPluginManager,
    private val getExtensionStores: GetExtensionStores,
    private val addExtensionStore: AddExtensionStore,
    private val removeExtensionStore: RemoveExtensionStore,
    private val updateExtensionStores: UpdateExtensionStores,
    private val extensionManager: ExtensionManager,
    private val sourcePreferences: SourcePreferences,
) : ViewModel() {

    val state: StateFlow<NovelRepoScreenState>
        field = MutableStateFlow<NovelRepoScreenState>(NovelRepoScreenState.Loading)

    private val _events: Channel<NovelRepoEvent> = Channel(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                jsPluginManager.repositories,
                getExtensionStores.subscribe(isNovel = true),
                sourcePreferences.disabledExtensionRepos.changes(),
            ) { jsRepos, kotlinRepos, disabledKotlinRepos ->
                NovelRepoScreenState.Success(
                    jsRepos = jsRepos.toList(),
                    kotlinRepos = kotlinRepos.toSet(),
                    disabledKotlinRepos = disabledKotlinRepos.toSet(),
                )
            }.collectLatest { newState ->
                state.update {
                    newState.copy(dialog = (it as? NovelRepoScreenState.Success)?.dialog)
                }
            }
        }
    }

    /**
     * Create a JS plugin repository
     */
    fun createJsRepo(name: String, url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            jsPluginManager.addRepository(name, url)
            dismissDialog()
        }
    }

    /**
     * Add a Kotlin extension store (mihon extension index).
     */
    fun createKotlinRepo(indexUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            addExtensionStore(indexUrl, isNovel = true).fold(
                onSuccess = {
                    extensionManager.findAvailableExtensions()
                    dismissDialog()
                },
                onFailure = { _events.send(NovelRepoEvent.InvalidUrl) },
            )
        }
    }

    fun deleteJsRepo(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            jsPluginManager.removeRepository(url)
            dismissDialog()
        }
    }

    fun deleteKotlinRepo(indexUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            removeExtensionStore(indexUrl)
            sourcePreferences.disabledExtensionRepos.set(
                sourcePreferences.disabledExtensionRepos.get() - indexUrl,
            )
            extensionManager.findAvailableExtensions()
            dismissDialog()
        }
    }

    fun setJsRepoEnabled(url: String, enabled: Boolean) {
        jsPluginManager.setRepositoryEnabled(url, enabled)
        viewModelScope.launch(Dispatchers.IO) { jsPluginManager.refreshAvailablePlugins() }
    }

    fun setKotlinRepoEnabled(indexUrl: String, enabled: Boolean) {
        sourcePreferences.disabledExtensionRepos.set(
            sourcePreferences.disabledExtensionRepos.get().let { disabledRepos ->
                if (enabled) disabledRepos - indexUrl else disabledRepos + indexUrl
            },
        )
        viewModelScope.launch(Dispatchers.IO) { extensionManager.findAvailableExtensions() }
    }

    fun refreshRepos() {
        viewModelScope.launch(Dispatchers.IO) {
            jsPluginManager.refreshAvailablePlugins(forceRefresh = true)
            updateExtensionStores()
        }
    }

    fun showDialog(dialog: NovelRepoDialog) {
        state.update {
            when (it) {
                NovelRepoScreenState.Loading -> it
                is NovelRepoScreenState.Success -> it.copy(dialog = dialog)
            }
        }
    }

    fun dismissDialog() {
        state.update {
            when (it) {
                NovelRepoScreenState.Loading -> it
                is NovelRepoScreenState.Success -> it.copy(dialog = null)
            }
        }
    }
}

sealed class NovelRepoEvent {
    sealed class LocalizedMessage(val stringRes: dev.icerock.moko.resources.StringResource) : NovelRepoEvent()
    data object InvalidUrl : LocalizedMessage(MR.strings.invalid_repo_name)
    data object RepoAlreadyExists : LocalizedMessage(MR.strings.error_repo_exists)
}

sealed class NovelRepoDialog {
    data object ChooseType : NovelRepoDialog()
    data object CreateJs : NovelRepoDialog()
    data object CreateKotlin : NovelRepoDialog()
    data class DeleteJs(val repo: JsPluginRepository) : NovelRepoDialog()
    data class DeleteKotlin(val indexUrl: String) : NovelRepoDialog()
}

sealed class NovelRepoScreenState {
    @Immutable
    data object Loading : NovelRepoScreenState()

    @Immutable
    data class Success(
        val jsRepos: List<JsPluginRepository> = listOf(),
        val kotlinRepos: Set<ExtensionStore> = setOf(),
        val disabledKotlinRepos: Set<String> = setOf(),
        val dialog: NovelRepoDialog? = null,
    ) : NovelRepoScreenState() {
        val isEmpty: Boolean
            get() = jsRepos.isEmpty() && kotlinRepos.isEmpty()
    }
}
