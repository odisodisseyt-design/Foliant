package com.example.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

private const val TAG = "OpenAiClient"
private const val PRIMARY_TIMEOUT_MS = 30_000L
private const val FALLBACK_TIMEOUT_MS = 45_000L
private const val JSON_TIMEOUT_MS = 55_000L
private const val TEST_TIMEOUT_MS = 18_000L
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val TRANSIENT_CODES = setOf(404, 408, 429, 500, 502, 503, 504)
private val NON_TRANSIENT_CODES = setOf(400, 401, 402, 403)

class OpenAiHttpException(
    val statusCode: Int,
    val providerName: String,
    val model: String,
    userMessage: String
) : IOException(userMessage)

/**
 * Shared client for any OpenAI Chat Completions–compatible provider
 * (OpenRouter, OpenAI, NVIDIA NIM, DeepSeek, Groq, Together, Mistral, Ollama, LM Studio, etc.).
 */
class OpenAiCompatibleClient {

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(JSON_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun buildEndpointUrl(config: GeminiConfig): String {
        val base = normalizeOpenAiBaseUrl(config.effectiveBaseUrl).getOrThrow()
        return "$base/chat/completions"
    }

    private fun buildRequest(
        url: String,
        config: GeminiConfig,
        bodyJson: String
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))

