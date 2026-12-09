@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.PrefsHorizontalPadding
import eu.kanade.presentation.more.settings.widget.PrefsVerticalPadding
import eu.kanade.presentation.more.settings.widget.TitleFontSize
import eu.kanade.tachiyomi.data.translation.TranslationEngineManager
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.domain.translation.model.TranslationResult
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.domain.translation.service.TranslationPromptDefaults
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.components.BaseSliderItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsTranslationScreen : SearchableSettings {

    override val supportsReset: Boolean get() = true

    @Composable
    override fun getAdditionalResetPreferences(): List<tachiyomi.core.common.preference.Preference<*>> {
        val context = LocalContext.current
        val prefs = remember { context.appGraph.translationPreferences }
        return listOf(
            prefs.rateLimitDelayMs(),
            prefs.translationTimeoutMs(),
            prefs.maxParallelTranslations(),
        )
    }

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = TDMR.strings.pref_category_translation

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val translationPreferences = remember { context.appGraph.translationPreferences }
        val engineManager = remember { context.appGraph.translationEngineManager }
        val translationService = remember { context.appGraph.translationService }
        val navigator = LocalNavigator.currentOrThrow

        val progress by translationService.progressState.collectAsState()
        val isPaused by translationService.isPaused.collectAsState()
        val queueStatusText = when {
            progress.isCancelling -> stringResource(MR.strings.pref_translation_status_cancelling)
            progress.isRunning && isPaused -> stringResource(
                MR.strings.pref_translation_status_paused,
                progress.completedChapters,
                progress.totalChapters,
            )
            progress.isRunning -> stringResource(
                MR.strings.pref_translation_status_translating,
                progress.currentChapterName ?: "...",
                "",
                progress.completedChapters,
                progress.totalChapters,
            )
            else -> stringResource(MR.strings.pref_translation_status_idle)
        }

        return listOf(
            getGeneralGroup(translationPreferences, engineManager),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_translation_queue),
                preferenceItems = listOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_translation_queue),
                        subtitle = queueStatusText,
                        onClick = {
                            navigator.push(eu.kanade.tachiyomi.ui.download.DownloadQueueScreen(initialTab = 2))
                        },
                    ),
                ),
            ),
            getRateLimitGroup(translationPreferences),
        ) + getEngineConfigGroups(translationPreferences, engineManager)
    }

    @Composable
    private fun getGeneralGroup(
        prefs: TranslationPreferences,
        engineManager: TranslationEngineManager,
    ): Preference.PreferenceGroup {
        val enabled by prefs.translationEnabled().collectAsState()
        val selectedEngineId by prefs.selectedEngineId().collectAsState()
        val sourceLanguage by prefs.sourceLanguage().collectAsState()
        val targetLanguage by prefs.targetLanguage().collectAsState()
        val anchoringEnabled by prefs.contextualAnchoringEnabled().collectAsState()

        val engines = engineManager.engines
        val engineEntries = engines.associate { it.id.toString() to it.name }.toMap()

        val selectedEngine = engines.find { it.id == selectedEngineId } ?: engines.first()
        val languageEntries = selectedEngine.supportedLanguages.associate { it.first to it.second }.toMap()

        return Preference.PreferenceGroup(
            title = stringResource(TDMR.strings.pref_translation_general),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.translationEnabled(),
                    title = stringResource(TDMR.strings.pref_translation_enabled),
                    subtitle = stringResource(TDMR.strings.pref_translation_enabled_summary),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = prefs.selectedEngineId(),
                    title = stringResource(TDMR.strings.pref_translation_engine),
                    subtitle =
                    selectedEngine.name +
                        if (selectedEngine.isOffline) {
                            stringResource(
                                MR.strings.pref_translation_offline_suffix,
                            )
                        } else {
                            ""
                        },
                    entries = engineEntries.mapKeys { it.key.toLong() }.toMap(),
                    visible = enabled,
                ),
                Preference.PreferenceItem.BasicListPreference(
                    value = sourceLanguage,
                    title = stringResource(TDMR.strings.pref_translation_source_language),
                    subtitle = languageEntries[sourceLanguage] ?: sourceLanguage,
                    entries = languageEntries,
                    onValueChanged = { newValue ->
                        prefs.sourceLanguage().set(newValue)
                        true
                    },
                    visible = enabled,
                ),
                Preference.PreferenceItem.BasicListPreference(
                    value = targetLanguage,
                    title = stringResource(TDMR.strings.pref_translation_target_language),
                    subtitle = languageEntries[targetLanguage] ?: targetLanguage,
                    entries = languageEntries.filterKeys { it != "auto" }.toMap(),
                    onValueChanged = { newValue ->
                        prefs.targetLanguage().set(newValue)
                        true
                    },
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.autoDownloadBeforeTranslate(),
                    title = stringResource(TDMR.strings.pref_translation_auto_download),
                    subtitle = stringResource(TDMR.strings.pref_translation_auto_download_summary),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.autoTranslateDownloads(),
                    title = stringResource(TDMR.strings.pref_translation_auto_translate),
                    subtitle = stringResource(TDMR.strings.pref_translation_auto_translate_summary),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.replaceTitle(),
                    title = stringResource(MR.strings.pref_translation_replace_title),
                    subtitle = stringResource(MR.strings.pref_translation_replace_title_desc),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.saveTranslatedTitleAsAlternative(),
                    title = stringResource(MR.strings.pref_translation_save_alt_titles),
                    subtitle = stringResource(MR.strings.pref_translation_save_alt_titles_desc),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.translateTags(),
                    title = stringResource(MR.strings.pref_translation_translate_tags),
                    subtitle = stringResource(MR.strings.pref_translation_translate_tags_desc),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.smartAutoTranslate(),
                    title = stringResource(MR.strings.pref_translation_smart_auto),
                    subtitle = stringResource(MR.strings.pref_translation_smart_auto_desc),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SliderPreference(
                    preference = prefs.translationChunkSize(),
                    valueRange = 1..500,
                    title = stringResource(MR.strings.pref_translation_chunk_size),
                    subtitle = stringResource(MR.strings.pref_translation_chunk_paragraphs_rec),
                    valueText = { "$it ${stringResource(MR.strings.pref_translation_chunk_paragraphs)}" },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = prefs.contextualAnchoringEnabled(),
                    title = stringResource(MR.strings.pref_translation_contextual_anchoring),
                    subtitle = stringResource(MR.strings.pref_translation_contextual_anchoring_desc),
                    visible = enabled,
                ),
                Preference.PreferenceItem.SliderPreference(
                    preference = prefs.contextualAnchoringParagraphs(),
                    valueRange = 1..10,
                    title = stringResource(MR.strings.pref_translation_contextual_anchoring_paragraphs),
                    subtitle = stringResource(MR.strings.pref_translation_contextual_anchoring_paragraphs_desc),
                    visible = anchoringEnabled && enabled,
                ),
            ),
        )
    }

    @Composable
    private fun getRateLimitGroup(
        prefs: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val timeoutMs by prefs.translationTimeoutMs().collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(TDMR.strings.pref_translation_rate_limit),
            preferenceItems = listOf(
                Preference.PreferenceItem.SliderPreference(
                    preference = prefs.rateLimitDelayMs(),
                    valueRange = 500..10000,
                    title = stringResource(TDMR.strings.pref_translation_rate_limit_delay),
                    subtitle = stringResource(TDMR.strings.pref_translation_rate_limit_delay_summary),
                    valueText = { "${it}ms" },
                ),
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(TDMR.strings.pref_translation_timeout),
                ) {
                    BaseSliderItem(
                        value = (timeoutMs / 1000).toInt(),
                        valueRange = 30..300,
                        title = stringResource(TDMR.strings.pref_translation_timeout),
                        subtitle = stringResource(TDMR.strings.pref_translation_timeout_summary),
                        valueString = "${timeoutMs / 1000}s",
                        onChange = { prefs.translationTimeoutMs().set(it.toLong() * 1000) },
                        titleStyle = MaterialTheme.typography.titleLarge.copy(fontSize = TitleFontSize),
                        modifier = Modifier.padding(
                            horizontal = PrefsHorizontalPadding,
                            vertical = PrefsVerticalPadding,
                        ),
                    )
                },
                Preference.PreferenceItem.SliderPreference(
                    preference = prefs.maxParallelTranslations(),
                    valueRange = 1..10,
                    title = stringResource(TDMR.strings.pref_translation_max_parallel),
                    subtitle = stringResource(TDMR.strings.pref_translation_max_parallel_summary),
                ),
            ),
        )
    }

    @Composable
    private fun getEngineConfigGroups(
        prefs: TranslationPreferences,
        engineManager: TranslationEngineManager,
    ): List<Preference.PreferenceGroup> {
        val sourceLanguage by prefs.sourceLanguage().collectAsState()
        val targetLanguage by prefs.targetLanguage().collectAsState()
        val scope = rememberCoroutineScope()

        // Per-engine test state
        val testResults = remember { mutableMapOf<Long, String>() }
        var testingEngineId by remember { mutableStateOf<Long?>(null) }

        // Collect all preference states
        val openAiKey by prefs.openAiApiKey().collectAsState()
        val openAiModel by prefs.openAiModel().collectAsState()
        val nvidiaNimBaseUrl by prefs.nvidiaNimBaseUrl().collectAsState()
        val nvidiaNimApiKey by prefs.nvidiaNimApiKey().collectAsState()
        val nvidiaNimModel by prefs.nvidiaNimModel().collectAsState()
        val deepSeekKey by prefs.deepSeekApiKey().collectAsState()
        val deepSeekModel by prefs.deepSeekModel().collectAsState()
        val systranKey by prefs.systranApiKey().collectAsState()
        val deepLKey by prefs.deepLApiKey().collectAsState()
        val googleKey by prefs.googleApiKey().collectAsState()
        val libreTranslateUrl by prefs.libreTranslateUrl().collectAsState()
        val libreTranslateKey by prefs.libreTranslateApiKey().collectAsState()
        val ollamaUrl by prefs.ollamaUrl().collectAsState()
        val ollamaModel by prefs.ollamaModel().collectAsState()
        val customHttpUrl by prefs.customHttpUrl().collectAsState()
        val customHttpApiKey by prefs.customHttpApiKey().collectAsState()
        val customHttpResponsePath by prefs.customHttpResponsePath().collectAsState()
        val geminiKey by prefs.geminiApiKey().collectAsState()
        val geminiModel by prefs.geminiModel().collectAsState()

        // Pre-resolve strings for non-composable testButton function
        val testEngineFormat = stringResource(MR.strings.pref_translation_test_engine)
        val testingStr = stringResource(MR.strings.pref_translation_testing)
        val testSendStr = stringResource(MR.strings.pref_translation_test_send)
        val testTextStr = stringResource(MR.strings.pref_translation_test_text)
        val modelTitle = stringResource(TDMR.strings.pref_translation_model)
        val loadModelsStr = stringResource(TDMR.strings.pref_translation_load_models)
        val loadModelsSummaryStr = stringResource(TDMR.strings.pref_translation_load_models_summary)
        val loadingModelsStr = stringResource(TDMR.strings.pref_translation_loading_models)
        val noModelsStr = stringResource(TDMR.strings.pref_translation_no_models)
        val chooseModelStr = stringResource(TDMR.strings.pref_translation_choose_model)
        val modelsFoundFormat = stringResource(TDMR.strings.pref_translation_models_found)

        val defaultStr = stringResource(MR.strings.label_default)
        val offStr = stringResource(MR.strings.off)
        val onStr = stringResource(MR.strings.on)

        fun thinkingEntries(values: List<String>): Map<String, String> =
            mapOf("" to defaultStr) + values.associateWith {
                when (it) {
                    "off" -> offStr
                    "on" -> onStr
                    else -> it
                }
            }

        val modelLists = remember { mutableStateMapOf<Long, Pair<String, List<String>>>() }
        val modelListErrors = remember { mutableStateMapOf<Long, Pair<String, String>>() }
        var loadingModelsEngineId by remember { mutableStateOf<Long?>(null) }

        fun modelPicker(
            engine: tachiyomi.domain.translation.model.TranslationEngine,
            modelPref: tachiyomi.core.common.preference.Preference<String>,
            currentModel: String,
            configKey: String,
        ): List<Preference.PreferenceItem<out Any, out Any>> {
            val engineId = engine.id
            val models = modelLists[engineId]?.takeIf { it.first == configKey }?.second.orEmpty()
            val error = modelListErrors[engineId]?.takeIf { it.first == configKey }?.second
            val loadItem = Preference.PreferenceItem.TextPreference(
                title = loadModelsStr,
                subtitle = when {
                    loadingModelsEngineId == engineId -> loadingModelsStr
                    error != null -> error
                    else -> loadModelsSummaryStr
                },
                onClick = onClick@{
                    // Settings items can't be disabled here, so a tap during a load is ignored
                    if (loadingModelsEngineId != null) return@onClick
                    loadingModelsEngineId = engineId
                    modelListErrors.remove(engineId)
                    scope.launch {
                        try {
                            val loaded = engine.listModels()
                            if (loaded.isEmpty()) {
                                modelLists.remove(engineId)
                                modelListErrors[engineId] = configKey to "✗ $noModelsStr"
                            } else {
                                modelLists[engineId] = configKey to loaded
                            }
                        } catch (e: Exception) {
                            modelListErrors[engineId] = configKey to "✗ ${e.message ?: e.javaClass.simpleName}"
                        } finally {
                            loadingModelsEngineId = null
                        }
                    }
                },
            )
            if (models.isEmpty()) return listOf(loadItem)
            val entries = (models + currentModel).filter { it.isNotBlank() }.distinct().associateWith { it }
            return listOf(
                Preference.PreferenceItem.BasicListPreference(
                    value = currentModel,
                    entries = entries,
                    title = chooseModelStr,
                    subtitle = modelsFoundFormat.format(models.size),
                    onValueChanged = { modelPref.set(it) },
                ),
                loadItem,
            )
        }

        fun testButton(engine: tachiyomi.domain.translation.model.TranslationEngine): Preference.PreferenceItem.TextPreference {
            val engineId = engine.id
            val engineConfigured = engine.isConfigured()
            return Preference.PreferenceItem.TextPreference(
                title = testEngineFormat.format(engine.name),
                subtitle = when {
                    testingEngineId == engineId -> testingStr
                    testResults.containsKey(engineId) -> testResults[engineId]!!
                    !engineConfigured -> "Not configured"
                    else -> testSendStr
                },
                onClick = {
                    if (testingEngineId == null && engineConfigured) {
                        testingEngineId = engineId
                        testResults.remove(engineId)
                        scope.launch {
                            try {
                                val result = engine.translate(
                                    listOf(testTextStr),
                                    sourceLanguage,
                                    targetLanguage,
                                )
                                testResults[engineId] = when (result) {
                                    is TranslationResult.Success ->
                                        "✓ ${result.translatedTexts.joinToString(" | ")}"
                                    is TranslationResult.Error ->
                                        "✗ ${result.message}"
                                }
                            } catch (e: Exception) {
                                testResults[engineId] = "✗ ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                testingEngineId = null
                            }
                        }
                    }
                },
            )
        }

        return listOf(
            // OpenAI
            Preference.PreferenceGroup(
                title = "OpenAI",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.openAiApiKey(),
                        title = stringResource(TDMR.strings.pref_translation_openai_key),
                        subtitle = if (openAiKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.openAiModel(),
                        title = modelTitle,
                        subtitle = openAiModel.ifBlank { stringResource(TDMR.strings.not_set) },
                    ),
                    *modelPicker(
                        engineManager.getEngineById(TranslationEngineManager.ENGINE_OPENAI)!!,
                        prefs.openAiModel(),
                        openAiModel,
                        openAiKey,
                    ).toTypedArray(),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.openAiReasoningEffort(),
                        title = stringResource(TDMR.strings.pref_translation_reasoning_effort),
                        entries = thinkingEntries(listOf("none", "minimal", "low", "medium", "high")),
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.openAiSystemPrompt(),
                        title = stringResource(MR.strings.pref_translation_system_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_system_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT,
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.openAiUserPrompt(),
                        title = stringResource(MR.strings.pref_translation_user_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_user_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_USER_PROMPT,
                    ),
                    testButton(engineManager.engines.first { it.name.contains("OpenAI") }),
                ),
            ),
            // NVIDIA NIM
            Preference.PreferenceGroup(
                title = "NVIDIA NIM",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.nvidiaNimBaseUrl(),
                        title = stringResource(MR.strings.pref_translation_api_url),
                        subtitle = if (nvidiaNimBaseUrl.isNotBlank()) {
                            nvidiaNimBaseUrl
                        } else {
                            stringResource(
                                TDMR.strings.not_set,
                            )
                        },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.nvidiaNimApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (nvidiaNimApiKey.isNotBlank()) {
                            "••••••••"
                        } else {
                            stringResource(
                                TDMR.strings.not_set,
                            )
                        },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.nvidiaNimModel(),
                        title = modelTitle,
                        subtitle = nvidiaNimModel.ifBlank { stringResource(TDMR.strings.not_set) },
                    ),
                    *modelPicker(
                        engineManager.getEngineById(TranslationEngineManager.ENGINE_NVIDIA_NIM)!!,
                        prefs.nvidiaNimModel(),
                        nvidiaNimModel,
                        "$nvidiaNimBaseUrl|$nvidiaNimApiKey",
                    ).toTypedArray(),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.nvidiaNimSystemPrompt(),
                        title = stringResource(MR.strings.pref_translation_system_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_system_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT,
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.nvidiaNimUserPrompt(),
                        title = stringResource(MR.strings.pref_translation_user_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_user_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_USER_PROMPT,
                    ),
                    testButton(engineManager.getEngineById(TranslationEngineManager.ENGINE_NVIDIA_NIM)!!),
                ),
            ),
            // DeepSeek
            Preference.PreferenceGroup(
                title = "DeepSeek",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.deepSeekApiKey(),
                        title = stringResource(TDMR.strings.pref_translation_deepseek_key),
                        subtitle = if (deepSeekKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.deepSeekModel(),
                        title = modelTitle,
                        subtitle = deepSeekModel.ifBlank { stringResource(TDMR.strings.not_set) },
                    ),
                    *modelPicker(
                        engineManager.getEngineById(TranslationEngineManager.ENGINE_DEEPSEEK)!!,
                        prefs.deepSeekModel(),
                        deepSeekModel,
                        deepSeekKey,
                    ).toTypedArray(),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = prefs.deepSeekThinking(),
                        title = stringResource(TDMR.strings.pref_translation_thinking),
                        subtitle = stringResource(TDMR.strings.pref_translation_thinking_summary),
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.deepSeekSystemPrompt(),
                        title = stringResource(MR.strings.pref_translation_system_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_system_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT,
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.deepSeekUserPrompt(),
                        title = stringResource(MR.strings.pref_translation_user_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_user_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_USER_PROMPT,
                    ),
                    testButton(engineManager.engines.first { it.name.contains("DeepSeek") }),
                ),
            ),
            // DeepL
            Preference.PreferenceGroup(
                title = "DeepL",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.deepLApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (deepLKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    testButton(engineManager.engines.first { it.name.contains("DeepL") }),
                ),
            ),
            // SYSTRAN
            Preference.PreferenceGroup(
                title = "SYSTRAN",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.systranApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (systranKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    testButton(engineManager.engines.first { it.name.contains("SYSTRAN") }),
                ),
            ),
            // Google Translate (Paid)
            Preference.PreferenceGroup(
                title = "Google Translate",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.googleApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (googleKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    testButton(engineManager.engines.first { it.name == "Google Translate" }),
                ),
            ),
            // Google Translate Free (Scraper)
            Preference.PreferenceGroup(
                title = "Google Translate (Free)",
                preferenceItems = listOf(
                    testButton(engineManager.engines.first { it.name.contains("Scraper") }),
                ),
            ),
            // Gemini (Google AI)
            Preference.PreferenceGroup(
                title = "Gemini (Google AI)",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.geminiApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (geminiKey.isNotBlank()) "••••••••" else stringResource(TDMR.strings.not_set),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.geminiModel(),
                        title = modelTitle,
                        subtitle = geminiModel.ifBlank { stringResource(TDMR.strings.not_set) },
                    ),
                    *modelPicker(
                        engineManager.getEngineById(TranslationEngineManager.ENGINE_GEMINI)!!,
                        prefs.geminiModel(),
                        geminiModel,
                        geminiKey,
                    ).toTypedArray(),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.geminiThinkingLevel(),
                        title = stringResource(TDMR.strings.pref_translation_thinking_level),
                        entries = thinkingEntries(listOf("minimal", "low", "medium", "high")),
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.geminiPrompt(),
                        title = stringResource(MR.strings.pref_translation_custom_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_user_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_COMBINED_PROMPT,
                    ),
                    testButton(engineManager.engines.first { it.name.contains("Gemini") }),
                ),
            ),
            // LibreTranslate
            Preference.PreferenceGroup(
                title = "LibreTranslate",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.libreTranslateUrl(),
                        title = stringResource(TDMR.strings.pref_translation_libretranslate_url),
                        subtitle = libreTranslateUrl,
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.libreTranslateApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (libreTranslateKey.isNotBlank()) {
                            "••••••••"
                        } else {
                            stringResource(
                                TDMR.strings.not_set,
                            )
                        },
                    ),
                    testButton(engineManager.engines.first { it.name.contains("Libre") }),
                ),
            ),
            // Ollama
            Preference.PreferenceGroup(
                title = "Ollama",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.ollamaUrl(),
                        title = stringResource(TDMR.strings.pref_translation_ollama_url),
                        subtitle = ollamaUrl,
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.ollamaModel(),
                        title = stringResource(TDMR.strings.pref_translation_ollama_model),
                        subtitle = ollamaModel,
                    ),
                    *modelPicker(
                        engineManager.getEngineById(TranslationEngineManager.ENGINE_OLLAMA)!!,
                        prefs.ollamaModel(),
                        ollamaModel,
                        ollamaUrl,
                    ).toTypedArray(),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.ollamaThinking(),
                        title = stringResource(TDMR.strings.pref_translation_thinking),
                        entries = thinkingEntries(listOf("off", "on")),
                    ),
                    Preference.PreferenceItem.PromptPreference(
                        preference = prefs.ollamaPrompt(),
                        title = stringResource(MR.strings.pref_translation_custom_prompt),
                        subtitle = stringResource(MR.strings.pref_translation_user_prompt_desc),
                        defaultValue = TranslationPromptDefaults.DEFAULT_COMBINED_PROMPT,
                    ),
                    testButton(engineManager.engines.first { it.name.contains("Ollama") }),
                ),
            ),
            // HuggingFace
            Preference.PreferenceGroup(
                title = "HuggingFace",
                preferenceItems = listOf(
                    testButton(engineManager.engines.first { it.name.contains("Hugging") }),
                ),
            ),
            // Custom HTTP
            Preference.PreferenceGroup(
                title = "Custom HTTP",
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.customHttpUrl(),
                        title = stringResource(MR.strings.pref_translation_api_url),
                        subtitle = if (customHttpUrl.isNotBlank()) {
                            customHttpUrl
                        } else {
                            stringResource(
                                TDMR.strings.not_set,
                            )
                        },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.customHttpApiKey(),
                        title = stringResource(MR.strings.pref_translation_api_key),
                        subtitle = if (customHttpApiKey.isNotBlank()) {
                            "••••••••"
                        } else {
                            stringResource(
                                TDMR.strings.not_set,
                            )
                        },
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.customHttpMethod(),
                        title = stringResource(MR.strings.pref_translation_request_method),
                        entries = mapOf(
                            "POST" to "POST",
                            "GET" to "GET",
                        ),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.customHttpHeaders(),
                        title = stringResource(MR.strings.pref_translation_custom_headers),
                        subtitle = stringResource(MR.strings.pref_translation_custom_headers_desc),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.customHttpRequestTemplate(),
                        title = stringResource(MR.strings.pref_translation_request_template),
                        subtitle = stringResource(MR.strings.pref_translation_request_template_desc),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.customHttpResponsePath(),
                        title = stringResource(MR.strings.pref_translation_response_path),
                        subtitle = customHttpResponsePath.ifBlank { "translatedText" },
                    ),
                    testButton(engineManager.engines.first { it.name.contains("Custom") }),
                ),
            ),
        )
    }
}
