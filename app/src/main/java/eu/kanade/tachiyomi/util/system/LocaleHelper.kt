package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.MR
import java.util.Locale

/**
 * Utility class to change the application's language in runtime.
 */
object LocaleHelper {

    /**
     * Sorts by display name, except keeps the "all" (displayed as "Multi") locale at the top.
     */
    val comparator = { a: String, b: String ->
        if (a == "all") {
            -1
        } else if (b == "all") {
            1
        } else {
            getLocalizedDisplayName(a).compareTo(getLocalizedDisplayName(b))
        }
    }

    /**
     * Returns display name of a string language code.
     */
    fun getSourceDisplayName(lang: String?, context: Context): String {
        return when (lang) {
            SourcesViewModel.LAST_USED_KEY -> context.stringResource(MR.strings.last_used_source)
            SourcesViewModel.PINNED_KEY -> context.stringResource(MR.strings.pinned_sources)
            "other" -> context.stringResource(MR.strings.other_source)
            "all" -> context.stringResource(MR.strings.multi_lang)
            else -> getLocalizedDisplayName(lang)
        }
    }

    fun getDisplayName(lang: String): String {
        val normalizedLang = when (lang) {
            "zh-CN" -> "zh-Hans"
            "zh-TW" -> "zh-Hant"
            else -> lang
        }

        return Locale.forLanguageTag(normalizedLang).displayName
    }

    fun getShortDisplayName(lang: String?, uppercase: Boolean = false): String {
        return when (lang) {
            null -> ""
            "es-419" -> "es-la"
            "zh-CN" -> "zh-hans"
            "zh-TW" -> "zh-hant"
            else -> lang
        }
            .let { if (uppercase) it.uppercase(Locale.ENGLISH) else it }
    }

    /**
     * Returns display name of a string language code.
     *
     * @param lang empty for system language
     */
    fun getLocalizedDisplayName(lang: String?): String {
        if (lang == null) {
            return ""
        }

        val locale = when (lang) {
            "" -> LocaleListCompat.getAdjustedDefault()[0]
            "zh-CN" -> Locale.forLanguageTag("zh-Hans")
            "zh-TW" -> Locale.forLanguageTag("zh-Hant")
            else -> Locale.forLanguageTag(lang)
        }
        return locale!!.getDisplayName(locale).replaceFirstChar { it.uppercase(locale) }
    }

    /**
     * Return the default languages enabled for the sources.
     */
    fun getDefaultEnabledLanguages(): Set<String> {
        return setOf("all", "en", Locale.getDefault().language)
    }

    fun syncAppLanguagePreference(context: Context) {
        val tag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        setAppLanguagePreference(context, tag)
    }

    fun setAppLanguagePreference(context: Context, languageTag: String) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.getString(APP_LANGUAGE_KEY, "").orEmpty() == languageTag) return
        prefs.edit { putString(APP_LANGUAGE_KEY, languageTag) }
    }

    private val APP_LANGUAGE_KEY = Preference.privateKey("app_language")

    fun withAppLocale(context: Context): Context {
        val locales = appLocales(context) ?: return context
        val config = Configuration(context.resources.configuration).apply { setLocales(locales) }
        return context.createConfigurationContext(config)
    }

    fun setDefaultAppLocale(context: Context) {
        val locales = appLocales(context) ?: return
        Locale.setDefault(locales[0])
    }

    private fun appLocales(context: Context): LocaleList? {
        val tag = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(APP_LANGUAGE_KEY, "")
            .orEmpty()
        if (tag.isEmpty()) return null
        return LocaleList.forLanguageTags(tag).takeUnless { it.isEmpty }
    }
}

fun Context.withAppLocale(): Context = LocaleHelper.withAppLocale(this)
