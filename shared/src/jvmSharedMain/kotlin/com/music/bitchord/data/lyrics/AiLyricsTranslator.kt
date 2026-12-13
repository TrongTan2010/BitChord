package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class AiLyricsProvider(val id: String, val label: String) {
    GOOGLE_DEFAULT("google", "Google Translate (Built-in)"),
    GEMINI_AI_STUDIO("gemini", "Gemini AI Studio"),
    OPENAI_COMPATIBLE("openai", "OpenAI-Compatible"),
    ;

    companion object {
        fun fromId(id: String?): AiLyricsProvider =
            entries.firstOrNull { it.id == id } ?: GOOGLE_DEFAULT
    }
}

data class AiLyricsConfig(
    val provider: AiLyricsProvider = AiLyricsProvider.GOOGLE_DEFAULT,
    val apiKey: String = "",
    val baseUrl: String = AiLyricsTranslator.DEFAULT_OPENAI_BASE_URL,
    val model: String = AiLyricsTranslator.DEFAULT_GEMINI_MODEL,
)

data class AiModelInfo(
    val id: String,
    val displayName: String,
    val description: String = "",
)

sealed interface KeyTestResult {
    data class Success(val modelCount: Int, val message: String) : KeyTestResult
    data class Failure(val error: String) : KeyTestResult
}

/**
 * Direct AI provider client for lyrics translation:
 * - Google Gemini AI Studio REST API (`/v1beta/models`, `:generateContent`)
 * - Any OpenAI-compatible API (`/models`, `/chat/completions`)
 */
