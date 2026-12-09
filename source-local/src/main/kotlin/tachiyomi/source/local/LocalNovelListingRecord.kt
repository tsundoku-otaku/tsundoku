package tachiyomi.source.local

/**
 * Every entry the Local novels source has listed for browsing while this record was registered with
 * [LocalNovelSource.registerListingRecord].
 *
 * It only grows. An entry stays recorded after it is gone, so a browse row it shared with another entry is still
 * known to be shared. Safe to use from several threads.
 */
class LocalNovelListingRecord {
    private val entries = LinkedHashSet<LocalNovelEntryRef>()

    @Synchronized
    fun add(listed: Collection<LocalNovelEntryRef>) {
        entries.addAll(listed)
    }

    @Synchronized
    fun snapshot(): List<LocalNovelEntryRef> = entries.toList()
}
