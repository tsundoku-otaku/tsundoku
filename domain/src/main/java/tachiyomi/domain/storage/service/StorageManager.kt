package tachiyomi.domain.storage.service

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import mihon.core.metro.AppCoroutineScope
import java.util.concurrent.ConcurrentHashMap

@Inject
@SingleIn(AppScope::class)
class StorageManager(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    storagePreferences: StoragePreferences,
) {

    @Volatile
    private var baseDirLazy: Lazy<UniFile?> = lazy { getBaseDir(storagePreferences.baseStorageDirectory.get()) }
    private val baseDir: UniFile?
        get() = baseDirLazy.value

    // On SAF, createDirectory lists the whole base directory to find an existing child, so a resolved child
    // is reused while it's under the current base directory and still exists; it can be deleted outside the app
    private val childDirectories = ConcurrentHashMap<String, Pair<UniFile, UniFile>>()

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .shareIn(scope, SharingStarted.Lazily, 1)

    private val directoryLocks = ConcurrentHashMap<Pair<String, String>, Any>()

    init {
        storagePreferences.baseStorageDirectory.changes()
            .drop(1)
            .distinctUntilChanged()
            .onEach { uri ->
                baseDirLazy = lazyOf(getBaseDir(uri))
                baseDir?.let { parent ->
                    getOrCreateDirectory(parent, AUTOMATIC_BACKUPS_PATH)
                    getOrCreateDirectory(parent, LOCAL_SOURCE_PATH)
                    getOrCreateDirectory(parent, LOCAL_NOVEL_SOURCE_PATH).also {
                        DiskUtil.createNoMediaFile(it, context)
                    }
                    getOrCreateDirectory(parent, LNREADER_PLUGINS_PATH).also {
                        DiskUtil.createNoMediaFile(it, context)
                    }
                    getOrCreateDirectory(parent, FONTS_PATH)
                    getOrCreateDirectory(parent, TRANSLATIONS_PATH)
                    getOrCreateDirectory(parent, DOWNLOADS_PATH).also {
                        DiskUtil.createNoMediaFile(it, context)
                    }
                }
                _changes.send(Unit)
            }
            .launchIn(scope)
    }

    private fun getBaseDir(uri: String): UniFile? {
        return UniFile.fromUri(context, uri.toUri())
            .takeIf { it?.exists() == true }
    }

    private fun getOrCreateDirectory(parent: UniFile?, name: String): UniFile? {
        parent ?: return null
        childDirectories[name]
            ?.takeIf { (cachedParent, directory) -> cachedParent === parent && directory.exists() }
            ?.let { (_, directory) -> return directory }
        val lock = directoryLocks.getOrPut(parent.uri.toString() to name) { Any() }
        synchronized(lock) {
            val directory = parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
            return directory?.also { childDirectories[name] = parent to it }
        }
    }

    fun getAutomaticBackupsDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, AUTOMATIC_BACKUPS_PATH)
    }

    fun getDownloadsDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, DOWNLOADS_PATH)
    }

    fun getLocalSourceDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, LOCAL_SOURCE_PATH)
    }

    fun getLocalNovelSourceDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, LOCAL_NOVEL_SOURCE_PATH)
    }

    fun getLNReaderPluginsDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, LNREADER_PLUGINS_PATH)
    }

    fun getFontsDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, FONTS_PATH)
    }

    fun getTranslationsDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, TRANSLATIONS_PATH)
    }

    fun getMassImportDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, MASS_IMPORT_PATH)
    }

    fun getQuotesDirectory(): UniFile? {
        return getOrCreateDirectory(baseDir, QUOTES_PATH)
    }
}

private const val AUTOMATIC_BACKUPS_PATH = "autobackup"
private const val DOWNLOADS_PATH = "downloads"
private const val LOCAL_SOURCE_PATH = "local"
private const val LOCAL_NOVEL_SOURCE_PATH = "localnovels"
private const val LNREADER_PLUGINS_PATH = "lnreader_plugins"
private const val FONTS_PATH = "fonts"
private const val TRANSLATIONS_PATH = "translations"
private const val MASS_IMPORT_PATH = "mass_import"
private const val QUOTES_PATH = "quotes"
