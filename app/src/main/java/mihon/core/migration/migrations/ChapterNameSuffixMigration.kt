package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.library.service.LibraryPreferences

@Inject
@ContributesIntoSet(AppScope::class)
class ChapterNameSuffixMigration(
    private val preferenceStore: PreferenceStore,
    private val preference: LibraryPreferences,
) : Migration {
    override val version: Float = Migration.ALWAYS

    // Fork downloads always carried the hash suffix, so every upgrader keeps it.
    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val done = preferenceStore.getBoolean(Preference.appStateKey("chapter_name_suffix_migrated"), false)
        if (done.get()) return true
        if (migrationContext.previousVersion > 0) {
            preference.enableChapterNameHash.set(true)
        }
        done.set(true)
        return true
    }
}
