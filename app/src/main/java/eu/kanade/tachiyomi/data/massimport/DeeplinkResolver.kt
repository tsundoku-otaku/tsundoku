package eu.kanade.tachiyomi.data.massimport

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.withTimeoutOrNull
import mihon.app.di.appGraph
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap

/**
 * Detects whether a pasted URL matches a deeplink pattern the source's installed extension APK
 * declares - the same PackageManager mechanism Android itself uses to decide "open in app". A
 * pure manifest pattern match, no network request.
 */
interface DeeplinkResolver {
    suspend fun isDeeplinkUrl(source: CatalogueSource, url: String): Boolean
}

class PackageManagerDeeplinkResolver(
    // Suspend: ExtensionManager.getExtensionPackage waits for extensions to finish loading.
    private val lookupPkgName: suspend (sourceId: Long) -> String? = { sourceId ->
        Injekt.get<Application>().appGraph.extensionManager.getExtensionPackage(sourceId)
    },
    // Since Android 12 an implicit web intent only resolves to verified or user-approved apps, so
    // extensions are only found when the query is scoped to their package.
    private val queryHostSupported: (pkgName: String, url: String) -> Boolean = { pkgName, url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).setPackage(pkgName)
            Injekt.get<Application>().packageManager
                .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo.packageName == pkgName }
        }.getOrDefault(false)
    },
) : DeeplinkResolver {

    private val pkgNameCache = ConcurrentHashMap<Long, String>()

    private val deeplinkCache = ConcurrentHashMap<Pair<String, String>, Boolean>()

    override suspend fun isDeeplinkUrl(source: CatalogueSource, url: String): Boolean {
        val pkgName = pkgNameCache.getOrPut(source.id) { lookupPkgName(source.id) ?: NO_PACKAGE }
        if (pkgName == NO_PACKAGE) return false

        return deeplinkCache.getOrPut(pkgName to url) { queryHostSupported(pkgName, url) }
    }

    private companion object {
        const val NO_PACKAGE = ""
    }
}

suspend fun resolveDeeplinkManga(
    source: CatalogueSource,
    url: String,
    deeplinkResolver: DeeplinkResolver,
    timeoutMs: Long,
): SManga? {
    if (!deeplinkResolver.isDeeplinkUrl(source, url)) return null
    return withTimeoutOrNull(timeoutMs) {
        runCatching { source.getSearchManga(1, url, source.getFilterList()).mangas.firstOrNull() }.getOrNull()
    }
}
