package eu.kanade.domain.source.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.model.FilterPresetList
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.serialization.json.Json
import mihon.domain.extension.model.ContentWarning
import mihon.domain.migration.models.MigrationFlag
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.preference.getEnumSet
import tachiyomi.core.common.preference.getLongArray
import tachiyomi.domain.library.model.LibraryDisplayMode

@Inject
@SingleIn(AppScope::class)
class SourcePreferences(
    preferenceStore: PreferenceStore,
) {
    private val preferenceStore = preferenceStore

    val sourceDisplayMode: Preference<LibraryDisplayMode> = preferenceStore.getObjectFromString(
        "pref_display_mode_catalogue",
        LibraryDisplayMode.default,
        LibraryDisplayMode.Serializer::serialize,
        LibraryDisplayMode.Serializer::deserialize,
    )

    val enabledLanguages: Preference<Set<String>> = preferenceStore.getStringSet(
        "source_languages",
        LocaleHelper.getDefaultEnabledLanguages(),
    )

    val disabledSources: Preference<Set<String>> = preferenceStore.getStringSet("hidden_catalogues", emptySet())

    val incognitoExtensions: Preference<Set<String>> = preferenceStore.getStringSet("incognito_extensions", emptySet())

    val pinnedSources: Preference<Set<String>> = preferenceStore.getStringSet("pinned_catalogues", emptySet())

    /**
     * Format: { "$group_name|$sourceid" }
     */
    val groupPinnedSources: Preference<Set<String>> = preferenceStore.getStringSet(
        "group_pinned_catalogues",
        emptySet(),
    )

    val lastUsedSource: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_catalogue_source"),
        -1,
    )

    val enabledContentWarnings: Preference<Set<ContentWarning>> = preferenceStore.getEnumSet(
        "enabled_content_warnings",
        setOf(ContentWarning.SAFE, ContentWarning.MIXED, ContentWarning.NSFW),
    )

    val applyContentWarningsToInstalled: Preference<Boolean> = preferenceStore.getBoolean(
        "apply_content_warnings_to_installed",
        true,
    )

    val migrationSortingMode: Preference<SetMigrateSorting.Mode> = preferenceStore.getEnum(
        "pref_migration_sorting",
        SetMigrateSorting.Mode.ALPHABETICAL,
    )

    val migrationSortingDirection: Preference<SetMigrateSorting.Direction> = preferenceStore.getEnum(
        "pref_migration_direction",
        SetMigrateSorting.Direction.ASCENDING,
    )

    val hideInLibraryItems: Preference<Boolean> = preferenceStore.getBoolean("browse_hide_in_library_items", false)

    val extensionRepos: Preference<Set<String>> = preferenceStore.getStringSet("extension_repos", emptySet())

    val disabledExtensionRepos: Preference<Set<String>> = preferenceStore.getStringSet(
        "disabled_extension_repos",
        emptySet(),
    )

    val extensionUpdatesCount: Preference<Int> = preferenceStore.getInt("ext_updates_count", 0)

    val jsRepositoriesBackup: Preference<String> = preferenceStore.getString("js_plugin_repositories_backup", "")

    val trustedExtensions: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("trusted_extensions"),
        emptySet(),
    )

    val globalSearchFilterState: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("has_filters_toggle_state"),
        false,
    )

    val migrationSources: Preference<List<Long>> = preferenceStore.getLongArray("migration_sources", emptyList())

    val migrationFlags: Preference<Set<MigrationFlag>> = preferenceStore.getObjectFromInt(
        key = "migration_flags",
        defaultValue = MigrationFlag.entries.toSet(),
        serializer = { MigrationFlag.toBit(it) },
        deserializer = { value: Int -> MigrationFlag.fromBit(value) },
    )

    val migrationDeepSearchMode: Preference<Boolean> = preferenceStore.getBoolean("migration_deep_search", false)

    val migrationPrioritizeByChapters: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_prioritize_by_chapters",
        false,
    )

    val migrationHideUnmatched: Preference<Boolean> = preferenceStore.getBoolean("migration_hide_unmatched", false)

    val migrationHideWithoutUpdates: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_hide_without_updates",
        false,
    )

    val pageLoadDelay: Preference<Int> = preferenceStore.getInt("page_load_delay", 0)

    val showPageNumber: Preference<Boolean> = preferenceStore.getBoolean("show_page_number", false)

    val skipCoverLoading: Preference<Boolean> = preferenceStore.getBoolean("skip_cover_loading", false)

    val confirmBackAfterPages: Preference<Int> = preferenceStore.getInt("confirm_back_after_pages", 0)

    fun filterPresets(sourceId: Long) = preferenceStore.getObjectFromString(
        "filter_presets_$sourceId",
        FilterPresetList(),
        { presetJson.encodeToString(it) },
        { presetJson.decodeFromString(it) },
    )

    // Kept apart from the presets so builds that don't know search queries still decode them.
    fun filterPresetQueries(sourceId: Long) = preferenceStore.getObjectFromString(
        "filter_preset_queries_$sourceId",
        emptyMap<Long, String>(),
        { presetJson.encodeToString(it) },
        { presetJson.decodeFromString(it) },
    )

    private val presetJson = Json { ignoreUnknownKeys = true }

    val autoApplyFilterPresets: Preference<Boolean> = preferenceStore.getBoolean("auto_apply_filter_presets", true)
}
