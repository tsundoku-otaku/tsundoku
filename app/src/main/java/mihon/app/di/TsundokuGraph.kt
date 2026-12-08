package mihon.app.di

import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.ImportEpub
import eu.kanade.domain.manga.interactor.MassImport
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.DeleteSourcePinGroup
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.GetLanguagesWithSources
import eu.kanade.domain.source.interactor.GetNovelSourcesWithFavoriteCount
import eu.kanade.domain.source.interactor.GetSourcePinGroups
import eu.kanade.domain.source.interactor.ManageFilterPresets
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.interactor.SetSourcePinGroups
import eu.kanade.domain.source.interactor.ToggleLanguage
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.cache.LibrarySettingsCache
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.font.FontManager
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.track.source.SourceTrackerDispatcher
import eu.kanade.tachiyomi.data.translation.TranslationEngineManager
import eu.kanade.tachiyomi.data.translation.TranslationService
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.network.interceptor.RequestRateLimitPolicy
import eu.kanade.tachiyomi.source.custom.CustomSourceManager
import eu.kanade.tachiyomi.util.chapter.ChapterImageEmbedder
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.RemoveExtensionStore
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.repository.ExtensionStoreRepository
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseMaintenance
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.interactor.SetCategoryContentType
import tachiyomi.domain.category.interactor.SetDisplayMode
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.interactor.SetSortModeForCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.RemoveChapters
import tachiyomi.domain.chapter.interactor.SearchChapterNames
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.NovelDownloadPreferences
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.FindDuplicateNovels
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryMangaPaged
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.interactor.SearchMangaMetadata
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.translation.repository.TranslatedChapterRepository
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.domain.updates.interactor.ClearUpdatesCache
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.service.UpdatesPreferences
import tachiyomi.source.local.image.LocalNovelCoverManager
import tachiyomi.source.local.io.LocalNovelSourceFileSystem

/**
 * Tsundoku accessors on the app graph, kept apart from [AppGraph] so upstream's file stays small.
 * For code Metro can't construct (Compose screens, objects, extension functions): reach these
 * through `context.appGraph`. Injectable classes take dependencies as constructor parameters instead.
 */
interface TsundokuGraph {
    val addExtensionStore: AddExtensionStore
    val categoriesRestorer: CategoriesRestorer
    val categoryRepository: CategoryRepository
    val chapterImageEmbedder: ChapterImageEmbedder
    val chapterRepository: ChapterRepository
    val clearUpdatesCache: ClearUpdatesCache
    val createCategoryWithName: CreateCategoryWithName
    val customSourceManager: CustomSourceManager
    val database: Database
    val databaseMaintenance: DatabaseMaintenance
    val deleteCategory: DeleteCategory
    val deleteSourcePinGroup: DeleteSourcePinGroup
    val downloadProvider: DownloadProvider
    val extensionStoreRepository: ExtensionStoreRepository
    val fetchInterval: FetchInterval
    val filterChaptersForDownload: FilterChaptersForDownload
    val findDuplicateNovels: FindDuplicateNovels
    val fontManager: FontManager
    val getAvailableScanlators: GetAvailableScanlators
    val getBookmarkedChaptersByMangaId: GetBookmarkedChaptersByMangaId
    val getChapter: GetChapter
    val getChaptersByMangaId: GetChaptersByMangaId
    val getDuplicateLibraryManga: GetDuplicateLibraryManga
    val getEnabledNovelSources: GetEnabledNovelSources
    val getEnabledSources: GetEnabledSources
    val getExcludedScanlators: GetExcludedScanlators
    val getExtensionStores: GetExtensionStores
    val getExtensionsByType: GetExtensionsByType
    val getHistory: GetHistory
    val getIncognitoState: GetIncognitoState
    val getLanguagesWithSources: GetLanguagesWithSources
    val getLibraryManga: GetLibraryManga
    val getLibraryMangaPaged: GetLibraryMangaPaged
    val getManga: GetManga
    val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId
    val getMangaWithChapters: GetMangaWithChapters
    val getNextChapters: GetNextChapters
    val getNovelSourcesWithFavoriteCount: GetNovelSourcesWithFavoriteCount
    val getRemoteManga: GetRemoteManga
    val getSourcePinGroups: GetSourcePinGroups
    val getTracks: GetTracks
    val getTracksPerManga: GetTracksPerManga
    val getUpdates: GetUpdates
    val imageSaver: ImageSaver
    val importEpub: ImportEpub
    val jsPluginManager: JsPluginManager
    val librarySettingsCache: LibrarySettingsCache
    val localNovelCoverManager: LocalNovelCoverManager
    val localNovelSourceFileSystem: LocalNovelSourceFileSystem
    val manageFilterPresets: ManageFilterPresets
    val mangaRepository: MangaRepository
    val mangaRestorer: MangaRestorer
    val massImport: MassImport
    val migrateMangaUseCase: MigrateMangaUseCase
    val networkToLocalManga: NetworkToLocalManga
    val novelDownloadPreferences: NovelDownloadPreferences
    val preferenceStore: PreferenceStore
    val removeChapters: RemoveChapters
    val removeExtensionStore: RemoveExtensionStore
    val removeHistory: RemoveHistory
    val renameCategory: RenameCategory
    val reorderCategory: ReorderCategory
    val requestRateLimitPolicy: RequestRateLimitPolicy
    val searchChapterNames: SearchChapterNames
    val searchMangaMetadata: SearchMangaMetadata
    val setCategoryContentType: SetCategoryContentType
    val setDisplayMode: SetDisplayMode
    val setExcludedScanlators: SetExcludedScanlators
    val setMangaCategories: SetMangaCategories
    val setMangaChapterFlags: SetMangaChapterFlags
    val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags
    val setMangaViewerFlags: SetMangaViewerFlags
    val setMigrateSorting: SetMigrateSorting
    val setReadStatus: SetReadStatus
    val setSortModeForCategory: SetSortModeForCategory
    val setSourcePinGroups: SetSourcePinGroups
    val storageManager: StorageManager
    val sourceTrackerDispatcher: SourceTrackerDispatcher
    val stubSourceRepository: StubSourceRepository
    val syncChaptersWithSource: SyncChaptersWithSource
    val toggleLanguage: ToggleLanguage
    val toggleSource: ToggleSource
    val toggleSourcePin: ToggleSourcePin
    val trackChapter: TrackChapter
    val translatedChapterRepository: TranslatedChapterRepository
    val translationEngineManager: TranslationEngineManager
    val translationPreferences: TranslationPreferences
    val translationService: TranslationService
    val updateChapter: UpdateChapter
    val updateExtensionStores: UpdateExtensionStores
    val updateManga: UpdateManga
    val updateMangaFromRemote: UpdateMangaFromRemote
    val updatesPreferences: UpdatesPreferences
    val upsertHistory: UpsertHistory
}
