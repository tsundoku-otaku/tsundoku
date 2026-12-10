package eu.kanade.tachiyomi.data.translation.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

internal object ModelLists {

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class OpenAiModels(val data: List<OpenAiModel> = emptyList())

    @Serializable
    private data class OpenAiModel(val id: String)

    @Serializable
    private data class GeminiModels(val models: List<GeminiModel> = emptyList())

    @Serializable
    private data class GeminiModel(
        val name: String,
        val supportedGenerationMethods: List<String> = emptyList(),
    )

    @Serializable
    private data class OllamaTags(val models: List<OllamaModel> = emptyList())

    @Serializable
    private data class OllamaModel(val name: String)

    fun openAiCompatible(client: OkHttpClient, url: String, apiKey: String): List<String> {
        val request = Request.Builder().url(url).get()
        if (apiKey.isNotBlank()) request.header("Authorization", "Bearer $apiKey")
        val body = fetch(client, request.build())
        return json.decodeFromString(OpenAiModels.serializer(), body).data.map { it.id }.sorted()
    }

    fun gemini(client: OkHttpClient, apiKey: String): List<String> {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        return json.decodeFromString(GeminiModels.serializer(), fetch(client, request)).models
            .filter { "generateContent" in it.supportedGenerationMethods }
            .map { it.name.removePrefix("models/") }
            .sorted()
    }

    fun ollama(client: OkHttpClient, baseUrl: String): List<String> {
        val request = Request.Builder().url("$baseUrl/api/tags").get().build()
        return json.decodeFromString(OllamaTags.serializer(), fetch(client, request)).models.map { it.name }.sorted()
    }

    private fun fetch(client: OkHttpClient, request: Request): String {
        client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}: ${body.take(300)}")
            return body
        }
    }
}
