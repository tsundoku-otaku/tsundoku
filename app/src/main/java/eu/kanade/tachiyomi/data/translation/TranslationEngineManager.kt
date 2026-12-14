package eu.kanade.tachiyomi.data.translation

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.translation.engine.CustomHttpTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.DeepLTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.DeepSeekTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.GeminiTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.GoogleTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.GoogleTranslateScraperEngine
import eu.kanade.tachiyomi.data.translation.engine.HuggingFaceTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.LibreTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.NvidiaNimTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.OllamaTranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.OpenAITranslateEngine
import eu.kanade.tachiyomi.data.translation.engine.SystranTranslateEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import tachiyomi.domain.translation.model.TranslationEngine
import tachiyomi.domain.translation.service.TranslationPreferences

/**
 * Manager for translation engines.
 * Provides access to available engines and manages the selected engine.
 */
@Inject
@SingleIn(AppScope::class)
class TranslationEngineManager(
    private val context: Context,
    private val preferences: TranslationPreferences,
    private val networkHelper: NetworkHelper,
) {
    /**
     * List of all available translation engines.
     */
    val engines: List<TranslationEngine> by lazy {
        listOf(
            LibreTranslateEngine(networkHelper, preferences), // Free, open-source
            OpenAITranslateEngine(networkHelper, preferences), // Paid, high quality
            NvidiaNimTranslateEngine(networkHelper, preferences), // OpenAI-compatible NIM endpoint
            DeepSeekTranslateEngine(networkHelper, preferences), // Paid, affordable
            OllamaTranslateEngine(preferences), // Local AI, free
            HuggingFaceTranslateEngine(networkHelper), // Free, limited languages
            SystranTranslateEngine(networkHelper, preferences), // Paid, enterprise quality
            DeepLTranslateEngine(networkHelper, preferences), // Paid, high quality
            GoogleTranslateEngine(networkHelper, preferences), // Paid, comprehensive
            GeminiTranslateEngine(networkHelper, preferences), // Paid, Google AI
            GoogleTranslateScraperEngine(networkHelper), // Free, scraper
            CustomHttpTranslateEngine(networkHelper, preferences), // Custom HTTP endpoint
        )
    }

    /**
     * Get the currently selected translation engine.
     */
    fun getSelectedEngine(): TranslationEngine {
        val selectedId = preferences.selectedEngineId().get()
        return engines.find { it.id == selectedId } ?: engines.first()
    }

    /**
     * Get an engine by its ID.
     */
    fun getEngineById(id: Long): TranslationEngine? {
        return engines.find { it.id == id }
    }

    /**
     * Set the selected translation engine.
     */
    fun setSelectedEngine(engine: TranslationEngine) {
        preferences.selectedEngineId().set(engine.id)
    }

    /**
     * Get engines that work offline (no rate limiting needed).
     */
    fun getOfflineEngines(): List<TranslationEngine> {
        return engines.filter { it.isOffline }
    }

    /**
     * Get engines that require rate limiting.
     */
    fun getRateLimitedEngines(): List<TranslationEngine> {
        return engines.filter { it.isRateLimited }
    }

    /**
     * Check if the selected engine requires rate limiting.
     */
    fun selectedEngineRequiresRateLimit(): Boolean {
        return getSelectedEngine().isRateLimited
    }

    /**
     * Get the currently configured engine, or null if not configured.
     */
    fun getEngine(): TranslationEngine? {
        val engine = getSelectedEngine()
        return if (engine.isConfigured()) engine else null
    }

    /**
     * Get supported languages for the selected engine.
     */
    fun getSupportedLanguages(): List<Pair<String, String>> {
        return getSelectedEngine().supportedLanguages
    }

    /**
     * Engine IDs for reference.
     */
    companion object {
        const val ENGINE_GOOGLE_ML_KIT = 0L
        const val ENGINE_LIBRE_TRANSLATE = 1L
        const val ENGINE_OPENAI = 2L
        const val ENGINE_DEEPSEEK = 3L
        const val ENGINE_OLLAMA = 4L
        const val ENGINE_SYSTRAN = 5L
        const val ENGINE_DEEPL = 6L
        const val ENGINE_GOOGLE = 7L
        const val ENGINE_GEMINI = 8L
        const val ENGINE_NVIDIA_NIM = 11L
    }
}
