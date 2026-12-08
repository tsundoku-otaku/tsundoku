package eu.kanade.tachiyomi.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import tachiyomi.domain.download.service.RateLimitCandidate
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.LocalSource
import java.util.concurrent.ConcurrentHashMap

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class AndroidSourceManager(
    private val extensionManager: ExtensionManager,
    private val sourceRepository: StubSourceRepository,
    private val localSource: LocalSource,
    private val localNovelSource: LocalNovelSource,
    private val downloadManager: Lazy<DownloadManager>,
    private val customSourceManager: Lazy<CustomSourceManager>,
    private val jsPluginManager: Lazy<JsPluginManager>,
    private val networkHelper: NetworkHelper,
) : SourceManager {

    private val scope = CoroutineScope(Job() + Dispatchers.IO)

    /**
     * Null until the extensions have loaded, so that nothing observes the empty seed value.
     */
    private val sourcesMapFlow = MutableStateFlow<Map<Long, Source>?>(null)

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow
        .filterNotNull()
        .map { it.values.toList() }

    init {
        scope.launch {
            // Like upstream #3788, publish the map only once extensions have loaded. JS plugins
            // load separately, so wait for them too, or their sources read as stubs at startup.
            jsPluginManager.value.isInitialized.first { it }

            combine(
                extensionManager.loadedExtensionsFlow,
                customSourceManager.value.customSources,
                jsPluginManager.value.jsSources,
            ) { extensions, customSources, jsSources ->
                val mutableMap = ConcurrentHashMap<Long, Source>(
                    mapOf(
                        LocalSource.ID to localSource,
                        LocalNovelSource.ID to localNovelSource,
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

    /**
     * Awaits the extensions to have loaded before returning the sources.
     */
    private suspend fun sourcesMap(): Map<Long, Source> = sourcesMapFlow.filterNotNull().first()

    override suspend fun get(sourceKey: Long): Source? {
        return sourcesMap()[sourceKey]
    }

    override suspend fun getOrStub(sourceKey: Long): Source {
        return sourcesMap()[sourceKey] ?: stubSourcesMap.getOrPut(sourceKey) {
            createStubSource(sourceKey)
        }
    }

    override suspend fun getAll(): List<Source> {
        return sourcesMap().values.toList()
    }

    override suspend fun getOnlineSources(): List<HttpSource> {
        return sourcesMap().values.filterIsInstance<HttpSource>()
    }

    override fun getRateLimitCandidates(): List<RateLimitCandidate> {
        return sourcesMapFlow.value.orEmpty().values.mapNotNull { source ->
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

    override suspend fun getStubSources(): List<StubSource> {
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
                downloadManager.value.renameSource(dbSource, source)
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
