package tachiyomi.domain.translation.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Preferences for translation services.
 */
@Inject
@SingleIn(AppScope::class)
class TranslationPreferences(
    private val preferenceStore: PreferenceStore,
) {
    /**
     * Whether translation is enabled.
     */
    fun translationEnabled() = preferenceStore.getBoolean(
        "translation_enabled",
        false,
    )

    /**
     * Selected translation engine ID.
     */
    fun selectedEngineId() = preferenceStore.getLong(
        "translation_engine_id",
        0L, // Default to first engine (usually Google ML Kit)
    )

    /**
     * Source language code for translation.
     */
    fun sourceLanguage() = preferenceStore.getString(
        "translation_source_language",
        "auto",
    )

    /**
     * Target language code for translation.
     */
    fun targetLanguage() = preferenceStore.getString(
        "translation_target_language",
        "en",
    )

    /**
     * Delay between translation requests in milliseconds (for rate-limited engines).
     */
    fun rateLimitDelayMs() = preferenceStore.getInt(
        "translation_rate_limit_delay",
        3000, // 3 seconds default
    )

    /**
     * Whether to auto-download chapters before translating.
     */
    fun autoDownloadBeforeTranslate() = preferenceStore.getBoolean(
        "translation_auto_download",
        true,
    )

    /**
     * Whether to auto-translate downloaded chapters.
     */
    fun autoTranslateDownloads() = preferenceStore.getBoolean(
        "translation_auto_translate_downloads",
        false,
    )

    /**
     * Smart auto-translate: skip translation if detected language matches target.
     * Consolidated from ReaderPreferences.autoTranslate (pref_auto_translate).
     */
    fun smartAutoTranslate() = preferenceStore.getBoolean(
        "pref_auto_translate",
        false,
    )

    /**
     * Chapter count threshold to show rate limit warning.
     */
    fun rateLimitWarningThreshold() = preferenceStore.getInt(
        "translation_rate_limit_warning_threshold",
        10,
    )

    /**
     * Whether to bypass the rate limit warning.
     */
    fun bypassRateLimitWarning() = preferenceStore.getBoolean(
        "translation_bypass_rate_limit_warning",
        false,
    )

    /**
     * Maximum parallel translation tasks for offline engines.
     */
    fun maxParallelTranslations() = preferenceStore.getInt(
        "translation_max_parallel",
        3,
    )

    // API Keys for various services

    /**
     * OpenAI API key.
     */
    fun openAiApiKey() = secret(Secret.OPENAI_API_KEY, "")

    fun openAiModel() = preferenceStore.getString(
        "translation_openai_model",
        "gpt-6-luna",
    )

    fun openAiReasoningEffort() = preferenceStore.getString(
        "translation_openai_reasoning_effort",
        "",
    )

    /**
     * NVIDIA NIM base URL.
     */
    fun nvidiaNimBaseUrl() = secret(Secret.NVIDIA_NIM_BASE_URL, "http://localhost:8000")

    /**
     * NVIDIA NIM API key (optional).
     */
    fun nvidiaNimApiKey() = secret(Secret.NVIDIA_NIM_API_KEY, "")

    /**
     * NVIDIA NIM model name.
     */
    fun nvidiaNimModel() = preferenceStore.getString(
        "translation_nvidia_nim_model",
        "",
    )

    /**
     * Custom system prompt for NVIDIA NIM models. Blank means use [TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT].
     * Supports {SOURCE_LANG} and {TARGET_LANG} placeholders.
     */
    fun nvidiaNimSystemPrompt() = preferenceStore.getString(
        "translation_nvidia_nim_system_prompt",
        "",
    )

    /**
     * Custom user prompt template for NVIDIA NIM models. Blank means use [TranslationPromptDefaults.DEFAULT_USER_PROMPT].
     * Supports {SOURCE_LANG}, {TARGET_LANG}, and {TEXT} placeholders.
     */
    fun nvidiaNimUserPrompt() = preferenceStore.getString(
        "translation_nvidia_nim_user_prompt",
        "",
    )

    /**
     * DeepSeek API key.
     */
    fun deepSeekApiKey() = secret(Secret.DEEPSEEK_API_KEY, "")

    fun deepSeekModel() = preferenceStore.getString(
        "translation_deepseek_model",
        "deepseek-flash",
    )

    fun deepSeekThinking() = preferenceStore.getBoolean(
        "translation_deepseek_thinking",
        false,
    )

    /**
     * Custom system prompt for DeepSeek models. Blank means use [TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT].
     * Supports {SOURCE_LANG} and {TARGET_LANG} placeholders.
     */
    fun deepSeekSystemPrompt() = preferenceStore.getString(
        "translation_deepseek_system_prompt",
        "",
    )

    /**
     * Custom user prompt template for DeepSeek models. Blank means use [TranslationPromptDefaults.DEFAULT_USER_PROMPT].
     * Supports {SOURCE_LANG}, {TARGET_LANG}, and {TEXT} placeholders.
     */
    fun deepSeekUserPrompt() = preferenceStore.getString(
        "translation_deepseek_user_prompt",
        "",
    )

    /**
     * LibreTranslate server URL.
     */
    fun libreTranslateUrl() = secret(Secret.LIBRETRANSLATE_URL, "https://libretranslate.com/translate")

    /**
     * LibreTranslate API key (optional).
     */
    fun libreTranslateApiKey() = secret(Secret.LIBRETRANSLATE_API_KEY, "")

    /**
     * SYSTRAN API key.
     */
    fun systranApiKey() = secret(Secret.SYSTRAN_API_KEY, "")

    /**
     * DeepL API key.
     */
    fun deepLApiKey() = secret(Secret.DEEPL_API_KEY, "")

    /**
     * Google Cloud Translation API key.
     */
    fun googleApiKey() = secret(Secret.GOOGLE_API_KEY, "")

    /**
     * Ollama server URL for local AI translation.
     */
    fun ollamaUrl() = secret(Secret.OLLAMA_URL, "http://localhost:11434")

    /**
     * Ollama model name.
     */
    fun ollamaThinking() = preferenceStore.getString(
        "translation_ollama_thinking",
        "",
    )

    fun ollamaModel() = preferenceStore.getString(
        "translation_ollama_model",
        "llama3",
    )

    /**
     * Custom prompt template for Ollama. Blank means use [TranslationPromptDefaults.DEFAULT_COMBINED_PROMPT].
     * Supports {SOURCE_LANG}, {TARGET_LANG}, and {TEXT} placeholders.
     */
    fun ollamaPrompt() = preferenceStore.getString(
        "translation_ollama_prompt",
        "",
    )

    /**
     * Custom system prompt for OpenAI/GPT models. Blank means use [TranslationPromptDefaults.DEFAULT_SYSTEM_PROMPT].
     * Supports {SOURCE_LANG} and {TARGET_LANG} placeholders.
     */
    fun openAiSystemPrompt() = preferenceStore.getString(
        "translation_openai_system_prompt",
        "",
    )

    /**
     * Custom user prompt template for OpenAI/GPT models. Blank means use [TranslationPromptDefaults.DEFAULT_USER_PROMPT].
     * Supports {SOURCE_LANG}, {TARGET_LANG}, and {TEXT} placeholders.
     */
    fun openAiUserPrompt() = preferenceStore.getString(
        "translation_openai_user_prompt",
        "",
    )

    /**
     * Whether to enable real-time translation while reading.
     */
    fun realTimeTranslation() = preferenceStore.getBoolean(
        "translation_realtime",
        false,
    )

    /**
     * Cache translated content for faster re-reading.
     */
    fun cacheTranslations() = preferenceStore.getBoolean(
        "translation_cache_enabled",
        true,
    )

    /**
     * Translation request timeout in milliseconds.
     * Default is 2 minutes (120000ms).
     */
    fun translationTimeoutMs() = preferenceStore.getLong(
        "translation_timeout_ms",
        120000L, // 2 minutes default
    )

    /**
     * Whether to replace the manga title with the translated title.
     * When enabled, the original title is saved to alternative_titles.
     */
    fun replaceTitle() = preferenceStore.getBoolean(
        "translation_replace_title",
        false,
    )

    /**
     * Whether to translate tags and merge with original tags.
     */
    fun translateTags() = preferenceStore.getBoolean(
        "translation_translate_tags",
        false,
    )

    /**
     * Whether to replace original tags with translated tags instead of merging.
     * When false, translated tags are added to original tags.
     * When true, translated tags replace original tags.
     */
    fun replaceTagsInsteadOfMerge() = preferenceStore.getBoolean(
        "translation_replace_tags",
        false,
    )

    /**
     * Whether to save translated titles to alternative_titles.
     * Useful for keeping track of both original and translated titles.
     */
    fun saveTranslatedTitleAsAlternative() = preferenceStore.getBoolean(
        "translation_save_title_as_alternative",
        true,
    )

    // Custom HTTP Translation Engine Settings

    /**
     * Custom HTTP translation API URL.
     * Should accept POST requests with JSON body.
     */
    fun customHttpUrl() = secret(Secret.CUSTOM_HTTP_URL, "")

    /**
     * Custom HTTP API key (sent in Authorization header).
     */
    fun customHttpApiKey() = secret(Secret.CUSTOM_HTTP_API_KEY, "")

    /**
     * Custom HTTP request method: POST or GET.
     * GET sends no body; placeholders are substituted URL-encoded into the URL.
     */
    fun customHttpMethod() = preferenceStore.getString(
        "translation_custom_http_method",
        "POST",
    )

    /**
     * Custom HTTP extra headers as ;- or newline-separated "Name: Value" pairs.
     * Override the default Content-Type/Authorization headers on name match.
     * {apiKey} in a value is replaced with the configured API key.
     * Example: x-api-key: {apiKey}; Accept: application/json
     */
    fun customHttpHeaders() = secret(Secret.CUSTOM_HTTP_HEADERS, "")

    /**
     * Custom HTTP request template.
     * Use placeholders: {text}, {texts}, {source}, {target}
     * Example: {"q": "{text}", "source": "{source}", "target": "{target}"}
     */
    fun customHttpRequestTemplate() = secret(
        Secret.CUSTOM_HTTP_REQUEST_TEMPLATE,
        """{"q": {texts}, "source": "{source}", "target": "{target}"}""",
    )

    /**
     * Custom HTTP response JSON path for extracting translated text.
     * Use dot notation: translatedText or result.translations[0].text
     */
    fun customHttpResponsePath() = preferenceStore.getString(
        "translation_custom_http_response_path",
        "translatedText",
    )

    /**
     * Maximum chunk size per translation batch (in paragraphs).
     */
    fun translationChunkSize() = preferenceStore.getInt(
        "translation_chunk_size",
        50,
    )

    /**
     * Whether to send previous translated paragraphs as context to LLM engines.
     * This improves translation consistency across chunks by giving the LLM
     * context from the end of the previous chunk.
     */
    fun contextualAnchoringEnabled() = preferenceStore.getBoolean(
        "translation_contextual_anchoring_enabled",
        true,
    )

    /**
     * Number of paragraphs from the end of the previous chunk to send as context.
     * Only applies when contextual anchoring is enabled and the engine is an LLM.
     */
    fun contextualAnchoringParagraphs() = preferenceStore.getInt(
        "translation_contextual_anchoring_paragraphs",
        2,
    )

    // Gemini (Google AI)

    fun geminiApiKey() = secret(Secret.GEMINI_API_KEY, "")

    fun geminiModel() = preferenceStore.getString(
        "translation_gemini_model",
        "gemini-3.6-flash",
    )

    fun geminiThinkingLevel() = preferenceStore.getString(
        "translation_gemini_thinking_level",
        "",
    )

    /**
     * Custom prompt template for Gemini. Blank means use [TranslationPromptDefaults.DEFAULT_COMBINED_PROMPT].
     * Supports {SOURCE_LANG}, {TARGET_LANG}, and {TEXT} placeholders.
     */
    fun geminiPrompt() = preferenceStore.getString(
        "translation_gemini_prompt",
        "",
    )

    private fun secret(secret: Secret, defaultValue: String) = preferenceStore.getString(secret.key, defaultValue)

    // Kept under their plain keys so any app version can restore them, but only backed up
    // with "Include sensitive settings". Server URLs and the request template can embed a key.
    private enum class Secret(val key: String) {
        OPENAI_API_KEY("translation_openai_api_key"),
        NVIDIA_NIM_BASE_URL("translation_nvidia_nim_base_url"),
        NVIDIA_NIM_API_KEY("translation_nvidia_nim_api_key"),
        DEEPSEEK_API_KEY("translation_deepseek_api_key"),
        LIBRETRANSLATE_URL("translation_libretranslate_url"),
        LIBRETRANSLATE_API_KEY("translation_libretranslate_api_key"),
        SYSTRAN_API_KEY("translation_systran_api_key"),
        DEEPL_API_KEY("translation_deepl_api_key"),
        GOOGLE_API_KEY("translation_google_api_key"),
        OLLAMA_URL("translation_ollama_url"),
        CUSTOM_HTTP_URL("translation_custom_http_url"),
        CUSTOM_HTTP_API_KEY("translation_custom_http_api_key"),
        CUSTOM_HTTP_HEADERS("translation_custom_http_headers"),
        CUSTOM_HTTP_REQUEST_TEMPLATE("translation_custom_http_request_template"),
        GEMINI_API_KEY("translation_gemini_api_key"),
    }

    companion object {
        val SECRET_KEYS: Set<String> = Secret.entries.mapTo(HashSet()) { it.key }
    }
}
