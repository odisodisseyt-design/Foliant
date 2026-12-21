package com.example.data

import android.content.Context
import android.util.Log
import com.example.core.isFirebaseAvailable
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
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
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "FirebaseAiHelper"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_PHRASES = listOf(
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

/**
 * Shared Firebase AI Logic client used automatically when the user has not provided
 * a personal Gemini API key and Firebase is configured in this build.
 * Requires no API key (secured via Firebase App Check).
 */
class FirebaseAiHelper(private val context: Context?) {

    fun isAvailable(): Boolean = context != null && isFirebaseAvailable(context)

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) {
                return false
            }
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private fun buildModel(
        modelName: String,
        level: ThinkingLevel,
        systemInstruction: String?,
        responseSchema: Schema?,
        maxTokens: Int?
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            if (responseSchema != null) {
                responseMimeType = "application/json"
                this.responseSchema = responseSchema
            }
            if (maxTokens != null) {
                maxOutputTokens = maxTokens
            }
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = systemInstruction?.takeIf { it.isNotBlank() }?.let { text ->
            content { text(text) }
        }
    )

    private suspend fun <T> runWithFallback(
        systemInstruction: String?,
        responseSchema: Schema?,
        maxTokens: Int?,
        block: suspend (GenerativeModel) -> T
    ): T {
        val primary = buildModel(PRIMARY_MODEL, ThinkingLevel.LOW, systemInstruction, responseSchema, maxTokens)
        val fallback = buildModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, systemInstruction, responseSchema, maxTokens)

        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary Firebase AI model timed out; failing over to $FALLBACK_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) {
                Log.e(TAG, "Non-transient Firebase AI error", e)
                throw e
            }
            Log.w(TAG, "Transient Firebase AI error; failing over to $FALLBACK_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun streamText(
        prompt: String,
        systemInstruction: String?,
        onChunk: suspend (String) -> Unit
    ): String = runWithFallback(systemInstruction, responseSchema = null, maxTokens = null) { model ->
        val accumulated = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                accumulated.append(delta)
                onChunk(accumulated.toString())
            }
        }
        accumulated.toString()
    }

    suspend fun streamChat(
        history: List<ChatMessage>,
        bookContext: String,
        userMessage: String,
        systemInstruction: String?,
        onChunk: suspend (String) -> Unit
    ): String = runWithFallback(systemInstruction, responseSchema = null, maxTokens = null) { model ->
        val chatHistory = buildList {
            add(content("user") { text("Контекст текущей книги для твоих ответов:\n$bookContext") })
            add(content("model") { text("Понял контекст книги. Отвечу без спойлеров к будущим главам.") })
            history.takeLast(10).forEach { msg ->
                add(content(if (msg.isUser) "user" else "model") { text(msg.text) })
            }
        }
        val chat = model.startChat(history = chatHistory)
        val accumulated = StringBuilder()
        chat.sendMessageStream(userMessage).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                accumulated.append(delta)
                onChunk(accumulated.toString())
            }
        }
        accumulated.toString()
    }

    suspend fun generateStructuredJson(
        prompt: String,
        schema: Schema,
        systemInstruction: String?,
        maxTokens: Int = 8192
    ): String = runWithFallback(systemInstruction, responseSchema = schema, maxTokens = maxTokens) { model ->
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
            }
        }
        buffer.toString()
    }

    /**
     * Converts a REST-style JSON Schema JSONObject into a Firebase AI SDK [Schema].
     */
    fun jsonSchemaToFirebaseSchema(json: JSONObject): Schema {
        val type = json.optString("type", "STRING").uppercase()
        val description = json.optString("description").takeIf { it.isNotBlank() }
        return when (type) {
            "OBJECT" -> {
                val propsObj = json.optJSONObject("properties") ?: JSONObject()
                val reqArr = json.optJSONArray("required")
                val required = mutableSetOf<String>()
                if (reqArr != null) {
                    for (i in 0 until reqArr.length()) {
                        required.add(reqArr.getString(i))
                    }
                }
                val properties = mutableMapOf<String, Schema>()
                val keys = propsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    properties[key] = jsonSchemaToFirebaseSchema(propsObj.getJSONObject(key))
                }
                val optional = properties.keys.filterNot { it in required }
                Schema.obj(
                    properties = properties,
                    optionalProperties = optional,
                    description = description
                )
            }
            "ARRAY" -> {
                val itemsJson = json.optJSONObject("items") ?: JSONObject().put("type", "STRING")
                Schema.array(
                    items = jsonSchemaToFirebaseSchema(itemsJson),
                    description = description
                )
            }
            "INTEGER" -> Schema.integer(description = description)
            "NUMBER" -> Schema.double(description = description)
            "BOOLEAN" -> Schema.boolean(description = description)
            else -> Schema.string(description = description)
        }
    }
}
