package eu.kanade.tachiyomi.ui.browse.extension

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.components.SEARCH_DEBOUNCE_MILLIS
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.jsplugin.model.JsPlugin
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.domain.extension.model.ContentWarning
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class NovelExtensionsViewModel(
    private val preferences: SourcePreferences,
    basePreferences: BasePreferences,
    private val extensionManager: ExtensionManager,
    private val jsPluginManager: JsPluginManager,
    private val getExtensions: GetExtensionsByType,
    private val context: Context,
) : ViewModel() {

    val state: StateFlow<ExtensionScreenState>
        field = MutableStateFlow<ExtensionScreenState>(ExtensionScreenState())

    private val currentDownloads = MutableStateFlow<Map<String, InstallStep>>(hashMapOf())

    /** pkgNames of JS plugins with an install in flight, so repeated taps cannot start duplicates. */
    private val jsPluginInstallsInFlight = ConcurrentHashMap.newKeySet<String>()

    init {
        val extensionMapper: (Map<String, InstallStep>) -> ((Extension) -> ExtensionUiModel.Item) = { map ->
            {
                ExtensionUiModel.Item(it, map[it.pkgName] ?: InstallStep.Idle)
            }
        }
        val queryFilter: (String) -> ((Extension) -> Boolean) = { query ->
            filter@{ extension ->
                if (query.isEmpty()) return@filter true
                query.split(",").any { _input ->
                    val input = _input.trim()
                    if (input.isEmpty()) return@any false
                    when (extension) {
                        is Extension.Available -> {
                            extension.sources.any {
                                it.name.contains(input, ignoreCase = true) ||
                                    it.baseUrl.contains(input, ignoreCase = true) ||
                                    it.id == input.toLongOrNull()
                            } ||
                                extension.name.contains(input, ignoreCase = true)
                        }
                        is Extension.Loaded -> {
                            extension.sources.any {
                                it.name.contains(input, ignoreCase = true) ||
                                    it.id == input.toLongOrNull() ||
                                    if (it is HttpSource) {
                                        it.baseUrl.contains(input, ignoreCase = true)
                                    } else {
                                        false
                                    }
                            } ||
                                extension.name.contains(input, ignoreCase = true)
                        }
                        is Extension.NotLoaded -> extension.name.contains(input, ignoreCase = true)
                        is Extension.JsPlugin ->
                            extension.name.contains(input, ignoreCase = true) ||
                                extension.lang.contains(input, ignoreCase = true) ||
                                extension.pkgName.contains(input, ignoreCase = true)
                    }
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            combine(
                state.map { it.searchQuery }.distinctUntilChanged().debounce(SEARCH_DEBOUNCE_MILLIS),
                currentDownloads,
                getExtensions.subscribe(),
                jsPluginManager.availablePlugins,
                jsPluginManager.installedPlugins,
            ) { query, downloads, (_updates, _loaded, _available, _notLoaded), jsAvailable, jsInstalled ->
                val searchQuery = query ?: ""
                // Respect language filter for JS plugins (same as KT extensions)
                val enabledLanguages = preferences.enabledLanguages.get()
                val enabledContentWarnings = preferences.enabledContentWarnings.get()

                var updatesCount = 0
                buildMap {

                    // Build extensions from available plugins
                    val jsExtensions = jsAvailable.map { plugin ->
                        val installed = jsInstalled.find { it.plugin.id == plugin.id }
                        val verCode = plugin.version.replace(".", "").toLongOrNull() ?: 0L
                        val instVerCode = installed?.plugin?.version?.replace(".", "")?.toLongOrNull() ?: 0L
                        val langIso = plugin.langCode()
                        Extension.JsPlugin(
                            name = plugin.name,
                            pkgName = plugin.pkgName(),
                            versionName = plugin.version,
                            versionCode = verCode,
                            libVersion = 0.0,
                            lang = langIso,
                            // JS plugin indexes carry no content rating, so they count as safe
                            contentWarning = ContentWarning.SAFE,
                            isNovel = true,
                            sources = listOf(
                                Extension.Available.Source(
                                    id = plugin.sourceId(),
                                    lang = langIso,
                                    name = plugin.name,
                                    baseUrl = plugin.site,
                                ),
                            ),
                            iconUrl = jsPluginManager.getIconUrl(plugin),
                            repoUrl = plugin.repositoryUrl ?: "",
                            isInstalled = installed != null,
                            hasUpdate = installed != null && verCode > instVerCode,
                        )
                    }

                    // Add installed plugins that aren't in available list (e.g., repo removed)
                    val availableIds = jsAvailable.map { it.id }.toSet()
                    val installedOnlyExtensions = jsInstalled
                        .filter { it.plugin.id !in availableIds }
                        .map { installed ->
                            val plugin = installed.plugin
                            val verCode = plugin.version.replace(".", "").toLongOrNull() ?: 0L
                            val langIso = plugin.langCode()
                            Extension.JsPlugin(
                                name = plugin.name,
                                pkgName = plugin.pkgName(),
                                versionName = plugin.version,
                                versionCode = verCode,
                                libVersion = 0.0,
                                lang = langIso,
                                contentWarning = ContentWarning.SAFE,
                                isNovel = true,
                                sources = listOf(
                                    Extension.Available.Source(
                                        id = plugin.sourceId(),
                                        lang = langIso,
                                        name = plugin.name,
                                        baseUrl = plugin.site,
                                    ),
                                ),
                                iconUrl = jsPluginManager.getIconUrl(plugin),
                                repoUrl = installed.repositoryUrl,
                                isInstalled = true,
                                hasUpdate = false,
                            )
                        }

                    val allJsExtensions = jsExtensions + installedOnlyExtensions
                    val jsUpdates = allJsExtensions.filter { it.hasUpdate }
                    val jsInstalledExt = allJsExtensions.filter { it.isInstalled && !it.hasUpdate }
                    val jsAvailableExt = allJsExtensions.filter {
                        !it.isInstalled && it.lang in enabledLanguages && it.contentWarning in enabledContentWarnings
                    }

                    val updates = (_updates.filter { it.isNovel } + jsUpdates)
                        .filter(queryFilter(searchQuery)).map(extensionMapper(downloads))
                    updatesCount = updates.size
                    if (updates.isNotEmpty()) {
                        put(ExtensionUiModel.Header.Resource(MR.strings.ext_updates_pending), updates)
                    }

                    val notLoaded = _notLoaded.filter { it.isNovel }
                        .filter(queryFilter(searchQuery)).map(extensionMapper(downloads))
                    if (notLoaded.isNotEmpty()) {
                        put(ExtensionUiModel.Header.Resource(MR.strings.ext_not_loaded), notLoaded)
                    }

                    val loaded = (_loaded.filter { it.isNovel } + jsInstalledExt)
                        .filter(queryFilter(searchQuery)).map(extensionMapper(downloads))
                    if (loaded.isNotEmpty()) {
                        put(ExtensionUiModel.Header.Resource(MR.strings.ext_installed), loaded)
                    }

                    val languagesWithExtensions = (
                        _available
                            .filter { it.isNovel } + jsAvailableExt
                        )
                        .filter(queryFilter(searchQuery))
                        .groupBy { it.lang }
                        .toSortedMap(LocaleHelper.comparator)
                        .map { (lang, extensions) ->
                            ExtensionUiModel.Header.Text(LocaleHelper.getSourceDisplayName(lang, context)) to
                                extensions.map(extensionMapper(downloads))
                        }

                    if (languagesWithExtensions.isNotEmpty()) {
                        putAll(languagesWithExtensions)
                    }
                } to updatesCount
            }
                .collectLatest { (items, updates) ->
                    state.update { state ->
                        state.copy(
                            isLoading = false,
                            items = items,
                            updates = updates,
                        )
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) { findAvailableExtensions() }

        basePreferences.extensionInstaller.changes()
            .onEach { state.update { state -> state.copy(installer = it) } }
            .launchIn(viewModelScope)
    }

    fun search(query: String?) {
        state.update {
            it.copy(searchQuery = query)
        }
    }

    fun updateAllExtensions() {
        val plan = state.value.items.values.flatten()
            .map { it.extension }
            .toUpdateAllPlan()
        plan.apkUpdates.forEach(::updateExtension)

        // JS plugin installs are not safe to run concurrently, so run them one at a time
        val jsPlugins = plan.jsPluginUpdates.filter { jsPluginInstallsInFlight.add(it.pkgName) }
        if (jsPlugins.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            jsPlugins.forEach { installClaimedJsPlugin(it) }
        }
    }

    fun installExtension(extension: Extension.Available) {
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.installExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun installJsPlugin(extension: Extension.JsPlugin) {
        if (!jsPluginInstallsInFlight.add(extension.pkgName)) return
        viewModelScope.launch(Dispatchers.IO) { installClaimedJsPlugin(extension) }
    }

    private suspend fun installClaimedJsPlugin(extension: Extension.JsPlugin) {
        try {
            // Extract the original plugin ID from pkgName (remove prefix)
            val pluginId = extension.pkgName.removePrefix(JsPlugin.PKG_PREFIX)
            val plugin = jsPluginManager.availablePlugins.value.find { it.id == pluginId }
            if (plugin == null) {
                logcat(LogPriority.ERROR) {
                    "Plugin not found in available plugins: $pluginId (pkgName: ${extension.pkgName})"
                }
                return
            }
            if (extension.repoUrl.isEmpty()) {
                logcat(LogPriority.ERROR) { "Plugin repo URL is empty: ${extension.pkgName}" }
                return
            }

            logcat(LogPriority.INFO) { "Installing JS plugin: ${extension.name} from ${extension.repoUrl}" }
            jsPluginManager.installPlugin(plugin, extension.repoUrl)
        } finally {
            jsPluginInstallsInFlight.remove(extension.pkgName)
        }
    }

    fun updateExtension(extension: Extension.Installed) {
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.updateExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun cancelInstallUpdateExtension(extension: Extension) {
        extensionManager.cancelInstallUpdateExtension(extension)
        removeDownloadState(extension)
    }

    fun uninstallExtension(extension: Extension) {
        when (extension) {
            is Extension.JsPlugin -> {
                viewModelScope.launch(Dispatchers.IO) {
                    // Extract the original plugin ID from pkgName (remove prefix)
                    val pluginId = extension.pkgName.removePrefix(JsPlugin.PKG_PREFIX)
                    jsPluginManager.uninstallPlugin(pluginId)
                }
            }
            is Extension.Installed -> extensionManager.uninstallExtension(extension)
            is Extension.Available -> Unit
        }
    }

    private fun addDownloadState(extension: Extension, installStep: InstallStep) {
        currentDownloads.update { it + Pair(extension.pkgName, installStep) }
    }

    private fun removeDownloadState(extension: Extension) {
        currentDownloads.update { it - extension.pkgName }
    }

    private suspend fun Flow<InstallStep>.collectToInstallUpdate(extension: Extension) =
        this
            .onEach { installStep -> addDownloadState(extension, installStep) }
            .takeWhile { installStep -> installStep != InstallStep.Installed }
            .onCompletion { removeDownloadState(extension) }
            .collect()

    fun findAvailableExtensions() {
        viewModelScope.launch(Dispatchers.IO) {
            state.update { it.copy(isRefreshing = true) }

            extensionManager.findAvailableExtensions()
            jsPluginManager.refreshAvailablePlugins(forceRefresh = true)

            // Fake slower refresh so it doesn't seem like it's not doing anything
            delay(1.seconds)

            state.update { it.copy(isRefreshing = false) }
        }
    }

    fun trustExtension(extension: Extension.NotLoaded) {
        extensionManager.trust(extension)
    }
}

/**
 * What "Update all" acts on: installed extensions (APK-based or JS plugin) with an available
 * update, split by install path.
 */
internal data class UpdateAllPlan(
    val apkUpdates: List<Extension.Installed>,
    val jsPluginUpdates: List<Extension.JsPlugin>,
)

internal fun List<Extension>.toUpdateAllPlan() = UpdateAllPlan(
    apkUpdates = filterIsInstance<Extension.Installed>().filter { it.hasUpdate },
    jsPluginUpdates = filterIsInstance<Extension.JsPlugin>().filter { it.isInstalled && it.hasUpdate },
)
