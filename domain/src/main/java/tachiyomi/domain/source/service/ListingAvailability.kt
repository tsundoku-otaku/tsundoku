package tachiyomi.domain.source.service

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.PreferenceStore
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.days

class ListingAvailability(preferenceStore: PreferenceStore) {

    enum class Kind { Popular, Latest }

    private val unavailable = preferenceStore.getStringSet("unavailable_source_listings", emptySet())

    private val withResults = ConcurrentHashMap.newKeySet<String>()

    fun isAvailable(sourceId: Long, kind: Kind): Boolean = kind !in unavailableKinds(sourceId, unavailable.get())

    fun hasResults(sourceId: Long, kind: Kind): Boolean = prefix(sourceId, kind) in withResults

    fun unavailableChanges(sourceId: Long): Flow<Set<Kind>> = unavailable.changes().map {
        unavailableKinds(sourceId, it)
    }

    @Synchronized
    fun markUnsupported(sourceId: Long, kind: Kind) {
        val entries = unavailable.get()
        val otherUnsupported = prefix(sourceId, other(kind), UNSUPPORTED)
        if (isActive(entries, otherUnsupported)) return
        val kept = entries.filterNotTo(mutableSetOf()) {
            it.startsWith(prefix(sourceId, kind)) || it.startsWith(prefix(sourceId, other(kind)))
        }
        unavailable.set(kept + entry(sourceId, kind, UNSUPPORTED, UNSUPPORTED_TTL_MS))
    }

    @Synchronized
    fun markEmpty(sourceId: Long, kind: Kind) {
        if (!isAvailable(sourceId, other(kind))) return
        val kept = unavailable.get().filterNotTo(mutableSetOf()) { it.startsWith(prefix(sourceId, kind)) }
        unavailable.set(kept + entry(sourceId, kind, EMPTY, EMPTY_TTL_MS))
    }

    @Synchronized
    fun markAvailable(sourceId: Long, kind: Kind) {
        withResults += prefix(sourceId, kind)
        val entries = unavailable.get()
        if (entries.any { it.startsWith(prefix(sourceId, kind)) }) {
            unavailable.set(entries.filterNotTo(mutableSetOf()) { it.startsWith(prefix(sourceId, kind)) })
        }
    }

    @Synchronized
    fun reset(sourceIds: Collection<Long>) {
        val prefixes = sourceIds.map { "$it:" }
        val entries = unavailable.get()
        val kept = entries.filterNotTo(mutableSetOf()) { entry -> prefixes.any { entry.startsWith(it) } }
        if (kept.size != entries.size) unavailable.set(kept)
    }

    private fun unavailableKinds(sourceId: Long, entries: Set<String>): Set<Kind> {
        return Kind.entries.filterTo(mutableSetOf()) { isActive(entries, prefix(sourceId, it)) }
    }

    private fun isActive(entries: Set<String>, prefix: String): Boolean {
        val now = System.currentTimeMillis()
        return entries.any { it.startsWith(prefix) && (it.substringAfterLast(':').toLongOrNull() ?: 0L) > now }
    }

    private fun other(kind: Kind) = if (kind == Kind.Popular) Kind.Latest else Kind.Popular

    private fun prefix(sourceId: Long, kind: Kind) = "$sourceId:${kind.name.lowercase()}:"

    private fun prefix(sourceId: Long, kind: Kind, reason: String) = "${prefix(sourceId, kind)}$reason:"

    private fun entry(sourceId: Long, kind: Kind, reason: String, ttlMs: Long) =
        "${prefix(sourceId, kind, reason)}${System.currentTimeMillis() + ttlMs}"

    private companion object {
        const val UNSUPPORTED = "unsupported"
        const val EMPTY = "empty"
        val UNSUPPORTED_TTL_MS = 30.days.inWholeMilliseconds
        val EMPTY_TTL_MS = 7.days.inWholeMilliseconds
    }
}