object AiLyricsTranslator {
    const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com"
    const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
    const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val defaultClient: OkHttpClient by lazy {
        Http.client.newBuilder()
            .callTimeout(30, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchModels(
        config: AiLyricsConfig,
        client: OkHttpClient = defaultClient,
        geminiBaseUrl: String = DEFAULT_GEMINI_BASE_URL,
    ): Result<List<AiModelInfo>> = withContext(Dispatchers.IO) {
        val key = config.apiKey.trim()
        if (config.provider == AiLyricsProvider.GOOGLE_DEFAULT) {
            return@withContext Result.success(emptyList())
        }
        if (key.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("API key is required"))
        }

        runCatching {
            when (config.provider) {
                AiLyricsProvider.GOOGLE_DEFAULT -> emptyList()
                AiLyricsProvider.GEMINI_AI_STUDIO -> fetchGeminiModels(
                    apiKey = key,
                    client = client,
                    geminiBaseUrl = geminiBaseUrl.trimEnd('/'),
                )
                AiLyricsProvider.OPENAI_COMPATIBLE -> fetchOpenAiModels(
                    apiKey = key,
                    baseUrl = config.baseUrl.ifBlank { DEFAULT_OPENAI_BASE_URL }.trimEnd('/'),
                    client = client,
                )
            }
        }
    }

    suspend fun testKey(
        config: AiLyricsConfig,
        client: OkHttpClient = defaultClient,
        geminiBaseUrl: String = DEFAULT_GEMINI_BASE_URL,
    ): KeyTestResult {
        if (config.provider == AiLyricsProvider.GOOGLE_DEFAULT) {
            return KeyTestResult.Success(0, "Using built-in Google Translate")
        }
        return fetchModels(config, client, geminiBaseUrl).fold(
            onSuccess = { models ->
                val count = models.size
                if (count == 0) {
                    KeyTestResult.Failure("API reachable, but no compatible models returned")
                } else {
                    KeyTestResult.Success(count, "Connected ($count models available)")
                }
            },
            onFailure = { error ->
                KeyTestResult.Failure(error.message ?: "API verification failed")
            },
        )
    }

    suspend fun translateLines(
        lines: List<String>,
        targetLanguage: String,
        config: AiLyricsConfig,
        client: OkHttpClient = defaultClient,
        geminiBaseUrl: String = DEFAULT_GEMINI_BASE_URL,
    ): List<String>? = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext emptyList()
        val key = config.apiKey.trim()
        val model = config.model.trim()
        if (config.provider == AiLyricsProvider.GOOGLE_DEFAULT || key.isEmpty() || model.isEmpty()) {
            return@withContext null
        }

        try {
            val prompt = buildTranslationPrompt(lines, targetLanguage)
            val rawText = when (config.provider) {
                AiLyricsProvider.GOOGLE_DEFAULT -> return@withContext null
                AiLyricsProvider.GEMINI_AI_STUDIO -> callGeminiGenerateContent(
                    apiKey = key,
                    model = model,
                    prompt = prompt,
                    client = client,
                    geminiBaseUrl = geminiBaseUrl.trimEnd('/'),
                )
                AiLyricsProvider.OPENAI_COMPATIBLE -> callOpenAiChatCompletions(
                    apiKey = key,
                    baseUrl = config.baseUrl.ifBlank { DEFAULT_OPENAI_BASE_URL }.trimEnd('/'),
                    model = model,
                    prompt = prompt,
                    client = client,
                )
            } ?: return@withContext null

            parseTranslatedArray(rawText, expectedSize = lines.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchGeminiModels(
        apiKey: String,
        client: OkHttpClient,
        geminiBaseUrl: String,
    ): List<AiModelInfo> {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val request = Request.Builder()
            .url("$geminiBaseUrl/v1beta/models?pageSize=100&key=$encodedKey")
            .header("Accept", "application/json")
            .get()
            .build()
        val body = executeForBody(client, request)
        val root = json.parseToJsonElement(body).jsonObject
        val models = root["models"] as? JsonArray ?: return emptyList()
        return models.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val rawName = obj.str("name") ?: return@mapNotNull null
            val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            if (methods.isNotEmpty() && "generateContent" !in methods) return@mapNotNull null
            val id = rawName.removePrefix("models/")
            val display = obj.str("displayName")?.takeIf { it.isNotBlank() } ?: id
            val desc = obj.str("description").orEmpty()
            AiModelInfo(id = id, displayName = display, description = desc)
        }.sortedWith(
            compareByDescending<AiModelInfo> { it.id.contains("flash", ignoreCase = true) }
                .thenByDescending { it.id.contains("2.5") || it.id.contains("2.0") }
                .thenBy { it.id },
        )
    }

    private fun fetchOpenAiModels(
        apiKey: String,
        baseUrl: String,
        client: OkHttpClient,
    ): List<AiModelInfo> {
        val request = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()
        val body = executeForBody(client, request)
        val root = json.parseToJsonElement(body).jsonObject
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val owner = obj.str("owned_by").orEmpty()
            AiModelInfo(id = id, displayName = id, description = owner)
        }.distinctBy { it.id }.sortedBy { it.id }
    }

    private fun callGeminiGenerateContent(
        apiKey: String,
        model: String,
        prompt: String,
        client: OkHttpClient,
        geminiBaseUrl: String,
    ): String? {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val cleanModel = model.removePrefix("models/")
        val payload = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    putJsonArray("parts") {
                        addJsonObject {
                            put("text", prompt)
                        }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.2)
                put("responseMimeType", "application/json")
            }
        }
        val request = Request.Builder()
            .url("$geminiBaseUrl/v1beta/models/$cleanModel:generateContent?key=$encodedKey")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val body = executeForBody(client, request)
        val root = json.parseToJsonElement(body).jsonObject
        val candidates = root["candidates"] as? JsonArray ?: return null
        val first = candidates.firstOrNull()?.jsonObject ?: return null
        val parts = first["content"]?.jsonObject?.get("parts") as? JsonArray ?: return null
        return parts.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("").takeIf { it.isNotBlank() }
    }

    private fun callOpenAiChatCompletions(
        apiKey: String,
        baseUrl: String,
        model: String,
        prompt: String,
        client: OkHttpClient,
    ): String? {
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put(
                        "content",
                        "You are an expert song lyrics translator. Return ONLY a JSON array of translated strings preserving line count and poetic meaning.",
                    )
                }
                addJsonObject {
                    put("role", "user")
                    put("content", prompt)
                }
            }
        }
        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val body = executeForBody(client, request)
        val root = json.parseToJsonElement(body).jsonObject
        val choices = root["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        return first["message"]?.jsonObject?.str("content")?.takeIf { it.isNotBlank() }
    }

    private fun executeForBody(client: OkHttpClient, request: Request): String {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val apiError = runCatching {
                    val errObj = json.parseToJsonElement(text).jsonObject
                    errObj["error"]?.jsonObject?.str("message") ?: errObj.str("message")
                }.getOrNull()
                val detail = apiError?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}"
                throw IOException("HTTP ${response.code}: $detail")
            }
            return text
        }
    }

    private fun buildTranslationPrompt(lines: List<String>, targetLanguage: String): String {
        val encodedLines = buildJsonObject {
            put("targetLanguage", targetLanguage)
            putJsonArray("lines") {
                lines.forEach { add(it) }
            }
        }
        return buildString {
            append("Translate every string in `lines` into natural, singable ")
            append(targetLanguage)
            append(". Keep names, sound effects, and blank strings as-is when appropriate. ")
            append("Return ONLY a raw JSON array of strings with exact length ")
            append(lines.size)
            append(" (one item per input line, in exact order). No markdown fences or extra keys.\n")
            append(encodedLines.toString())
        }
    }

    internal fun parseTranslatedArray(rawText: String, expectedSize: Int): List<String>? {
        val cleaned = rawText.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val parsedElement = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
            ?: extractJsonSubstring(cleaned)?.let { sub ->
                runCatching { json.parseToJsonElement(sub) }.getOrNull()
            }
            ?: return null

        val array = when (parsedElement) {
            is JsonArray -> parsedElement
            is JsonObject -> {
                (parsedElement["translations"] as? JsonArray)
                    ?: (parsedElement["lines"] as? JsonArray)
                    ?: (parsedElement["result"] as? JsonArray)
                    ?: return null
            }
            else -> return null
        }

        if (array.size != expectedSize) return null
        return array.map { element ->
            element.jsonPrimitive.contentOrNull.orEmpty()
        }
    }

    private fun extractJsonSubstring(text: String): String? {
        val startBracket = text.indexOf('[')
        val endBracket = text.lastIndexOf(']')
        if (startBracket >= 0 && endBracket > startBracket) {
            return text.substring(startBracket, endBracket + 1)
        }
        val startBrace = text.indexOf('{')
        val endBrace = text.lastIndexOf('}')
        if (startBrace >= 0 && endBrace > startBrace) {
            return text.substring(startBrace, endBrace + 1)
        }
        return null
    }
}

private fun JsonObject.str(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
