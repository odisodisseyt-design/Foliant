package com.example.data

import android.util.Log
import com.example.ui.state.DictionaryCardResult
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AiAssistantRepo"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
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

class AiAssistantRepository {

    private fun ensureFirebaseConfigured() {
        try {
            FirebaseApp.getInstance()
        } catch (e: IllegalStateException) {
            throw IllegalStateException(
                "ИИ-помощник недоступен: сборка без google-services.json (локальный режим).",
                e
            )
        }
    }

    private val readerSystemInstruction = content {
        text(
            "Ты — умный литературный помощник внутри Android-читалки «Фолиант». " +
                "Отвечай всегда чётко, живо, уважительно и по-русски (если пользователь не просил другой язык). " +
                "Строго избегай спойлеров к главам, которые читатель ещё не открывал. " +
                "Используй аккуратное форматирование без лишней воды."
        )
    }

    private fun createTextModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = readerSystemInstruction
        )

    private val primaryTextModel by lazy {
        createTextModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val fallbackTextModel by lazy {
        createTextModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private val dictionarySchema by lazy {
        Schema.obj(
            properties = mapOf(
                "word" to Schema.string(description = "Исходное слово или фраза в начальной форме"),
                "translation" to Schema.string(description = "Точный контекстный перевод на целевой язык"),
                "definition" to Schema.string(description = "Краткое понятное толкование с учётом контекста книги"),
                "partOfSpeech" to Schema.string(description = "Часть речи или тип выражения"),
                "synonyms" to Schema.string(description = "3-5 синонимов через запятую"),
                "exampleUsage" to Schema.string(description = "Короткий наглядный пример употребления"),
                "sourceLang" to Schema.string(description = "Определённый язык оригинала на русском, например Английский или Русский")
            ),
            optionalProperties = listOf("synonyms", "exampleUsage", "partOfSpeech")
        )
    }

    private fun createDictionaryModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = dictionarySchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryDictionaryModel by lazy {
        createDictionaryModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val fallbackDictionaryModel by lazy {
        createDictionaryModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    /**
     * Streams AI response text for chapter summaries, term breakdowns, or freeform reader Q&A.
     */
    fun streamPrompt(prompt: String): Flow<String> = flow {
        ensureFirebaseConfigured()
        val result = runWithFallback(primaryTextModel, fallbackTextModel) { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
            accumulated.toString()
        }
        if (result.isBlank()) {
            throw IllegalStateException("Модель вернула пустой ответ.")
        }
    }

    /**
     * Streams multi-turn reader chat preserving conversation history and split-timeout failover.
     */
    fun streamChat(
        history: List<ChatMessage>,
        bookContext: String,
        userMessage: String
    ): Flow<String> = flow {
        ensureFirebaseConfigured()
        val sdkHistory: MutableList<Content> = mutableListOf(
            content("user") { text("Контекст текущей книги для твоих ответов:\n$bookContext") },
            content("model") { text("Понял контекст книги. Отвечу без спойлеров к будущим главам.") }
        )
        history.takeLast(10).forEach { msg ->
            sdkHistory.add(
                content(if (msg.isUser) "user" else "model") { text(msg.text) }
            )
        }
        val reply = runWithFallback(primaryTextModel, fallbackTextModel) { model ->
            val chat = model.startChat(history = sdkHistory)
            val accumulated = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
            accumulated.toString()
        }
        if (reply.isBlank()) {
            throw IllegalStateException("Модель вернула пустой ответ.")
        }
    }

    /**
     * Performs a structured JSON dictionary lookup + contextual translation via Firebase AI Logic.
     */
    suspend fun lookupWordOrPhrase(
        selectedText: String,
        contextSentence: String,
        bookTitle: String,
        targetLanguage: String
    ): DictionaryCardResult {
        ensureFirebaseConfigured()
        val prompt = """
            Проанализируй слово или фразу из книги «$bookTitle».
            Выбранный фрагмент: "$selectedText"
            Контекст (предложение/абзац): "$contextSentence"
            Целевой язык перевода: "$targetLanguage"

            Если исходный язык совпадает с целевым, дай точное литературное/толковое объяснение в поле translation (краткий синоним/смысл) и подробное определение в definition.
            Если языки разные, дай точный контекстный перевод в translation и краткое пояснение оттенков смысла в definition.
        """.trimIndent()

        val jsonString = runWithFallback(primaryDictionaryModel, fallbackDictionaryModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("Словарь не получил ответ от ИИ.")
        }

        val json = JSONObject(jsonString)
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
}
