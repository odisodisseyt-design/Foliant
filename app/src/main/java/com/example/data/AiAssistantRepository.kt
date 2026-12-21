package com.example.data

import android.content.Context
import android.util.Log
import com.example.ui.state.DictionaryCardResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val TAG = "AiAssistantRepo"
private const val GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

private val TRANSIENT_HTTP_CODES = setOf(404, 429, 500, 503, 504)
private val NON_TRANSIENT_HTTP_CODES = setOf(400, 401, 403)
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private class GeminiApiException(
    val statusCode: Int,
    val model: String,
    val apiMessage: String,
    userMessage: String
) : IOException(userMessage)

class AiAssistantRepository(
    private val settingsStore: GeminiSettingsStore,
    appContext: Context? = null
) {

    private val firebaseAi = FirebaseAiHelper(appContext?.applicationContext)
    private val openAiClient = OpenAiCompatibleClient()

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val readerSystemInstructionText =
        "Ты — умный литературный помощник внутри Android-читалки «Фолиант». " +
            "Отвечай всегда чётко, живо, уважительно и по-русски (если пользователь не просил другой язык). " +
            "Строго избегай спойлеров к главам, которые читатель ещё не открывал. " +
            "Используй аккуратное форматирование без лишней воды."

    private fun requireConfig(): GeminiConfig {
        val cfg = settingsStore.getConfig()
        if (cfg.apiKey.isBlank()) {
            throw IllegalStateException("Укажите Gemini API ключ в Профиле.")
        }
        return cfg
    }

    private fun buildDictionarySchema(): JSONObject = JSONObject().apply {
        put("type", "OBJECT")
        put("properties", JSONObject().apply {
            put("word", JSONObject().apply {
                put("type", "STRING")
                put("description", "Исходное слово или фраза в начальной форме")
            })
            put("translation", JSONObject().apply {
                put("type", "STRING")
                put("description", "Точный контекстный перевод на целевой язык")
            })
            put("definition", JSONObject().apply {
                put("type", "STRING")
                put("description", "Краткое понятное толкование с учётом контекста книги")
            })
            put("partOfSpeech", JSONObject().apply {
                put("type", "STRING")
                put("description", "Часть речи или тип выражения")
            })
            put("synonyms", JSONObject().apply {
                put("type", "STRING")
                put("description", "3-5 синонимов через запятую")
            })
            put("exampleUsage", JSONObject().apply {
                put("type", "STRING")
                put("description", "Короткий наглядный пример употребления")
            })
            put("sourceLang", JSONObject().apply {
                put("type", "STRING")
                put("description", "Определённый язык оригинала на русском, например Английский или Русский")
            })
        })
        put("required", JSONArray().apply {
            put("word")
            put("translation")
            put("definition")
            put("sourceLang")
        })
    }

    private fun thinkingLevelForModel(model: String): String? {
        val normalized = model.trim().lowercase()
        return when {
            normalized == "gemini-3.8-flash" || normalized == "gemini-4-hydrogen" -> "LOW"
            normalized == "gemini-3.5-flash-lite" -> "MINIMAL"
            else -> null
        }
    }

    private fun buildGenerationConfig(model: String, isDictionary: Boolean): JSONObject? {
        val config = JSONObject()
        if (isDictionary) {
            config.put("responseMimeType", "application/json")
            config.put("responseSchema", buildDictionarySchema())
            config.put("maxOutputTokens", 4096)
        }
        thinkingLevelForModel(model)?.let { level ->
            config.put("thinkingConfig", JSONObject().put("thinkingLevel", level))
        }
        return if (config.length() > 0) config else null
    }

    private fun buildRequestBody(
        model: String,
        contents: JSONArray,
        systemInstruction: String?,
        isDictionary: Boolean
    ): String {
        return JSONObject().apply {
            if (!systemInstruction.isNullOrBlank()) {
                put(
                    "system_instruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemInstruction))
                    )
                )
            }
            put("contents", contents)
            buildGenerationConfig(model, isDictionary)?.let { put("generationConfig", it) }
        }.toString()
    }

    private fun singleUserContent(prompt: String): JSONArray =
        JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }
        )

    private fun isTransientFailure(e: Exception): Boolean {
        return when (e) {
            is SocketTimeoutException -> true
            is GeminiApiException -> {
                if (e.statusCode in NON_TRANSIENT_HTTP_CODES) {
                    false
                } else {
                    val lower = e.apiMessage.lowercase()
                    e.statusCode in TRANSIENT_HTTP_CODES ||
                        TRANSIENT_SERVER_ERROR_PHRASES.any { it in lower }
                }
            }
            is IOException -> true
            else -> false
        }
    }

    private fun friendlyErrorForHttp(statusCode: Int, model: String, rawBody: String): GeminiApiException {
        val apiMsg = runCatching {
            JSONObject(rawBody).optJSONObject("error")?.optString("message", "").orEmpty()
        }.getOrDefault("").ifBlank { rawBody.take(240) }

        val userMessage = when (statusCode) {
            400 -> "Некорректный запрос к Gemini API (400). Проверьте название модели и параметры."
            401 -> "Неверный Gemini API ключ (401). Проверьте ключ в Профиле."
            403 -> "Доступ к Gemini API отклонён (403). Проверьте права ключа или доступность сервиса."
            404 -> "Модель «$model» не найдена (404). Проверьте имя модели в Профиле."
            429 -> "Превышен лимит запросов к Gemini API (429). Попробуйте позже."
            500, 503, 504 -> "Сервер Gemini временно недоступен ($statusCode). Попробуйте снова."
            else -> "Ошибка Gemini API ($statusCode). ${apiMsg.take(160)}".trim()
        }
        return GeminiApiException(
            statusCode = statusCode,
            model = model,
            apiMessage = apiMsg,
            userMessage = userMessage
        )
    }

    private fun friendlyMessageForNetwork(e: Exception): IOException {
        return if (e is SocketTimeoutException) {
            IOException("Истекло время ожидания ответа от Gemini.", e)
        } else {
            IOException("Не удалось подключиться к Gemini API. Проверьте интернет.", e)
        }
    }

    private suspend fun executeSseStream(
        apiKey: String,
        model: String,
        bodyJson: String,
        timeoutMs: Long,
        onChunk: suspend (String) -> Unit
    ): String {
        val encodedModel = URLEncoder.encode(model.trim(), Charsets.UTF_8.name())
            .replace("+", "%20")
        val url = "$GEMINI_API_BASE_URL/$encodedModel:streamGenerateContent?alt=sse"
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val client = baseClient.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        return try {
            val response = call.execute()
            response.use { resp ->
                val body = resp.body
                if (!resp.isSuccessful) {
                    val errorBody = body?.string().orEmpty()
                    Log.w(TAG, "Gemini HTTP ${resp.code} for model=$model")
                    throw friendlyErrorForHttp(resp.code, model, errorBody)
                }
                if (body == null) {
                    throw IOException("Пустой ответ от Gemini API.")
                }

                val accumulated = StringBuilder()
                body.charStream().buffered().use { reader ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue

                        val delta = extractDeltaText(payload)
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

    private fun extractDeltaText(payloadJson: String): String {
        val root = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return ""
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""

        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "")
            if (text.isNotEmpty()) {
                sb.append(text)
            }
        }
        return sb.toString()
    }

    private suspend fun runWithFallback(
        config: GeminiConfig,
        contents: JSONArray,
        systemInstruction: String?,
        isDictionary: Boolean,
        onChunk: suspend (String) -> Unit
    ): String {
        val primary = config.primaryModel
        val fallback = config.fallbackModel
        val hasDistinctFallback = fallback.isNotBlank() && !fallback.equals(primary, ignoreCase = true)

        try {
            val body = buildRequestBody(primary, contents, systemInstruction, isDictionary)
            return withTimeout(PRIMARY_TIMEOUT_MS) {
                executeSseStream(
                    apiKey = config.apiKey,
                    model = primary,
                    bodyJson = body,
                    timeoutMs = PRIMARY_TIMEOUT_MS,
                    onChunk = onChunk
                )
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!hasDistinctFallback) {
                throw IOException("Истекло время ожидания ответа от Gemini.", e)
            }
            Log.w(TAG, "Primary model=$primary timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to $fallback")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!hasDistinctFallback || !isTransientFailure(e)) {
                throw if (e is GeminiApiException) e
                else if (e is IOException) friendlyMessageForNetwork(e)
                else e
            }
            Log.w(TAG, "Primary model=$primary failed transiently; falling back to $fallback")
        }

        return try {
            val fallbackBody = buildRequestBody(fallback, contents, systemInstruction, isDictionary)
            withTimeout(FALLBACK_TIMEOUT_MS) {
                executeSseStream(
                    apiKey = config.apiKey,
                    model = fallback,
                    bodyJson = fallbackBody,
                    timeoutMs = FALLBACK_TIMEOUT_MS,
                    onChunk = onChunk
                )
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("Истекло время ожидания ответа от Gemini.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeminiApiException) {
            throw e
        } catch (e: IOException) {
            throw friendlyMessageForNetwork(e)
        }
    }

    /**
     * Streams AI response text for chapter summaries, term breakdowns, or freeform reader Q&A.
     */
    fun streamPrompt(prompt: String): Flow<String> = flow {
        val config = settingsStore.getConfig()
        val result = when {
            config.isConfigured && config.provider.isOpenAiCompatible -> openAiClient.streamChat(
                config = config,
                systemInstruction = readerSystemInstructionText,
                history = emptyList(),
                userPrompt = prompt,
                onChunk = { accumulated -> emit(accumulated) }
            )
            config.isConfigured -> runWithFallback(
                config = config,
                contents = singleUserContent(prompt),
                systemInstruction = readerSystemInstructionText,
                isDictionary = false,
                onChunk = { accumulated -> emit(accumulated) }
            )
            firebaseAi.isAvailable() -> firebaseAi.streamText(
                prompt = prompt,
                systemInstruction = readerSystemInstructionText,
                onChunk = { accumulated -> emit(accumulated) }
            )
            else -> throw IllegalStateException("Укажите API ключ ИИ (${config.provider.shortName}) в Профиле.")
        }
        if (result.isBlank()) {
            throw IllegalStateException("Модель вернула пустой ответ.")
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Streams multi-turn reader chat preserving conversation history and split-timeout failover.
     */
    fun streamChat(
        history: List<ChatMessage>,
        bookContext: String,
        userMessage: String
    ): Flow<String> = flow {
        val config = settingsStore.getConfig()
        val reply = when {
            config.isConfigured && config.provider.isOpenAiCompatible -> {
                val mappedHistory = buildList {
                    add("user" to "Контекст текущей книги для твоих ответов:\n$bookContext")
                    add("assistant" to "Понял контекст книги. Отвечу без спойлеров к будущим главам.")
                    history.takeLast(10).forEach { msg ->
                        add((if (msg.isUser) "user" else "assistant") to msg.text)
                    }
                }
                openAiClient.streamChat(
                    config = config,
                    systemInstruction = readerSystemInstructionText,
                    history = mappedHistory,
                    userPrompt = userMessage,
                    onChunk = { accumulated -> emit(accumulated) }
                )
            }
            config.isConfigured -> {
                val contents = JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", "Контекст текущей книги для твоих ответов:\n$bookContext")))
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("role", "model")
                            put("parts", JSONArray().put(JSONObject().put("text", "Понял контекст книги. Отвечу без спойлеров к будущим главам.")))
                        }
                    )
                    history.takeLast(10).forEach { msg ->
                        put(
                            JSONObject().apply {
                                put("role", if (msg.isUser) "user" else "model")
                                put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                            }
                        )
                    }
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
                        }
                    )
                }
                runWithFallback(
                    config = config,
                    contents = contents,
                    systemInstruction = readerSystemInstructionText,
                    isDictionary = false,
                    onChunk = { accumulated -> emit(accumulated) }
                )
            }
            firebaseAi.isAvailable() -> firebaseAi.streamChat(
                history = history,
                bookContext = bookContext,
                userMessage = userMessage,
                systemInstruction = readerSystemInstructionText,
                onChunk = { accumulated -> emit(accumulated) }
            )
            else -> throw IllegalStateException("Укажите API ключ ИИ (${config.provider.shortName}) в Профиле.")
        }
        if (reply.isBlank()) {
            throw IllegalStateException("Модель вернула пустой ответ.")
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Performs a structured JSON dictionary lookup + contextual translation via Gemini Developer API.
     */
    suspend fun lookupWordOrPhrase(
        selectedText: String,
        contextSentence: String,
        bookTitle: String,
        targetLanguage: String
    ): DictionaryCardResult {
        val config = settingsStore.getConfig()
        val prompt = """
            Проанализируй слово или фразу из книги «$bookTitle».
            Выбранный фрагмент: "$selectedText"
            Контекст (предложение/абзац): "$contextSentence"
            Целевой язык перевода: "$targetLanguage"

            Если исходный язык совпадает с целевым, дай точное литературное/толковое объяснение в поле translation (краткий синоним/смысл) и подробное определение в definition.
            Если языки разные, дай точный контекстный перевод в translation и краткое пояснение оттенков смысла в definition.
        """.trimIndent()

        var rawResponse = ""
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            rawResponse = when {
                config.isConfigured && config.provider.isOpenAiCompatible -> openAiClient.generateStructuredJson(
                    config = config,
                    prompt = prompt,
                    schema = buildDictionarySchema(),
                    systemInstruction = "Ты — точный литературный словарь и переводчик."
                )
                config.isConfigured -> runWithFallback(
                    config = config,
                    contents = singleUserContent(prompt),
                    systemInstruction = null,
                    isDictionary = true,
                    onChunk = { /* accumulated returned below */ }
                )
                firebaseAi.isAvailable() -> {
                    val schema = firebaseAi.jsonSchemaToFirebaseSchema(buildDictionarySchema())
                    firebaseAi.generateStructuredJson(
                        prompt = prompt,
                        schema = schema,
                        systemInstruction = null,
                        maxTokens = 4096
                    )
                }
                else -> throw IllegalStateException("Укажите API ключ ИИ (${config.provider.shortName}) в Профиле.")
            }
        }

        val cleanedJson = stripCodeFences(rawResponse).trim()
        if (cleanedJson.isBlank()) {
            throw IllegalStateException("Словарь не получил ответ от ИИ.")
        }

        val json = runCatching { JSONObject(cleanedJson) }.getOrElse {
            throw IllegalStateException("Не удалось разобрать ответ словаря от Gemini.", it)
        }

        return DictionaryCardResult(
            word = json.optString("word", selectedText).ifBlank { selectedText },
            translation = json.optString("translation", ""),
            definition = json.optString("definition", ""),
            partOfSpeech = json.optString("partOfSpeech", ""),
            synonyms = json.optString("synonyms", ""),
            exampleUsage = json.optString("exampleUsage", ""),
            sourceLang = json.optString("sourceLang", "Авто").ifBlank { "Авто" },
            targetLang = targetLanguage
        )
    }

    /**
     * Quick connection test for the currently configured provider (Gemini or OpenAI-compatible).
     */
    suspend fun testConnection(config: GeminiConfig): Result<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext Result.failure(
                IllegalStateException("Сначала укажите ключ${if (config.provider == AiProvider.CUSTOM) ", Base URL и модель" else ""} для ${config.provider.shortName}.")
            )
        }
        if (config.provider.isOpenAiCompatible) {
            openAiClient.testConnection(config)
        } else {
            try {
                val reply = runWithFallback(
                    config = config,
                    contents = singleUserContent("Ответь одним словом: ОК"),
                    systemInstruction = null,
                    isDictionary = false,
                    onChunk = {}
                ).trim().take(40).ifBlank { "ОК" }
                Result.success("Подключено: Gemini (${config.primaryModel}) — «$reply»")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun stripCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutOpen = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        return withoutOpen.removeSuffix("```").trim()
    }
}
