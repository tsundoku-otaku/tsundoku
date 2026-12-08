package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.source.custom.CustomNovelSource
import mihon.app.di.appGraph
import tachiyomi.domain.source.model.StubSource
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

fun Source.getNameForMangaInfo(): String {
    val preferences = Injekt.get<Context>().appGraph.sourcePreferences
    val enabledLanguages = preferences.enabledLanguages.get()
        .filterNot { it in listOf("all", "other") }
    val hasOneActiveLanguages = enabledLanguages.size == 1
    val isInEnabledLanguages = lang in enabledLanguages
    return when {
        // For edge cases where user disables a source they got manga of in their library.
        hasOneActiveLanguages && !isInEnabledLanguages -> toString()
        // Hide the language tag when only one language is used, but keep the type tag.
        hasOneActiveLanguages && isInEnabledLanguages -> nameWithTypeTag()
        else -> toString()
    }
}

fun Source.isLocalOrStub(): Boolean = isLocal() || id == LocalNovelSource.ID || this is StubSource

enum class SourceTypeTag(val label: String) {
    JS("JS"),
    CUSTOM("Custom"),
}

// A stub carries the marker it was registered with; deriving it from isNovelSource is wrong
// because novel sources also ship as Kotlin extensions.
fun Source.typeTag(): SourceTypeTag? = when {
    this is CustomNovelSource -> SourceTypeTag.CUSTOM
    this is JsSource -> SourceTypeTag.JS
    this is StubSource && isJsSource -> SourceTypeTag.JS
    else -> null
}

fun Source.nameWithTypeTag(): String = typeTag()?.let { "$name (${it.label})" } ?: name

// Custom and local sources have no language toggle of their own (local reports "other"), so they
// are never filtered out.
fun <T : Source> List<T>.filterEnabledLanguages(
    preferences: SourcePreferences = Injekt.get<Context>().appGraph.sourcePreferences,
): List<T> {
    val enabledLanguages = preferences.enabledLanguages.get()
    return filter { it is CustomNovelSource || it.isLocal() || it.lang in enabledLanguages }
}

fun <T : Source> List<T>.filterUserEnabled(
    preferences: SourcePreferences = Injekt.get<Context>().appGraph.sourcePreferences,
): List<T> {
    val disabledSources = preferences.disabledSources.get()
    return filterEnabledLanguages(preferences).filter {
        it is CustomNovelSource || it.isLocal() ||
            "${it.id}" !in disabledSources
    }
}