        if (config.apiKey.isNotBlank()) {
            builder.addHeader("Authorization", "Bearer ${config.apiKey}")
        }
        if (config.provider == AiProvider.OPENROUTER) {
            builder.addHeader("HTTP-Referer", "https://foliant.reader.app")
            builder.addHeader("X-Title", "Foliant Reader")
        }
        return builder.build()
    }

    private fun friendlyHttpError(
        statusCode: Int,
        provider: AiProvider,
        model: String,
        rawBody: String
    ): OpenAiHttpException {
        val apiMsg = runCatching {
            val root = JSONObject(rawBody)
            root.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { root.optString("detail").orEmpty() }
                .ifBlank { root.optString("message").orEmpty() }
        }.getOrDefault("").take(180)

        val name = provider.shortName
        val message = when (statusCode) {
            400 -> "Некорректный запрос к $name (400). ${apiMsg.ifBlank { "Проверьте модель и Base URL." }}"
            401 -> "Неверный API ключ $name (401). Проверьте ключ в Профиле."
            402 -> "Недостаточно средств / кредитов на аккаунте $name (402)."
            403 -> "Доступ к $name отклонён (403). Проверьте права ключа и доступность модели."
            404 -> "Модель «$model» или адрес API не найдены у $name (404)."
            429 -> "Превышен лимит запросов у $name (429). Попробуйте чуть позже."
            500, 502, 503, 504 -> "Сервер $name временно недоступен ($statusCode). Попробуйте снова."
            else -> "Ошибка $name ($statusCode). $apiMsg".trim()
        }
        return OpenAiHttpException(statusCode, provider.displayName, model, message)
    }

    private fun friendlyNetworkError(provider: AiProvider, e: Exception): IOException {
        return if (e is SocketTimeoutException) {
            IOException("Истекло время ожидания ответа от ${provider.shortName}.", e)
        } else {
            IOException("Не удалось подключиться к ${provider.shortName}. Проверьте интернет и Base URL.", e)
        }
    }

    private fun buildMessages(
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): JSONArray = JSONArray().apply {
        if (!systemInstruction.isNullOrBlank()) {
            put(JSONObject().put("role", "system").put("content", systemInstruction))
        }
        history.forEach { (role, text) ->
            put(JSONObject().put("role", role).put("content", text))
        }
        put(JSONObject().put("role", "user").put("content", userPrompt))
    }

    private fun isTransient(e: Exception): Boolean = when (e) {
        is SocketTimeoutException -> true
        is OpenAiHttpException -> e.statusCode !in NON_TRANSIENT_CODES && e.statusCode in TRANSIENT_CODES
        is IOException -> true
        else -> false
    }

    suspend fun streamChat(
        config: GeminiConfig,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        userPrompt: String,
        onChunk: suspend (String) -> Unit
    ): String {
        val url = buildEndpointUrl(config)
        val primary = config.primaryModel.trim()
        val fallback = config.fallbackModel.trim()
        if (primary.isBlank()) {
            throw IllegalStateException("Укажите название модели для ${config.provider.shortName} в Профиле.")
        }
        val hasDistinctFallback = fallback.isNotBlank() && !fallback.equals(primary, ignoreCase = true)

        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) {
                executeStream(url, config, primary, systemInstruction, history, userPrompt, PRIMARY_TIMEOUT_MS, onChunk)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!hasDistinctFallback) throw IOException("Истекло время ожидания ответа от ${config.provider.shortName}.", e)
            Log.w(TAG, "${config.provider.shortName} primary=$primary timed out; trying fallback=$fallback")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!hasDistinctFallback || !isTransient(e)) {
                throw if (e is OpenAiHttpException) e
                else if (e is IOException) friendlyNetworkError(config.provider, e)
                else e
            }
            Log.w(TAG, "${config.provider.shortName} primary=$primary failed transiently; trying fallback=$fallback")
        }

        return try {
            withTimeout(FALLBACK_TIMEOUT_MS) {
                executeStream(url, config, fallback, systemInstruction, history, userPrompt, FALLBACK_TIMEOUT_MS, onChunk)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("Истекло время ожидания ответа от ${config.provider.shortName}.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenAiHttpException) {
            throw e
        } catch (e: IOException) {
            throw friendlyNetworkError(config.provider, e)
        }
    }

    private suspend fun executeStream(
        url: String,
        config: GeminiConfig,
        model: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        userPrompt: String,
        timeoutMs: Long,
        onChunk: suspend (String) -> Unit
    ): String {
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("messages", buildMessages(systemInstruction, history, userPrompt))
            put("stream", true)
        }.toString()

        val client = baseClient.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val call = client.newCall(buildRequest(url, config, bodyJson))
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            val response = call.execute()
            response.use { resp ->
                val body = resp.body
                if (!resp.isSuccessful) {
                    val err = body?.string().orEmpty()
                    Log.w(TAG, "Stream HTTP ${resp.code} provider=${config.provider.name} model=$model")
                    throw friendlyHttpError(resp.code, config.provider, model, err)
                }
                if (body == null) {
                    throw IOException("Пустой ответ от ${config.provider.shortName}.")
                }

                val accumulated = StringBuilder()
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if ("text/event-stream" !in contentType) {
                    // Some proxies ignore stream=true and return a regular JSON completion
                    val text = extractCompletionText(body.string())
                    if (text.isNotEmpty()) {
                        accumulated.append(text)
                        onChunk(text)
                    }
                    return accumulated.toString()
                }

                body.charStream().buffered().use { reader ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue
                        val delta = extractStreamDelta(payload)
                        if (delta.isNotEmpty()) {
                            accumulated.append(delta)
                            onChunk(accumulated.toString())
                        }
                    }
                }
                accumulated.toString()
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    suspend fun generateStructuredJson(
        config: GeminiConfig,
        prompt: String,
        schema: JSONObject,
        systemInstruction: String?
    ): String {
        val url = buildEndpointUrl(config)
        val primary = config.primaryModel.trim()
        val fallback = config.fallbackModel.trim()
        if (primary.isBlank()) {
            throw IllegalStateException("Укажите название модели для ${config.provider.shortName} в Профиле.")
        }
        val hasDistinctFallback = fallback.isNotBlank() && !fallback.equals(primary, ignoreCase = true)

        val jsonSystem = buildString {
            if (!systemInstruction.isNullOrBlank()) {
                append(systemInstruction.trim()).append("\n\n")
            }
            append("Верни ТОЛЬКО валидный JSON без пояснений и без markdown-блоков. Схема ответа:\n")
            append(schema.toString())
        }

        try {
            return withTimeout(JSON_TIMEOUT_MS) {
                executeJsonWithFormatRetry(url, config, primary, jsonSystem, prompt, JSON_TIMEOUT_MS)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!hasDistinctFallback) throw IOException("Истекло время ожидания ответа от ${config.provider.shortName}.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!hasDistinctFallback || !isTransient(e)) {
                throw if (e is OpenAiHttpException) e
                else if (e is IOException) friendlyNetworkError(config.provider, e)
                else e
            }
        }

        return try {
            withTimeout(JSON_TIMEOUT_MS) {
                executeJsonWithFormatRetry(url, config, fallback, jsonSystem, prompt, JSON_TIMEOUT_MS)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("Истекло время ожидания ответа от ${config.provider.shortName}.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenAiHttpException) {
            throw e
        } catch (e: IOException) {
            throw friendlyNetworkError(config.provider, e)
        }
    }

    private suspend fun executeJsonWithFormatRetry(
        url: String,
        config: GeminiConfig,
        model: String,
        systemInstruction: String,
        prompt: String,
        timeoutMs: Long
    ): String {
        return try {
            executeJsonCompletion(url, config, model, systemInstruction, prompt, useJsonFormat = true, timeoutMs = timeoutMs)
        } catch (e: OpenAiHttpException) {
            // Some NVIDIA / OpenRouter models reject response_format: json_object with HTTP 400
            if (e.statusCode == 400) {
                executeJsonCompletion(url, config, model, systemInstruction, prompt, useJsonFormat = false, timeoutMs = timeoutMs)
            } else {
                throw e
            }
        }
    }

    private suspend fun executeJsonCompletion(
        url: String,
        config: GeminiConfig,
        model: String,
        systemInstruction: String,
        prompt: String,
        useJsonFormat: Boolean,
        timeoutMs: Long
    ): String {
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("messages", buildMessages(systemInstruction, emptyList(), prompt))
            put("stream", false)
            put("temperature", 0.25)
            if (useJsonFormat) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
        }.toString()

        val client = baseClient.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val call = client.newCall(buildRequest(url, config, bodyJson))
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            val response = call.execute()
            response.use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "JSON HTTP ${resp.code} provider=${config.provider.name} model=$model")
                    throw friendlyHttpError(resp.code, config.provider, model, raw)
                }
                val text = extractCompletionText(raw)
                if (text.isBlank()) {
                    throw IOException("Модель ${config.provider.shortName} вернула пустой ответ.")
                }
                text
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    /**
     * Quick lightweight ping to verify provider Base URL, API key, and model name.
     */
    suspend fun testConnection(config: GeminiConfig): Result<String> = withContext(Dispatchers.IO) {
        try {
            val url = buildEndpointUrl(config)
            val model = config.primaryModel.trim()
            if (model.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Укажите название основной модели."))
            }
            val bodyJson = JSONObject().apply {
                put("model", model)
                put("messages", buildMessages(null, emptyList(), "Ответь одним словом: ОК"))
                put("stream", false)
                put("max_tokens", 16)
            }.toString()

            val client = baseClient.newBuilder()
                .readTimeout(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            val response = client.newCall(buildRequest(url, config, bodyJson)).execute()
            response.use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw friendlyHttpError(resp.code, config.provider, model, raw)
                }
                val text = extractCompletionText(raw).trim().take(40).ifBlank { "ОК" }
                Result.success("Подключено: ${config.provider.shortName} ($model) — «$text»")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenAiHttpException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(friendlyNetworkError(config.provider, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractStreamDelta(payloadJson: String): String {
        val root = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return ""
        val choices = root.optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val choice = choices.optJSONObject(0) ?: return ""
        val delta = choice.optJSONObject("delta") ?: return ""
        val content = delta.opt("content")
        return when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    append(content.optJSONObject(i)?.optString("text", "").orEmpty())
                }
            }
            else -> ""
        }
    }

    private fun extractCompletionText(rawJson: String): String {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        val choices = root.optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
        val content = message.opt("content")
        return when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    append(content.optJSONObject(i)?.optString("text", "").orEmpty())
                }
            }
            else -> ""
        }
    }
}
