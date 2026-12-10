package eu.kanade.tachiyomi.data.translation.engine

import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.translation.model.TranslationResult
import tachiyomi.domain.translation.service.TranslationPreferences

class LlmRequestBodyTest {

    private val prefs = TranslationPreferences(InMemoryPreferenceStore())
    private val requests = mutableListOf<Request>()

    private val networkHelper = mockk<NetworkHelper> {
        every { client } returns OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests += chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    private var responseBody = CHAT_RESPONSE

    private fun sentJson(): JsonObject {
        val buffer = Buffer()
        requests.single().body!!.writeTo(buffer)
        return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
    }

    @Test
    fun `deepseek sends model and disables thinking by default`() = runTest {
        prefs.deepSeekApiKey().set("key")

        val result = DeepSeekTranslateEngine(networkHelper, prefs).translate(listOf("hi"), "en", "fr")

        assertTrue(result is TranslationResult.Success)
        val body = sentJson()
        assertEquals("deepseek-flash", body["model"]!!.jsonPrimitive.content)
        assertEquals("disabled", body["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `deepseek enables thinking when set`() = runTest {
        prefs.deepSeekApiKey().set("key")
        prefs.deepSeekThinking().set(true)

        DeepSeekTranslateEngine(networkHelper, prefs).translate(listOf("hi"), "en", "fr")

        assertEquals("enabled", sentJson()["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `openai sends model and leaves reasoning effort out by default`() = runTest {
        prefs.openAiApiKey().set("key")
        prefs.openAiModel().set("my-model")

        OpenAITranslateEngine(networkHelper, prefs).translate(listOf("hi"), "en", "fr")

        val body = sentJson()
        assertEquals("my-model", body["model"]!!.jsonPrimitive.content)
        assertFalse("reasoning_effort" in body)
        assertFalse("temperature" in body)
        assertFalse("max_tokens" in body)
    }

    @Test
    fun `openai sends reasoning effort when set`() = runTest {
        prefs.openAiApiKey().set("key")
        prefs.openAiReasoningEffort().set("low")

        OpenAITranslateEngine(networkHelper, prefs).translate(listOf("hi"), "en", "fr")

        assertEquals("low", sentJson()["reasoning_effort"]!!.jsonPrimitive.content)
    }

    @Test
    fun `gemini sends thinking level only when set`() = runTest {
        responseBody = GEMINI_RESPONSE
        prefs.geminiApiKey().set("key")
        val engine = GeminiTranslateEngine(networkHelper, prefs)

        engine.translate(listOf("hi"), "en", "fr")
        assertFalse("generationConfig" in sentJson())

        requests.clear()
        prefs.geminiThinkingLevel().set("minimal")
        engine.translate(listOf("hi"), "en", "fr")

        val level = sentJson()["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingLevel"]
        assertEquals("minimal", level!!.jsonPrimitive.content)
        assertTrue(requests.single().url.encodedPath.endsWith("/gemini-3.6-flash:generateContent"))
    }

    @Test
    fun `deepseek lists models from the api`() = runTest {
        responseBody = """{"object":"list","data":[{"id":"deepseek-v4-pro"},{"id":"deepseek-flash"}]}"""
        prefs.deepSeekApiKey().set("key")

        val models = DeepSeekTranslateEngine(networkHelper, prefs).listModels()

        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
        assertEquals("Bearer key", requests.single().header("Authorization"))
    }

    @Test
    fun `openai model list drops non chat models`() = runTest {
        responseBody = """{"data":[{"id":"gpt-6-luna"},{"id":"text-embedding-3-small"},{"id":"tts-1"}]}"""
        prefs.openAiApiKey().set("key")

        assertEquals(listOf("gpt-6-luna"), OpenAITranslateEngine(networkHelper, prefs).listModels())
    }

    @Test
    fun `gemini model list follows pages and keeps generate models`() = runTest {
        prefs.geminiApiKey().set("key")
        val pages = ArrayDeque(
            listOf(
                """{"models":[{"name":"models/b","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"p2"}""",
                """{"models":[{"name":"models/a","supportedGenerationMethods":["generateContent"]},{"name":"models/e","supportedGenerationMethods":["embedContent"]}]}""",
            ),
        )
        val paged = mockk<NetworkHelper> {
            every { client } returns OkHttpClient.Builder()
                .addInterceptor { chain ->
                    requests += chain.request()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(pages.removeFirst().toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()
        }

        assertEquals(listOf("a", "b"), GeminiTranslateEngine(paged, prefs).listModels())
        assertEquals("p2", requests.last().url.queryParameter("pageToken"))
    }

    @Test
    fun `deepseek api errors are readable`() = runTest {
        responseBody = """{"error":{"message":"Model Not Exist","type":"invalid_request_error"}}"""
        val failing = mockk<NetworkHelper> {
            every { client } returns OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body(responseBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()
        }
        prefs.deepSeekApiKey().set("key")

        val result = DeepSeekTranslateEngine(failing, prefs).translate(listOf("hi"), "en", "fr")

        assertEquals("Model Not Exist", (result as TranslationResult.Error).message)
    }

    private companion object {
        const val CHAT_RESPONSE = """{"choices":[{"message":{"role":"assistant","content":"salut"}}]}"""
        const val GEMINI_RESPONSE = """{"candidates":[{"content":{"parts":[{"text":"salut"}]}}]}"""
    }
}
