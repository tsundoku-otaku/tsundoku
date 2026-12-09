package mihon.data.extension.repository

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ExtensionStoreRepositoryImpl(
    @AppCoroutineScope scope: CoroutineScope,
    private val service: ExtensionStoreService,
    private val database: Database,
) : ExtensionStoreRepository {

    private val stores = database.extension_storeQueries.getAll(::extensionStoreMapper)
        .subscribeToList()
        .catch {
            logcat(LogPriority.ERROR, it) { "Failed to query extension stores" }
            emit(emptyList())
        }
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(
                stopTimeout = 5.seconds,
                replayExpiration = Duration.ZERO,
            ),
            replay = 1,
        )

    override suspend fun insert(indexUrl: String, isNovel: Boolean): Result<Unit> {
        return service.fetch(indexUrl).mapCatching { upsert(it.copy(isNovel = isNovel)) }
    }

    override suspend fun insertFromPreference(indexUrl: String, name: String) {
        database.extension_storeQueries.upsert(
            indexUrl = indexUrl,
            name = name,
            badgeLabel = name,
            signingKey = "NO_SIGNING_KEY",
            contactWebsite = indexUrl,
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            isNovel = false,
        )
    }

    override suspend fun refreshAll() {
        try {
            val refreshed = stores.first().mapNotNull { store ->
                service.fetch(store.indexUrl)
                    .onFailure {
                        logcat(LogPriority.ERROR, it) {
                            "Failed to refresh extension store '${store.name} (${store.indexUrl})'"
                        }
                    }
                    .getOrNull()
                    // The fetched store doesn't carry the content-type tag
                    ?.let { store.indexUrl to it.copy(isNovel = store.isNovel) }
            }
            database.transaction {
                refreshed.forEach { (indexUrl, store) ->
                    if (!database.extension_storeQueries.contains(indexUrl).awaitAsOne()) {
                        return@forEach
                    }
                    upsert(store)
                    if (indexUrl != store.indexUrl) {
                        database.extension_storeQueries.delete(indexUrl)
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    override suspend fun upsert(store: ExtensionStore) {
        database.extension_storeQueries.upsert(
            indexUrl = store.indexUrl,
            name = store.name,
            badgeLabel = store.badgeLabel,
            signingKey = store.signingKey,
            contactWebsite = store.contact.website,
            contactDiscord = store.contact.discord,
            isLegacy = store.isLegacy,
            extensionListUrl = store.extensionListUrl,
            isNovel = store.isNovel,
        )
    }

    override suspend fun fetchExtensions(disabledIndexUrls: Set<String>): List<Extension.Available> {
        return try {
            supervisorScope {
                database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
                    .filterNot { it.indexUrl in disabledIndexUrls }
                    .map { store ->
                        async {
                            val resolved = normalizeIfStub(store)
                            service.getExtensions(resolved)
                                .onSuccess { syncContentType(resolved, it) }
                                .onFailure {
                                    this@ExtensionStoreRepositoryImpl.logcat(LogPriority.ERROR, it) {
                                        "Failed to fetch extensions for store '${resolved.name} (${resolved.indexUrl})'"
                                    }
                                }
                        }
                    }
                    .awaitAll()
                    .flatMap { it.getOrDefault(emptyList()) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    // The isNovel tag on the store row is only a UI-list sorting hint set at add time; correct it
    // from what the store actually serves so a manga store that starts publishing novels (or vice
    // versa) moves to the right screen without the user having to re-add it.
    private suspend fun syncContentType(store: ExtensionStore, extensions: List<Extension.Available>) {
        if (extensions.isEmpty()) return
        val derivedIsNovel = extensions.count { it.isNovel } > extensions.size / 2
        if (derivedIsNovel != store.isNovel) {
            upsert(store.copy(isNovel = derivedIsNovel))
        }
    }

    private suspend fun normalizeIfStub(store: ExtensionStore): ExtensionStore {
        if (store.isLegacy || !store.indexUrl.endsWith("/repo.json")) return store
        return service.fetch(store.indexUrl).mapCatching { resolved ->
            val fixed = resolved.copy(isNovel = store.isNovel)
            database.transaction {
                upsert(fixed)
                if (store.indexUrl != fixed.indexUrl) {
                    database.extension_storeQueries.delete(store.indexUrl)
                }
            }
            fixed
        }.onFailure {
            logcat(LogPriority.ERROR, it) {
                "Failed to normalize stub store '${store.name} (${store.indexUrl})'"
            }
        }.getOrDefault(store)
    }

    override suspend fun getAll(): List<ExtensionStore> {
        return database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
    }

    override fun getAllAsFlow(): Flow<List<ExtensionStore>> {
        return stores
    }

    override fun getCountAsFlow(): Flow<Long> {
        return database.extension_storeQueries
            .getCount()
            .subscribeToOne()
    }

    override suspend fun remove(indexUrl: String) {
        database.extension_storeQueries.delete(indexUrl)
    }

    private fun extensionStoreMapper(
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        contactWebsite: String,
        contactDiscord: String?,
        isLegacy: Boolean,
        isNovel: Boolean,
        extensionListUrl: String?,
    ): ExtensionStore = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(
            website = contactWebsite,
            discord = contactDiscord,
        ),
        isLegacy = isLegacy,
        extensionListUrl = extensionListUrl,
        isNovel = isNovel,
    )
}
