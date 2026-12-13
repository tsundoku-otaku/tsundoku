package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.model.FilterPreset
import eu.kanade.domain.source.model.FilterPresetList
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import logcat.LogPriority
import logcat.logcat

@Inject
class ManageFilterPresets(
    private val preferences: SourcePreferences,
) {
    fun getPresets(sourceId: Long): FilterPresetList {
        return withQueries(preferences.filterPresets(sourceId).get(), preferences.filterPresetQueries(sourceId).get())
    }

    fun getPresetsFlow(sourceId: Long): Flow<List<FilterPreset>> {
        return combine(
            preferences.filterPresets(sourceId).changes(),
            preferences.filterPresetQueries(sourceId).changes(),
            ::withQueries,
        )
            .map { it.presets }
    }

    private fun withQueries(list: FilterPresetList, queries: Map<Long, String>): FilterPresetList {
        if (queries.isEmpty()) return list
        return FilterPresetList(list.presets.map { it.copy(searchQuery = queries[it.id]) })
    }

    fun savePreset(
        sourceId: Long,
        name: String,
        filters: FilterList,
        setAsDefault: Boolean = false,
        searchQuery: String? = null,
        favorite: Boolean = false,
    ): Result<Unit> {
        return runCatching {
            val filterState = serializeFilters(filters)
            val currentPresets = preferences.filterPresets(sourceId).get()

            val newPreset = FilterPreset(
                id = maxOf(System.currentTimeMillis(), (currentPresets.presets.maxOfOrNull { it.id } ?: 0L) + 1),
                sourceId = sourceId,
                name = name,
                filterState = filterState,
                isDefault = setAsDefault,
                isFavorite = favorite,
            )

            val updatedPresets = if (setAsDefault) {
                currentPresets.presets.map { it.copy(isDefault = false) } + newPreset
            } else {
                currentPresets.presets + newPreset
            }

            // Query first: a query whose preset failed to save is never read, a preset without its
            // query would load as a plain filter preset.
            // Auto-apply only restores filters, so the default can't carry search text
            val query = searchQuery.takeIf { !setAsDefault }
            if (query != null) {
                val queries = preferences.filterPresetQueries(sourceId)
                queries.set(queries.get() + (newPreset.id to query))
            }
            preferences.filterPresets(sourceId).set(
                FilterPresetList(updatedPresets),
            )
            logcat(LogPriority.INFO) { "FilterPresets: Saved preset '$name' for sourceId=$sourceId" }
        }.onFailure { error ->
            logcat(LogPriority.ERROR) { "FilterPresets: Failed to save preset: ${error.message}" }
        }
    }

    /** A preset with the same name, or with the same filters and search text. */
    fun findDuplicate(sourceId: Long, name: String, filters: FilterList, searchQuery: String?): FilterPreset? {
        val presets = getPresets(sourceId).presets
        presets.find { it.name.trim().equals(name.trim(), ignoreCase = true) }?.let { return it }
        val filterState = serializeFilters(filters)
        return presets.find { it.filterState == filterState && it.searchQuery == searchQuery }
    }

    fun getPreset(sourceId: Long, presetId: Long): FilterPreset? {
        return getPresets(sourceId).presets.find { it.id == presetId }
    }

    fun deletePreset(sourceId: Long, presetId: Long) {
        val currentPresets = preferences.filterPresets(sourceId).get()
        val presetToDelete = currentPresets.presets.find { it.id == presetId }
        val updatedPresets = currentPresets.presets.filter { it.id != presetId }
        preferences.filterPresets(sourceId).set(
            FilterPresetList(updatedPresets),
        )
        val queries = preferences.filterPresetQueries(sourceId)
        val storedQueries = queries.get()
        if (presetId in storedQueries) queries.set(storedQueries - presetId)
        logcat(LogPriority.INFO) { "FilterPresets: Deleted preset ${presetToDelete?.name ?: presetId}" }
    }

    fun setDefaultPreset(sourceId: Long, presetId: Long?) {
        // Auto-apply only restores filters, so a preset with search text can't be the default
        if (presetId != null && getPreset(sourceId, presetId)?.searchQuery != null) return
        val currentPresets = preferences.filterPresets(sourceId).get()
        val updatedPresets = currentPresets.presets.map { preset ->
            preset.copy(isDefault = preset.id == presetId)
        }
        preferences.filterPresets(sourceId).set(
            FilterPresetList(updatedPresets),
        )
        val defaultName = updatedPresets.find { it.isDefault }?.name
        logcat(LogPriority.INFO) { "FilterPresets: Set default preset to: $defaultName" }
    }

    fun getDefaultPresetState(sourceId: Long): String? {
        return preferences.filterPresets(sourceId).get().presets.find { it.isDefault }?.filterState
    }

    fun setFavorite(sourceId: Long, presetId: Long, favorite: Boolean) {
        val currentPresets = preferences.filterPresets(sourceId).get()
        preferences.filterPresets(sourceId).set(
            FilterPresetList(
                currentPresets.presets.map { if (it.id == presetId) it.copy(isFavorite = favorite) else it },
            ),
        )
    }

    fun movePreset(sourceId: Long, presetId: Long, toIndex: Int) {
        val presets = preferences.filterPresets(sourceId).get().presets.toMutableList()
        val fromIndex = presets.indexOfFirst { it.id == presetId }
        if (fromIndex < 0) return
        presets.add(toIndex.coerceIn(0, presets.lastIndex), presets.removeAt(fromIndex))
        preferences.filterPresets(sourceId).set(FilterPresetList(presets))
    }

    companion object {
        fun serializeFilters(filters: FilterList): String {
            val filterStates = filters.mapIndexed { index, filter ->
                val stateJson = when (filter) {
                    is Filter.CheckBox -> JsonPrimitive(filter.state)
                    is Filter.TriState -> JsonPrimitive(filter.state)
                    is Filter.Text -> JsonPrimitive(filter.state)
                    is Filter.Select<*> -> JsonPrimitive(filter.state)
                    is Filter.Sort -> JsonObject(
                        filter.state?.let {
                            mapOf("index" to JsonPrimitive(it.index), "ascending" to JsonPrimitive(it.ascending))
                        }.orEmpty(),
                    )
                    is Filter.Group<*> -> JsonArray(
                        filter.state.mapIndexed { i, groupFilter ->
                            val name = if (groupFilter is Filter<*>) {
                                groupFilter.name
                            } else {
                                ""
                            }
                            val groupState = when (groupFilter) {
                                is Filter.CheckBox -> JsonPrimitive(groupFilter.state)
                                is Filter.TriState -> JsonPrimitive(groupFilter.state)
                                else -> JsonNull
                            }
                            JsonObject(
                                mapOf(
                                    "index" to JsonPrimitive(i),
                                    "name" to JsonPrimitive(name),
                                    "state" to groupState,
                                ),
                            )
                        },
                    )
                    else -> JsonNull
                }
                val entry = mutableMapOf(
                    "index" to JsonPrimitive(index),
                    "name" to JsonPrimitive(filter.name),
                    "state" to stateJson,
                )
                if (filter is Filter.Select<*>) {
                    selectOptionName(filter, filter.state)?.let { entry["value"] = JsonPrimitive(it) }
                    entry["options"] = JsonPrimitive(filter.values.size)
                }
                JsonObject(entry)
            }
            return JsonArray(filterStates).toString()
        }

        /**
         * Restores saved state by filter name, so filters a source added, removed or reordered since
         * the preset was saved are skipped or still matched instead of receiving another filter's state.
         */
        fun applyPresetState(filters: FilterList, presetState: String) {
            val states = try {
                Json.parseToJsonElement(presetState).jsonArray
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "FilterPresets: Failed to parse preset: ${e.message}" }
                return
            }
            val slots = NameSlots(filters.map { it.name })
            val unmatched = mutableListOf<JsonObject>()
            states.forEach { element ->
                try {
                    val entry = element.jsonObject
                    val state = entry["state"] ?: JsonNull
                    val name = entry["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    // Stateless entries still claim their slot so a same-named filter after them keeps its own.
                    val slot = slots.next(name) { filters[it].holds(state) }
                    if (slot == null) {
                        unmatched += entry
                    } else if (state !is JsonNull) {
                        applyFilterState(filters[slot], entry, state)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.WARN) { "FilterPresets: Skipped a filter: ${e.message}" }
                }
            }
            // Same layout but a name that no longer matches (relabelled or localized): fall back to the
            // saved position, as long as nothing else claimed it and the filter there is the same kind.
            if (states.size != filters.size) return
            unmatched.forEach { entry ->
                try {
                    val state = entry["state"] ?: JsonNull
                    val index = entry["index"]?.asPrimitive()?.intOrNull ?: return@forEach
                    if (index !in filters.indices || !filters[index].holds(state) || !slots.claim(index)) return@forEach
                    if (state !is JsonNull) applyFilterState(filters[index], entry, state)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN) { "FilterPresets: Skipped a filter: ${e.message}" }
                }
            }
        }

        private fun applyFilterState(filter: Filter<*>, entry: JsonObject, state: JsonElement) {
            when (filter) {
                is Filter.CheckBox -> state.asPrimitive()?.booleanOrNull?.let { filter.state = it }
                is Filter.TriState -> state.asPrimitive()?.intOrNull?.takeIf { it in 0..2 }?.let { filter.state = it }
                is Filter.Text -> state.asPrimitive()?.takeIf { it.isString }?.let { filter.state = it.content }
                is Filter.Select<*> -> selectIndex(filter, entry, state)?.let { filter.state = it }
                is Filter.Sort -> {
                    val sort = state as? JsonObject ?: return
                    if (sort.isEmpty()) {
                        filter.state = null
                        return
                    }
                    val index = sort["index"]?.asPrimitive()?.intOrNull ?: return
                    if (index !in filter.values.indices) return
                    val ascending = sort["ascending"]?.asPrimitive()?.booleanOrNull ?: true
                    filter.state = Filter.Sort.Selection(index, ascending)
                }
                is Filter.Group<*> -> {
                    val items = filter.state
                    val slots = NameSlots(items.map { (it as? Filter<*>)?.name.orEmpty() })
                    (state as? JsonArray)?.forEach { element ->
                        val item = element as? JsonObject ?: return@forEach
                        val name = item["name"]?.asPrimitive()?.contentOrNull ?: return@forEach
                        val itemState = item["state"]?.asPrimitive()
                        val slot = slots.next(name) { (items[it] as? Filter<*>).holdsGroupState(itemState) }
                        when (val groupFilter = slot?.let { items[it] }) {
                            is Filter.CheckBox -> itemState?.booleanOrNull?.let { groupFilter.state = it }
                            is Filter.TriState ->
                                itemState?.intOrNull?.takeIf { it in 0..2 }?.let { groupFilter.state = it }
                            else -> Unit
                        }
                    }
                }
                else -> Unit
            }
        }

        private fun selectOptionName(filter: Filter.Select<*>, index: Int): String? =
            filter.values.getOrNull(index)?.toString()

        private fun selectIndex(filter: Filter.Select<*>, entry: JsonObject, state: JsonElement): Int? {
            val savedIndex = state.asPrimitive()?.intOrNull?.takeIf { it in filter.values.indices }
            val savedName = entry["value"]?.asPrimitive()?.contentOrNull ?: return savedIndex
            if (savedIndex != null && filter.values[savedIndex].toString() == savedName) return savedIndex
            val byName = filter.values.indexOfFirst { it.toString() == savedName }
            val sameOptionCount = entry["options"]?.asPrimitive()?.intOrNull == filter.values.size
            return when {
                byName >= 0 -> byName
                // Options without their own toString() get a new name every launch.
                IDENTITY_NAME.matches(savedName) -> savedIndex
                // Same number of options under other labels (relabelled or localized).
                sameOptionCount -> savedIndex
                else -> null
            }
        }

        // Only a state the filter can take claims it, so a same-named filter of another kind leaves
        // the slot for the positional fallback.
        private fun Filter<*>.holds(state: JsonElement): Boolean = when (this) {
            is Filter.CheckBox -> state.asPrimitive().isBoolean()
            is Filter.TriState, is Filter.Select<*> -> state.asPrimitive().isInt()
            is Filter.Text -> state.asPrimitive()?.isString == true
            is Filter.Sort -> state is JsonObject
            is Filter.Group<*> -> state is JsonArray
            else -> state is JsonNull
        }

        private fun Filter<*>?.holdsGroupState(state: JsonPrimitive?): Boolean = when (this) {
            is Filter.CheckBox -> state.isBoolean()
            is Filter.TriState -> state.isInt()
            else -> state == null
        }

        private fun JsonPrimitive?.isBoolean() = this != null && !isString && booleanOrNull != null

        private fun JsonPrimitive?.isInt() = this != null && !isString && intOrNull != null

        private val IDENTITY_NAME = Regex("""[\w.$]+@[0-9a-f]+""")

        private fun JsonElement.asPrimitive(): JsonPrimitive? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }

        private class NameSlots(names: List<String>) {
            private val slots = names.withIndex()
                .groupBy({ it.value }, { it.index })
                .mapValues { ArrayDeque(it.value) }

            fun next(name: String, fits: (Int) -> Boolean): Int? {
                val queue = slots[name] ?: return null
                val index = queue.firstOrNull(fits) ?: return null
                queue.remove(index)
                return index
            }

            /** Takes [index] if no entry matched it yet. */
            fun claim(index: Int): Boolean = slots.values.any { it.remove(index) }
        }
    }
}
