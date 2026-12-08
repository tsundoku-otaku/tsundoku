package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.RateLimited
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.custom.CustomSourceManager
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import tachiyomi.domain.download.service.RateLimitCandidate
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap

class AndroidSourceManager(
    private val context: Context,
    private val extensionManager: ExtensionManager,
    private val sourceRepository: StubSourceRepository,
) : SourceManager {

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val downloadManager: DownloadManager by injectLazy()
    private val customSourceManager: CustomSourceManager by injectLazy()
    private val jsPluginManager: JsPluginManager by injectLazy()
    private val networkHelper: NetworkHelper by injectLazy()

    private val scope = CoroutineScope(Job() + Dispatchers.IO)

    private val sourcesMapFlow = MutableStateFlow(ConcurrentHashMap<Long, Source>())

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow.map { it.values.toList() }

    init {
        scope.launch {
            // Upstream #3788: publish the map only once extensions finished loading off the main thread.
            extensionManager.isInitialized.first { it }

            combine(
                extensionManager.installedExtensionsFlow,
                customSourceManager.customSources,
                jsPluginManager.jsSources,
            ) { extensions, customSources, jsSources ->
                val mutableMap = ConcurrentHashMap<Long, Source>(
                    mapOf(
                        LocalSource.ID to LocalSource(
                            context,
                            Injekt.get(),
                            Injekt.get(),
                        ),
                        LocalNovelSource.ID to LocalNovelSource(),
                    ),
                )

                extensions.forEach { extension ->
                    extension.sources.forEach {
                        mutableMap[it.id] = it
                        registerStubSource(StubSource.from(it))
                    }
                }

                customSources.forEach { customSource ->
                    mutableMap[customSource.id] = customSource
                    registerStubSource(StubSource.from(customSource))
                }

                jsSources.forEach { jsSource ->
                    mutableMap[jsSource.id] = jsSource
                    registerStubSource(StubSource.from(jsSource))
                }

                mutableMap
            }.collectLatest { sources ->
                sourcesMapFlow.value = sources
                // Keeps PerHostDynamicRateLimitInterceptor's per-host state bounded by "hosts
                // with a currently installed source" instead of growing for the app's whole
                // process lifetime - fires on every source-set change (extension install/
                // uninstall/enable/disable, custom sources, JS plugins), not just uninstalls.
                networkHelper.rateLimitInterceptor.pruneToHosts(
                    sources.values.mapNotNullTo(mutableSetOf()) { it.rateLimitHost() },
                )
                if (!_isInitialized.value) {
                    extensionManager.isInitialized.first { it }
                    jsPluginManager.isInitialized.first { it }
                }
                _isInitialized.value = true
            }
        }

        scope.launch {
            sourceRepository.subscribeAll()
                .collectLatest { sources ->
                    stubSourcesMap.clear()
                    sources.forEach {
                        stubSourcesMap[it.id] = it
                    }
                }
        }
    }

    override fun get(sourceKey: Long): Source? {
        return sourcesMapFlow.value[sourceKey]
    }

    override fun getOrStub(sourceKey: Long): Source {
        return sourcesMapFlow.value[sourceKey] ?: stubSourcesMap.getOrPut(sourceKey) {
            runBlocking { createStubSource(sourceKey) }
        }
    }

    override fun getAll() = sourcesMapFlow.value.values.toList()

    override fun getOnlineSources() = sourcesMapFlow.value.values.filterIsInstance<HttpSource>()

    override fun getRateLimitCandidates(): List<RateLimitCandidate> {
        return sourcesMapFlow.value.values.mapNotNull { source ->
            val baseUrl = source.rateLimitBaseUrl() ?: return@mapNotNull null
            RateLimitCandidate(
                sourceId = source.id,
                baseUrl = baseUrl,
                isNovel = source.isNovelSource(),
                isUnmetered = source is UnmeteredSource,
                declaredMinimumMillis = (source as? RateLimited)?.minimumDelayMillis ?: 0L,
            )
        }
    }

    override fun getStubSources(): List<StubSource> {
        val onlineSourceIds = getOnlineSources().map { it.id }
        return stubSourcesMap.values.filterNot { it.id in onlineSourceIds }
    }

    private fun registerStubSource(source: StubSource) {
        scope.launch {
            val dbSource = sourceRepository.getStubSource(source.id)
            if (dbSource == source) return@launch
            sourceRepository.upsertStubSource(
                source.id,
                source.lang,
                source.name,
                source.isNovelSource,
                source.isJsSource,
            )
            if (dbSource != null) {
                downloadManager.renameSource(dbSource, source)
            }
        }
    }

    private suspend fun createStubSource(id: Long): StubSource {
        sourceRepository.getStubSource(id)?.let { dbSource ->
            // Rows seeded from is_novel by migration 34 marked Kotlin novel extensions as JS. An id
            // the extension manager lists is an APK extension, so clear the marker and persist it.
            if (dbSource.isJsSource && extensionManager.getSourceData(id) != null) {
                val corrected = dbSource.copy(isJsSource = false)
                registerStubSource(corrected)
                return corrected
            }
            return dbSource
        }
        extensionManager.getSourceData(id)?.let {
            registerStubSource(it)
            return it
        }
        return StubSource(id = id, lang = "", name = "")
    }
}
