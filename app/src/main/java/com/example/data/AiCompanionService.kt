package com.example.data

import android.content.Context
import android.util.Base64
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
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val TAG = "AiCompanionService"
private const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
private const val TEXT_TIMEOUT_MS = 45_000L
private const val FALLBACK_TIMEOUT_MS = 55_000L
private const val TTS_TIMEOUT_MS = 35_000L
private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
private val TRANSIENT_CODES = setOf(404, 429, 500, 503, 504)

data class TranslatedChunkResult(
    val translatedTitle: String?,
    val blocks: Map<Int, String>
)

data class SynthesizedAudio(
    val pcmBytes: ByteArray,
    val sampleRate: Int,
    val container: AudioContainer = AudioContainer.PCM_24K
)

/**
 * Handles structured Gemini Developer API calls for full-book Russian translation,
 * auto-glossary extraction, spoiler-free character/plot handbooks, and Gemini Neural TTS.
 */
class AiCompanionService(
    private val settingsStore: GeminiSettingsStore,
    appContext: Context? = null
) {

    private val firebaseAi = FirebaseAiHelper(appContext?.applicationContext)
    private val openAiClient = OpenAiCompatibleClient()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun requireGeminiKeyForTts(explicitKey: String = ""): String {
        val key = explicitKey.trim().ifBlank { settingsStore.getEffectiveTtsApiKey(NeuralTtsProvider.GEMINI) }
        if (key.isBlank()) {
            throw IllegalStateException("Для нейросетевой озвучки Gemini укажите ключ в Профиле → «Нейро-диктор» (или выберите OpenRouter / офлайн-озвучку).")
        }
        return key
    }

    private fun currentConfigOrAiLogic(): GeminiConfig {
        val cfg = settingsStore.getConfig()
        if (cfg.isConfigured || firebaseAi.isAvailable()) {
            return cfg
        }
        throw IllegalStateException("Укажите API ключ ИИ (${cfg.provider.shortName}) в Профиле.")
    }

    // --- 1. Auto-glossary extraction ---

    suspend fun extractGlossaryTerms(
        bookTitle: String,
        bookAuthor: String,
        chapterText: String,
        existingGlossary: List<GlossaryEntry>
    ): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        val cfg = currentConfigOrAiLogic()
        val existingBlock = existingGlossary.take(120)
            .joinToString("\n") { "- ${it.original} -> ${it.translation} (${it.category})" }
            .ifBlank { "(глоссарий пока пуст)" }

        val schema = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", JSONObject().apply {
                put("terms", JSONObject().apply {
                    put("type", "ARRAY")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("original", JSONObject().put("type", "STRING"))
                            put("translation", JSONObject().put("type", "STRING"))
                            put("category", JSONObject().put("type", "STRING"))
                            put("note", JSONObject().put("type", "STRING"))
                        })
                        put("required", JSONArray().put("original").put("translation").put("category"))
                    })
                })
            })
            put("required", JSONArray().put("terms"))
        }

        val prompt = """
            Книга: «$bookTitle» (автор: $bookAuthor).
            Выдели ТОЛЬКО НОВЫЕ важные имена персонажей, названия мест, организаций, уникальных терминов и повторяющихся понятий, которых ещё нет в списке ниже, и предложи для них точный, естественный русский перевод.
            Категория строго одна из: "Персонаж", "Место", "Термин", "Организация".
            В поле note коротко укажи род/склонение или тон (например: "муж. род, не склоняется").

            Уже есть в глоссарии (НЕ дублируй):
            $existingBlock

            Текст главы (фрагмент):
            ${chapterText.take(14_000)}
        """.trimIndent()

        val raw = generateStructuredJson(cfg, prompt, schema, null)
        val json = JSONObject(stripCodeFences(raw))
        val arr = json.optJSONArray("terms") ?: return@withContext emptyList()
        val existingKeys = existingGlossary.map { it.original.lowercase().trim() }.toSet()

        val result = mutableListOf<GlossaryEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val orig = obj.optString("original", "").trim()
            val trans = obj.optString("translation", "").trim()
            if (orig.isEmpty() || trans.isEmpty()) continue
            if (orig.lowercase() in existingKeys) continue
            result.add(
                GlossaryEntry(
                    id = "g_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    original = orig.take(120),
                    translation = trans.take(160),
                    category = obj.optString("category", "Термин").ifBlank { "Термин" }.take(32),
                    note = obj.optString("note", "").take(160),
                    manualOverride = false
                )
            )
        }
        result.take(40)
    }

    // --- 2. Chapter chunk translation ---

    suspend fun translateChunk(
        bookTitle: String,
        bookAuthor: String,
        chapterTitleToTranslate: String?,
        blocks: List<TextBlock>,
        style: TranslationStyle,
        glossary: List<GlossaryEntry>,
        previousContext: String
    ): TranslatedChunkResult = withContext(Dispatchers.IO) {
        val cfg = currentConfigOrAiLogic()
        val glossaryBlock = glossary.take(140)
            .joinToString("\n") { g ->
                val notePart = if (g.note.isNotBlank()) " [${g.note}]" else ""
                "- ${g.original} => ${g.translation}$notePart"
            }
            .ifBlank { "(нет зафиксированных терминов)" }

        val inputArray = JSONArray().apply {
            blocks.forEach { b ->
                put(JSONObject().apply {
                    put("index", b.index)
                    put("text", b.text)
                })
            }
        }

        val schema = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", JSONObject().apply {
                put("translatedTitle", JSONObject().put("type", "STRING"))
                put("items", JSONObject().apply {
                    put("type", "ARRAY")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("index", JSONObject().put("type", "INTEGER"))
                            put("text", JSONObject().put("type", "STRING"))
                        })
                        put("required", JSONArray().put("index").put("text"))
                    })
                })
            })
            put("required", JSONArray().put("items"))
        }

        val systemInstruction =
            "Ты — профессиональный литературный переводчик на русский язык. " +
                "${style.promptGuidance} " +
                "Строго соблюдай глоссарий имён и терминов. Не пропускай абзацы, не добавляй своих комментариев " +
                "и верни ровно по одному элементу в массиве items с тем же index, что и во входных данных. " +
                "Используй русские кавычки «ёлочки» и тире в прямой речи."

        val titleLine = if (!chapterTitleToTranslate.isNullOrBlank()) {
            "Заголовок главы для перевода в поле translatedTitle: \"$chapterTitleToTranslate\""
        } else {
            "Поле translatedTitle оставь пустым."
        }

        val contextLine = if (previousContext.isNotBlank()) {
            "Предыдущий абзац (только для связности, НЕ переводи его заново):\n${previousContext.take(600)}\n"
        } else ""

        val prompt = """
            Книга: «$bookTitle» (автор: $bookAuthor).
            $titleLine

            Глоссарий (обязательно соблюдать):
            $glossaryBlock

            $contextLine
            Переведи на русский язык следующие абзацы (JSON):
            $inputArray
        """.trimIndent()

        val raw = generateStructuredJson(cfg, prompt, schema, systemInstruction)
        val json = JSONObject(stripCodeFences(raw))
        val translatedTitle = json.optString("translatedTitle", "").trim().takeIf { it.isNotEmpty() }
        val items = json.optJSONArray("items") ?: JSONArray()
        val mapped = mutableMapOf<Int, String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val idx = item.optInt("index", -1)
            val txt = item.optString("text", "").trim()
            if (idx >= 0 && txt.isNotEmpty()) {
                mapped[idx] = txt
            }
        }
        TranslatedChunkResult(translatedTitle = translatedTitle, blocks = mapped)
    }

    // --- 3. Spoiler-free character & plot handbook ---

    suspend fun generateHandbook(
        bookTitle: String,
        bookAuthor: String,
        coveredUpToChapter: Int,
        chaptersDigest: String,
        existingHandbook: BookHandbook?
    ): BookHandbook = withContext(Dispatchers.IO) {
        val cfg = currentConfigOrAiLogic()
        val schema = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", JSONObject().apply {
                put("summary", JSONObject().put("type", "STRING"))
                put("characters", JSONObject().apply {
                    put("type", "ARRAY")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("name", JSONObject().put("type", "STRING"))
                            put("role", JSONObject().put("type", "STRING"))
                            put("description", JSONObject().put("type", "STRING"))
                            put("relations", JSONObject().put("type", "STRING"))
                            put("firstAppearanceChapter", JSONObject().put("type", "INTEGER"))
                        })
                        put("required", JSONArray().put("name").put("description"))
                    })
                })
                put("placesAndTerms", JSONObject().apply {
                    put("type", "ARRAY")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("title", JSONObject().put("type", "STRING"))
                            put("category", JSONObject().put("type", "STRING"))
                            put("description", JSONObject().put("type", "STRING"))
                            put("firstAppearanceChapter", JSONObject().put("type", "INTEGER"))
                        })
                        put("required", JSONArray().put("title").put("description"))
                    })
                })
            })
            put("required", JSONArray().put("summary").put("characters").put("placesAndTerms"))
        }

        val prevSummary = existingHandbook?.summary?.take(2000).orEmpty()
        val prevChars = existingHandbook?.characters?.joinToString("\n") {
            "- ${it.name} (${it.role}, гл. ${it.firstAppearanceChapter}): ${it.description}"
        }.orEmpty()

        val prompt = """
            Составь на русском языке удобный справочник по книге «$bookTitle» (автор: $bookAuthor)
            СТРОГО по прочитанному тексту включительно до главы ${coveredUpToChapter + 1}.
            КАТЕГОРИЧЕСКИ ЗАПРЕЩЕНО упоминать события или спойлеры из будущих глав.

            ${if (prevSummary.isNotBlank()) "Предыдущий пересказ (до гл. ${existingHandbook!!.coveredUpToChapter + 1}):\n$prevSummary\n" else ""}
            ${if (prevChars.isNotBlank()) "Ранее известные персонажи:\n$prevChars\n" else ""}

            Текст прочитанных глав для анализа:
            ${chaptersDigest.take(22_000)}
        """.trimIndent()

        val raw = generateStructuredJson(cfg, prompt, schema, "Ты — внимательный редактор-литературовед. Пиши ясно, кратко и без спойлеров.")
        val json = JSONObject(stripCodeFences(raw))

        val characters = mutableListOf<CharacterEntry>()
        json.optJSONArray("characters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val name = c.optString("name", "").trim()
                if (name.isEmpty()) continue
                characters.add(
                    CharacterEntry(
                        name = name,
                        role = c.optString("role", ""),
                        description = c.optString("description", ""),
                        relations = c.optString("relations", ""),
                        firstAppearanceChapter = c.optInt("firstAppearanceChapter", 1).coerceIn(1, coveredUpToChapter + 1)
                    )
                )
            }
        }

        val items = mutableListOf<HandbookItem>()
        json.optJSONArray("placesAndTerms")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val title = p.optString("title", "").trim()
                if (title.isEmpty()) continue
                items.add(
                    HandbookItem(
                        title = title,
                        category = p.optString("category", "Место").ifBlank { "Место" },
                        description = p.optString("description", ""),
                        firstAppearanceChapter = p.optInt("firstAppearanceChapter", 1).coerceIn(1, coveredUpToChapter + 1)
                    )
                )
            }
        }

        BookHandbook(
            coveredUpToChapter = coveredUpToChapter,
            summary = json.optString("summary", "").trim(),
            characters = characters.take(30),
            placesAndTerms = items.take(30),
            updatedAt = System.currentTimeMillis()
        )
    }

    // --- 4. Multi-provider Neural TTS (Gemini PCM + OpenAI-compatible /audio/speech) ---

    suspend fun synthesizeSpeech(
        provider: NeuralTtsProvider,
        text: String,
        model: String,
        voiceName: String,
        style: TtsVoiceStyle,
        customBaseUrl: String = "",
        explicitApiKey: String = "",
        customInstruction: String? = null
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        val cleanText = text.trim().take(2400)
        if (cleanText.isEmpty()) {
            throw IllegalArgumentException("Пустой текст для озвучки.")
        }
        if (provider == NeuralTtsProvider.GEMINI) {
            return@withContext synthesizeSpeechPcm(
                text = cleanText,
                voiceName = voiceName.ifBlank { provider.defaultVoice },
                style = style,
                preferredModel = model.ifBlank { DEFAULT_GEMINI_TTS_MODEL },
                explicitApiKey = explicitApiKey,
                customInstruction = customInstruction
            )
        }
        val rawUrl = if (provider == NeuralTtsProvider.CUSTOM) customBaseUrl else provider.defaultBaseUrl
        val baseUrl = normalizeOpenAiBaseUrl(rawUrl).getOrThrow()
        val effectiveModel = model.trim().ifBlank { provider.defaultModel }
        if (effectiveModel.isBlank()) {
            throw IllegalStateException("Укажите модель озвучки для ${provider.shortName} в Профиле → «Нейро-диктор».")
        }
        val apiKey = explicitApiKey.trim().ifBlank { settingsStore.getEffectiveTtsApiKey(provider) }
        if (apiKey.isBlank() && !isPrivateOrTailscaleEndpoint(baseUrl)) {
            throw IllegalStateException("Укажите API ключ для ${provider.shortName} в Профиле → «Нейро-диктор».")
        }
        try {
            synthesizeOpenAiSpeech(
                provider = provider,
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = effectiveModel,
                text = cleanText,
                voice = voiceName.trim(),
                includeFormatAndVoice = true,
                instructions = customInstruction?.takeIf {
                    (provider == NeuralTtsProvider.OPENAI || provider == NeuralTtsProvider.CUSTOM) && it.isNotBlank()
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            if (e.code == 400) {
                Log.w(TAG, "${provider.shortName} TTS HTTP 400, retrying minimal payload")
                synthesizeOpenAiSpeech(
                    provider = provider,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = effectiveModel,
                    text = cleanText,
                    voice = "",
                    includeFormatAndVoice = false,
                    instructions = null
                )
            } else {
                throw e
            }
        }
    }

    suspend fun testNeuralTts(
        provider: NeuralTtsProvider,
        model: String,
        voiceName: String,
        style: TtsVoiceStyle,
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val audio = synthesizeSpeech(
                provider = provider,
                text = "Проверка озвучки.",
                model = model,
                voiceName = voiceName,
                style = style,
                customBaseUrl = customBaseUrl,
                explicitApiKey = explicitApiKey
            )
            if (audio.pcmBytes.isEmpty()) {
                return@withContext Result.failure(IOException("Сервер вернул пустое аудио."))
            }
            val kb = (audio.pcmBytes.size / 1024.0).coerceAtLeast(0.1)
            val modelLabel = model.trim().ifBlank { provider.defaultModel }
            val sizeText = String.format(java.util.Locale.ROOT, "%.1f КБ", kb)
            Result.success(
                "Готово: ${provider.shortName} ($modelLabel) · ${audio.container.extension.uppercase()} · $sizeText"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun synthesizeOpenAiSpeech(
        provider: NeuralTtsProvider,
        baseUrl: String,
        apiKey: String,
        model: String,
        text: String,
        voice: String,
        includeFormatAndVoice: Boolean,
        instructions: String? = null
    ): SynthesizedAudio {
        val body = JSONObject().apply {
            put("model", model)
            put("input", text)
            if (includeFormatAndVoice) {
                put("response_format", "mp3")
                if (voice.isNotBlank()) {
                    put("voice", voice)
                }
                if (!instructions.isNullOrBlank()) {
                    put("instructions", instructions.take(400))
                }
            }
        }.toString()

        val reqBuilder = Request.Builder()
            .url("$baseUrl/audio/speech")
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(body.toRequestBody(JSON_TYPE))
        if (apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        if (provider == NeuralTtsProvider.OPENROUTER) {
            reqBuilder.addHeader("HTTP-Referer", "https://foliant.reader.app")
            reqBuilder.addHeader("X-Title", "Foliant")
        }

        val call = client.newBuilder()
            .readTimeout(TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
            .newCall(reqBuilder.build())

        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            val response = call.execute()
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val userMsg = when (resp.code) {
                        400 -> "Некорректный запрос к ${provider.shortName} TTS (400). Проверьте модель «$model» и голос."
                        401 -> "Неверный API ключ ${provider.shortName} (401). Проверьте ключ в Профиле."
                        402 -> "Недостаточно средств на балансе ${provider.shortName} (402)."
                        403 -> "Доступ к озвучке ${provider.shortName} отклонён (403)."
                        404 -> "Модель или эндпоинт /audio/speech не найден (${provider.shortName}, 404). Проверьте «$model»."
                        429 -> "Превышен лимит запросов к ${provider.shortName} TTS (429). Попробуйте позже."
                        500, 502, 503, 504 -> "Сервер ${provider.shortName} временно недоступен (${resp.code})."
                        else -> "Ошибка ${provider.shortName} TTS (${resp.code})."
                    }
                    Log.w(TAG, "TTS HTTP ${resp.code} provider=${provider.name} model=$model")
                    throw HttpStatusException(resp.code, userMsg)
                }

                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) {
                    throw IOException("${provider.shortName} вернул пустой аудиопоток.")
                }
                if (contentType.contains("application/json") || contentType.contains("text/")) {
                    val preview = runCatching {
                        JSONObject(String(bytes, Charsets.UTF_8))
                            .optJSONObject("error")
                            ?.optString("message")
                            .orEmpty()
                    }.getOrDefault("")
                    val msg = preview.ifBlank {
                        "Сервер ${provider.shortName} вернул текст вместо аудио. Проверьте поддержку /audio/speech для модели «$model»."
                    }
                    throw IOException(msg)
                }

                val detected = detectAudioContainer(contentType, bytes)
                val finalBytes = if (detected == AudioContainer.PCM_24K &&
                    bytes.size > 44 &&
                    bytes[0] == 'R'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte()
                ) {
                    bytes.copyOfRange(44, bytes.size)
                } else {
                    bytes
                }
                SynthesizedAudio(pcmBytes = finalBytes, sampleRate = 24000, container = detected)
            }
        } catch (e: SocketTimeoutException) {
            throw IOException("Истекло время ожидания аудио от ${provider.shortName}.", e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun detectAudioContainer(contentType: String, bytes: ByteArray): AudioContainer {
        if (bytes.size >= 4) {
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
            ) return AudioContainer.WAV
            if (bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
                bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()
            ) return AudioContainer.OGG
            if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte()
            ) return AudioContainer.MP3
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return AudioContainer.MP3
        }
        return when {
            contentType.contains("wav") -> AudioContainer.WAV
            contentType.contains("ogg") || contentType.contains("opus") -> AudioContainer.OGG
            contentType.contains("pcm") || contentType.contains("l16") -> AudioContainer.PCM_24K
            else -> AudioContainer.MP3
        }
    }

    suspend fun synthesizeSpeechPcm(
        text: String,
        voiceName: String,
        style: TtsVoiceStyle,
        preferredModel: String,
        explicitApiKey: String = "",
        customInstruction: String? = null
    ): SynthesizedAudio = withContext(Dispatchers.IO) {
        val geminiKey = requireGeminiKeyForTts(explicitApiKey)
        val cleanText = text.trim().take(2400)
        if (cleanText.isEmpty()) {
            throw IllegalArgumentException("Пустой текст для озвучки.")
        }

        val primary = preferredModel.trim().ifBlank { DEFAULT_GEMINI_TTS_MODEL }
        val fallback = FALLBACK_GEMINI_TTS_MODEL
        val instruction = customInstruction?.takeIf { it.isNotBlank() } ?: style.instruction

        try {
            return@withContext callTtsEndpoint(geminiKey, primary, cleanText, voiceName, instruction, includeSystemInstruction = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            // Some TTS endpoints reject system_instruction with 400; retry cleanly without it
            if (e.code == 400) {
                try {
                    return@withContext callTtsEndpoint(geminiKey, primary, cleanText, voiceName, instruction, includeSystemInstruction = false)
                } catch (retryErr: CancellationException) {
                    throw retryErr
                } catch (retryErr: Exception) {
                    if (primary.equals(fallback, ignoreCase = true)) throw retryErr
                }
            } else if (e.code == 401 || e.code == 403) {
                throw e
            } else if (primary.equals(fallback, ignoreCase = true)) {
                throw e
            }
            Log.w(TAG, "TTS model=$primary failed (${e.code}), trying fallback=$fallback")
        } catch (e: IOException) {
            if (primary.equals(fallback, ignoreCase = true)) throw e
            Log.w(TAG, "TTS model=$primary network error, trying fallback=$fallback")
        }

        try {
            callTtsEndpoint(geminiKey, fallback, cleanText, voiceName, instruction, includeSystemInstruction = true)
        } catch (e: HttpStatusException) {
            if (e.code == 400) {
                callTtsEndpoint(geminiKey, fallback, cleanText, voiceName, instruction, includeSystemInstruction = false)
            } else {
                throw e
            }
        }
    }

    private suspend fun callTtsEndpoint(
        apiKey: String,
        model: String,
        text: String,
        voiceName: String,
        instructionText: String,
        includeSystemInstruction: Boolean
    ): SynthesizedAudio {
        val body = JSONObject().apply {
            if (includeSystemInstruction) {
                put(
                    "system_instruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instructionText)))
                )
            }
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put(
                        "speechConfig",
                        JSONObject().apply {
                            put(
                                "voiceConfig",
                                JSONObject().put(
                                    "prebuiltVoiceConfig",
                                    JSONObject().put("voiceName", voiceName.ifBlank { "Kore" })
                                )
                            )
                            put("languageCode", "ru-RU")
                        }
                    )
                }
            )
        }.toString()

        val rawResp = executeJsonPost(apiKey, model, body, TTS_TIMEOUT_MS)
        val root = JSONObject(rawResp)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw IOException("Модель озвучки вернула пустой ответ.")

        for (i in 0 until parts.length()) {
            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val dataB64 = inline.optString("data", "")
            if (dataB64.isBlank()) continue
            val mime = inline.optString("mimeType", "audio/l16;rate=24000").lowercase()
            val decoded = Base64.decode(dataB64, Base64.DEFAULT)
            val rateMatch = Regex("rate=(\\d+)").find(mime)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val sampleRate = rateMatch ?: 24000

            // Strip 44-byte RIFF/WAV header if server wrapped PCM in WAV
            val pcm = if (decoded.size > 44 &&
                decoded[0] == 'R'.code.toByte() &&
                decoded[1] == 'I'.code.toByte() &&
                decoded[2] == 'F'.code.toByte() &&
                decoded[3] == 'F'.code.toByte()
            ) {
                decoded.copyOfRange(44, decoded.size)
            } else {
                decoded
            }
            return SynthesizedAudio(pcmBytes = pcm, sampleRate = sampleRate)
        }
        throw IOException("В ответе Gemini TTS не найден аудиопоток.")
    }

    // --- 5. Experimental AI Multi-Voice Casting Analyzer ---

    suspend fun analyzeChapterVoices(
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<Pair<Int, String>>,
        existingRoles: List<VoiceRoleProfile>,
        ttsProvider: NeuralTtsProvider,
        defaultVoice: String
    ): Pair<List<VoiceRoleProfile>, ChapterCastScript> = withContext(Dispatchers.IO) {
        val cfg = currentConfigOrAiLogic()
        val availableVoices = suggestedVoicesForProvider(ttsProvider)
        val narratorFallback = existingRoles.firstOrNull { it.isNarrator }
            ?: defaultNarratorRole(ttsProvider, defaultVoice)

        if (paragraphs.isEmpty()) {
            return@withContext listOf(narratorFallback) to ChapterCastScript(
                chapterIndex = chapterIndex,
                segments = emptyList(),
                analyzedAt = System.currentTimeMillis()
            )
        }

        val voiceCatalogText = if (availableVoices.isNotEmpty()) {
            availableVoices.joinToString("\n") { "- ${it.id}: ${it.hint}" }
        } else {
            "У этого оператора свободные ID голосов. Используй пустую строку или голос по умолчанию «${defaultVoice.ifBlank { ttsProvider.defaultVoice }}»."
        }

        val roleSchema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("id", JSONObject().put("type", "STRING"))
                .put("name", JSONObject().put("type", "STRING"))
                .put("genderAgeHint", JSONObject().put("type", "STRING"))
                .put("voiceId", JSONObject().put("type", "STRING"))
                .put("styleInstruction", JSONObject().put("type", "STRING"))
            )
            .put("required", JSONArray(listOf("id", "name", "genderAgeHint", "voiceId", "styleInstruction")))

        val segmentSchema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("paragraphIndex", JSONObject().put("type", "INTEGER"))
                .put("roleId", JSONObject().put("type", "STRING"))
                .put("text", JSONObject().put("type", "STRING"))
            )
            .put("required", JSONArray(listOf("paragraphIndex", "roleId", "text")))

        val fullSchema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("roles", JSONObject().put("type", "ARRAY").put("items", roleSchema))
                .put("segments", JSONObject().put("type", "ARRAY").put("items", segmentSchema))
            )
            .put("required", JSONArray(listOf("roles", "segments")))

        val mergedRoles = linkedMapOf<String, VoiceRoleProfile>()
        existingRoles.forEach { mergedRoles[it.id] = it }
        if (NARRATOR_ROLE_ID !in mergedRoles) {
            mergedRoles[NARRATOR_ROLE_ID] = narratorFallback
        }

        val allSegments = mutableListOf<ChapterVoiceSegment>()

        // Chunk paragraphs so even long chapters stay well inside structured JSON output limits
        val chunks = mutableListOf<List<Pair<Int, String>>>()
        var current = mutableListOf<Pair<Int, String>>()
        var charSum = 0
        for (p in paragraphs) {
            if (current.isNotEmpty() && (charSum + p.second.length > 3200 || current.size >= 14)) {
                chunks.add(current)
                current = mutableListOf()
                charSum = 0
            }
            current.add(p)
            charSum += p.second.length
        }
        if (current.isNotEmpty()) chunks.add(current)

        for (chunk in chunks) {
            val formattedText = chunk.joinToString("\n\n") { (idx, txt) -> "[$idx] $txt" }
            val prompt = buildString {
                append("Книга: «$bookTitle»\n")
                append("Глава ${chapterIndex + 1}: «$chapterTitle»\n\n")
                append("Доступные голоса оператора ${ttsProvider.shortName}:\n$voiceCatalogText\n\n")
                append("Уже известные роли книги (переиспользуй их id, если говорит тот же персонаж):\n")
                append(mergedRoles.values.joinToString("\n") { "- ${it.id} | ${it.name} (${it.genderAgeHint}) -> ${it.voiceId}" })
                append("\n\nЗадача:\n")
                append("1. Найди всех персонажей, произносящих прямую речь в этом фрагменте (например: «бабушка», «дедушка», «ребёнок», имена героев). Для авторского текста всегда используй id=\"narrator\".\n")
                append("2. Для каждой новой роли придумай короткий латинский id (snake_case), понятное русское имя, краткое описание возраста/пола/характера (genderAgeHint), подходящий voiceId из списка выше и короткую русскую инструкцию актёру озвучки (styleInstruction), например: «Тёплый, неторопливый голос доброй пожилой бабушки».\n")
                append("3. Разбей КАЖДЫЙ абзац на последовательные сегменты (segments) так, чтобы прямая речь персонажа шла с его roleId, а слова автора — с \"narrator\". Ни одно слово исходного текста не должно пропасть или исказиться.\n")
                append("4. Сохраняй точный paragraphIndex из квадратных скобок [N].\n\n")
                append("Текст:\n$formattedText")
            }

            val raw = generateStructuredJson(
                cfg = cfg,
                prompt = prompt,
                schema = fullSchema,
                systemInstruction = "Ты режиссёр дубляжа аудиокниг. Возвращай строго валидный JSON по схеме. Никогда не теряй реплики и слова автора."
            )
            val json = JSONObject(stripCodeFences(raw))
            val rolesArr = json.optJSONArray("roles") ?: JSONArray()
            val allowedIds = availableVoices.map { it.id }.toSet()

            for (i in 0 until rolesArr.length()) {
                val r = rolesArr.optJSONObject(i) ?: continue
                val rawId = r.optString("id").trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_")
                if (rawId.isBlank() || rawId in mergedRoles) continue
                val rawVoice = r.optString("voiceId").trim()
                val safeVoice = when {
                    allowedIds.isEmpty() -> rawVoice.ifBlank { defaultVoice.ifBlank { ttsProvider.defaultVoice } }
                    rawVoice in allowedIds -> rawVoice
                    else -> pickVoiceFallback(r.optString("genderAgeHint"), availableVoices, mergedRoles.size)
                }
                mergedRoles[rawId] = VoiceRoleProfile(
                    id = rawId,
                    name = r.optString("name").trim().ifBlank { rawId },
                    genderAgeHint = r.optString("genderAgeHint").trim(),
                    voiceId = safeVoice,
                    styleInstruction = r.optString("styleInstruction").trim(),
                    lineCount = 0,
                    isNarrator = rawId == NARRATOR_ROLE_ID
                )
            }

            val segArr = json.optJSONArray("segments") ?: JSONArray()
            val coveredParagraphs = mutableSetOf<Int>()
            val chunkParagraphMap = chunk.toMap()

            for (j in 0 until segArr.length()) {
                val seg = segArr.optJSONObject(j) ?: continue
                val pIdx = seg.optInt("paragraphIndex", chunk.first().first)
                val segText = seg.optString("text").trim()
                if (segText.isEmpty()) continue
                val rId = seg.optString("roleId").trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_")
                val resolvedRole = mergedRoles[rId] ?: mergedRoles[NARRATOR_ROLE_ID]!!
                coveredParagraphs.add(pIdx)
                allSegments.add(
                    ChapterVoiceSegment(
                        paragraphIndex = pIdx,
                        roleId = resolvedRole.id,
                        roleName = resolvedRole.name,
                        text = segText
                    )
                )
            }

            // Guarantee no paragraph is ever lost if the model skipped an index
            for ((pIdx, text) in chunk) {
                if (pIdx !in coveredParagraphs && text.isNotBlank()) {
                    val narrator = mergedRoles[NARRATOR_ROLE_ID]!!
                    allSegments.add(
                        ChapterVoiceSegment(
                            paragraphIndex = pIdx,
                            roleId = narrator.id,
                            roleName = narrator.name,
                            text = chunkParagraphMap[pIdx] ?: text
                        )
                    )
                }
            }
        }

        val orderedSegments = allSegments.sortedBy { it.paragraphIndex }
        val counts = orderedSegments.groupingBy { it.roleId }.eachCount()
        val finalRoles = mergedRoles.values.map { role ->
            role.copy(lineCount = counts[role.id] ?: 0)
        }.sortedWith(compareByDescending<VoiceRoleProfile> { it.isNarrator }.thenByDescending { it.lineCount })

        finalRoles to ChapterCastScript(
            chapterIndex = chapterIndex,
            segments = orderedSegments,
            analyzedAt = System.currentTimeMillis()
        )
    }

    private fun pickVoiceFallback(
        hint: String,
        voices: List<GeminiVoiceOption>,
        index: Int
    ): String {
        if (voices.isEmpty()) return ""
        val lower = hint.lowercase()
        val femaleHints = listOf("жен", "бабуш", "девуш", "мама", "девоч", "тетя", "старуш")
        val maleHints = listOf("муж", "дедуш", "папа", "мальч", "старик", "дядя", "юнош")
        val pool = when {
            femaleHints.any { it in lower } -> voices.filter { "жен" in it.hint.lowercase() || "светл" in it.hint.lowercase() }
            maleHints.any { it in lower } -> voices.filter { "муж" in it.hint.lowercase() || "низк" in it.hint.lowercase() }
            else -> voices
        }.ifEmpty { voices }
        return pool[index % pool.size].id
    }

    // --- Shared HTTP JSON helpers ---

    private suspend fun generateStructuredJson(
        cfg: GeminiConfig,
        prompt: String,
        schema: JSONObject,
        systemInstruction: String?
    ): String {
        if (cfg.isConfigured && cfg.provider.isOpenAiCompatible) {
            return openAiClient.generateStructuredJson(
                config = cfg,
                prompt = prompt,
                schema = schema,
                systemInstruction = systemInstruction
            )
        }
        if (!cfg.isConfigured && firebaseAi.isAvailable()) {
            val fbSchema = firebaseAi.jsonSchemaToFirebaseSchema(schema)
            return firebaseAi.generateStructuredJson(
                prompt = prompt,
                schema = fbSchema,
                systemInstruction = systemInstruction,
                maxTokens = 8192
            )
        }

        val primary = cfg.primaryModel
        val fallback = cfg.fallbackModel
        val distinctFallback = fallback.isNotBlank() && !fallback.equals(primary, ignoreCase = true)

        try {
            return withTimeout(TEXT_TIMEOUT_MS) {
                val body = buildStructuredBody(primary, prompt, schema, systemInstruction)
                val resp = executeJsonPost(cfg.apiKey, primary, body, TEXT_TIMEOUT_MS)
                extractCandidateText(resp)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!distinctFallback) throw IOException("Истекло время ожидания ответа Gemini.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            if (!distinctFallback || e.code !in TRANSIENT_CODES) throw e
        } catch (e: IOException) {
            if (!distinctFallback) throw e
        }

        return withTimeout(FALLBACK_TIMEOUT_MS) {
            val body = buildStructuredBody(fallback, prompt, schema, systemInstruction)
            val resp = executeJsonPost(cfg.apiKey, fallback, body, FALLBACK_TIMEOUT_MS)
            extractCandidateText(resp)
        }
    }

    private fun buildStructuredBody(
        model: String,
        prompt: String,
        schema: JSONObject,
        systemInstruction: String?
    ): String = JSONObject().apply {
        if (!systemInstruction.isNullOrBlank()) {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
        }
        put(
            "contents",
            JSONArray().put(
                JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }
            )
        )
        put(
            "generationConfig",
            JSONObject().apply {
                put("responseMimeType", "application/json")
                put("responseSchema", schema)
                put("maxOutputTokens", 8192)
                when (model.trim().lowercase()) {
                    "gemini-3.8-flash", "gemini-4-hydrogen" ->
                        put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW"))
                    "gemini-3.5-flash-lite" ->
                        put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                }
            }
        )
    }.toString()

    private suspend fun executeJsonPost(
        apiKey: String,
        model: String,
        jsonBody: String,
        timeoutMs: Long
    ): String {
        val encoded = URLEncoder.encode(model.trim(), Charsets.UTF_8.name()).replace("+", "%20")
        val request = Request.Builder()
            .url("$GEMINI_BASE_URL/$encoded:generateContent")
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(jsonBody.toRequestBody(JSON_TYPE))
            .build()

        val call = client.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
            .newCall(request)

        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        return try {
            val response = call.execute()
            response.use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val userMsg = when (resp.code) {
                        400 -> "Некорректный запрос к Gemini API (400). Проверьте модель «$model»."
                        401 -> "Неверный Gemini API ключ (401). Проверьте ключ в Профиле."
                        403 -> "Доступ к Gemini API отклонён (403). Проверьте права ключа."
                        404 -> "Модель «$model» не найдена (404). Проверьте имя модели в Профиле."
                        429 -> "Превышен лимит запросов к Gemini API (429). Попробуйте позже."
                        500, 503, 504 -> "Сервер Gemini временно недоступен (${resp.code})."
                        else -> "Ошибка Gemini API (${resp.code})."
                    }
                    Log.w(TAG, "HTTP ${resp.code} for model=$model")
                    throw HttpStatusException(resp.code, userMsg)
                }
                raw
            }
        } catch (e: SocketTimeoutException) {
            throw IOException("Истекло время ожидания ответа Gemini.", e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun extractCandidateText(rawResponse: String): String {
        val root = JSONObject(rawResponse)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw IOException("Модель вернула пустой ответ.")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString().ifBlank { throw IOException("Модель вернула пустой ответ.") }
    }

    private fun stripCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutOpen = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        return withoutOpen.removeSuffix("```").trim()
    }

    private class HttpStatusException(val code: Int, message: String) : IOException(message)
}
