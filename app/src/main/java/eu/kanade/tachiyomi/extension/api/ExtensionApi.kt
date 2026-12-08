package eu.kanade.tachiyomi.extension.api

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.model.Extension
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import java.time.Instant
import kotlin.time.Duration.Companion.days

@Inject
@SingleIn(AppScope::class)
class ExtensionApi(
    private val repository: ExtensionStoreRepository,
    private val updateExtensionStores: UpdateExtensionStores,
    private val extensionUpdateNotifier: ExtensionUpdateNotifier,
    private val sourcePreferences: SourcePreferences,
    preferenceStore: PreferenceStore,
) {

    private val lastExtCheck: Preference<Long> =
        preferenceStore.getLong(Preference.appStateKey("last_ext_check"), 0)

    suspend fun findExtensions(): List<Extension.Available> {
        // Skip stores disabled via the enable/disable toggle.
        return withIOContext { repository.fetchExtensions(sourcePreferences.disabledExtensionRepos.get()) }
    }

    /**
     * @param loadedExtensions Extensions already loaded by [eu.kanade.tachiyomi.extension.ExtensionManager].
     * Only their versions are read, so there's nothing to gain from loading them a second time.
     */
    suspend fun checkForUpdates(loadedExtensions: List<Extension.Loaded>) {
        // Limit checks to once a day at most
        if (Instant.now().toEpochMilli() < lastExtCheck.get() + 1.days.inWholeMilliseconds) {
            return
        }

        updateExtensionStores()

        val extensions = findExtensions()
        lastExtCheck.set(Instant.now().toEpochMilli())

        val extensionsWithUpdate = mutableListOf<Extension.Loaded>()
        for (installedExt in loadedExtensions) {
            val pkgName = installedExt.pkgName
            val availableExt = extensions.find { it.pkgName == pkgName } ?: continue
            val hasUpdatedVer = availableExt.versionCode > installedExt.versionCode
            val hasUpdatedLib = availableExt.libVersion > installedExt.libVersion
            val hasUpdate = hasUpdatedVer || hasUpdatedLib
            if (hasUpdate) {
                extensionsWithUpdate.add(installedExt)
            }
        }

        if (extensionsWithUpdate.isNotEmpty()) {
            extensionUpdateNotifier.promptUpdates(extensionsWithUpdate.map { it.name })
        }
    }
}
