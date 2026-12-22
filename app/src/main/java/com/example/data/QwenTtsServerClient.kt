package com.example.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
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

private const val TAG_QWEN_CLIENT = "QwenTtsServerClient"
private val QWEN_JSON_TYPE = "application/json; charset=utf-8".toMediaType()
private const val STATUS_TIMEOUT_MS = 10_000L
private const val MODEL_LOAD_TIMEOUT_MS = 240_000L
private const val VOICE_DESIGN_TIMEOUT_MS = 180_000L

/**
 * Lightweight client for the optional Qwen3-TTS companion server API
 * (/models/status, /models/load, /models/unload, /audio/voices, /audio/voices/design).
 * Gracefully reports extendedApiSupported = false when connected to a plain OpenAI-compatible server.
 */
class QwenTtsServerClient(
    private val settingsStore: GeminiSettingsStore
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10_000L, TimeUnit.MILLISECONDS)
        .readTimeout(STATUS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(STATUS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private fun resolveEndpoint(
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Pair<String, String> {
        val saved = settingsStore.getTtsSettings()
        val rawUrl = customBaseUrl.trim().ifBlank { saved.neuralTtsCustomBaseUrl }
        val baseUrl = normalizeOpenAiBaseUrl(rawUrl).getOrThrow()
        val apiKey = explicitApiKey.trim().ifBlank {
            settingsStore.getEffectiveTtsApiKey(NeuralTtsProvider.CUSTOM)
        }
        return baseUrl to apiKey
    }

    private fun Request.Builder.withAuth(apiKey: String): Request.Builder = apply {
        if (apiKey.isNotBlank()) addHeader("Authorization", "Bearer $apiKey")
    }

    private suspend fun execute(
        request: Request,
        timeoutMs: Long
    ): Pair<Int, ByteArray> {
        val call = httpClient.newBuilder()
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
                resp.code to (resp.body?.bytes() ?: ByteArray(0))
            }
        } catch (e: SocketTimeoutException) {
            throw IOException("Истекло время ожидания ответа от ПК-сервера.", e)
        } finally {
            cancelHandle?.dispose()
        }
    }

    suspend fun fetchModelStatus(
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<RemoteModelStatus> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val req = Request.Builder()
                .url("$baseUrl/models/status")
                .withAuth(apiKey)
                .get()
                .build()
            val (code, bytes) = execute(req, STATUS_TIMEOUT_MS)
            if (code == 404 || code == 405 || code == 501) {
                return@withContext Result.success(
                    RemoteModelStatus(
                        extendedApiSupported = false,
                        message = "Этот сервер не поддерживает управление моделями (обычный OpenAI /audio/speech)."
                    )
                )
            }
            if (code == 401 || code == 403) {
                return@withContext Result.failure(IOException("Сервер отклонил доступ ($code). Проверьте API ключ."))
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IOException("Ошибка статуса сервера ($code)."))
            }
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            Result.success(parseModelStatus(json))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "fetchModelStatus failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun loadModel(
        modelId: String,
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<RemoteModelStatus> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val body = JSONObject().put("model", modelId.trim()).toString()
            val req = Request.Builder()
                .url("$baseUrl/models/load")
                .withAuth(apiKey)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .post(body.toRequestBody(QWEN_JSON_TYPE))
                .build()
            val (code, bytes) = execute(req, MODEL_LOAD_TIMEOUT_MS)
            if (code == 404 || code == 405 || code == 501) {
                return@withContext Result.failure(IOException("Управление загрузкой моделей не поддерживается этим сервером."))
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Не удалось загрузить модель ($code).")))
            }
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            Result.success(parseModelStatus(json))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "loadModel($modelId) failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun unloadModel(
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<RemoteModelStatus> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val req = Request.Builder()
                .url("$baseUrl/models/unload")
                .withAuth(apiKey)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .post("{}".toRequestBody(QWEN_JSON_TYPE))
                .build()
            val (code, bytes) = execute(req, STATUS_TIMEOUT_MS * 3)
            if (code == 404 || code == 405 || code == 501) {
                return@withContext Result.failure(IOException("Выгрузка моделей не поддерживается этим сервером."))
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Не удалось выгрузить модель ($code).")))
            }
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            Result.success(parseModelStatus(json))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "unloadModel failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun fetchAvailableVoices(
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<List<VoiceProfileInfo>> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val req = Request.Builder()
                .url("$baseUrl/audio/voices")
                .withAuth(apiKey)
                .get()
                .build()
            val (code, bytes) = execute(req, STATUS_TIMEOUT_MS)
            if (code == 404 || code == 405 || code == 501) {
                return@withContext Result.success(emptyList())
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Не удалось получить список голосов ($code).")))
            }
            val raw = String(bytes, Charsets.UTF_8).trim()
            val list = if (raw.startsWith("[")) {
                parseVoicesArray(JSONArray(raw))
            } else {
                val obj = JSONObject(raw)
                val arr = obj.optJSONArray("voices") ?: obj.optJSONArray("data") ?: JSONArray()
                parseVoicesArray(arr)
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "fetchAvailableVoices failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun designVoiceProfile(
        request: VoiceDesignRequest,
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<VoiceProfileInfo> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val body = JSONObject().apply {
                put("voice_id", request.voiceId.trim())
                put("display_name", request.displayName.trim())
                put("instruct", request.instruct.trim())
                put("language", request.language.trim().ifBlank { "Russian" })
                put("ref_text", request.refText.trim())
                put("x_vector_only", request.xVectorOnly)
                put("overwrite", request.overwrite)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/audio/voices/design")
                .withAuth(apiKey)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .post(body.toRequestBody(QWEN_JSON_TYPE))
                .build()
            val (code, bytes) = execute(req, VOICE_DESIGN_TIMEOUT_MS)
            if (code == 404 || code == 405 || code == 501) {
                return@withContext Result.failure(
                    IOException("Этот сервер не поддерживает VoiceDesign (/v1/audio/voices/design). Запустите сервер-компаньон из папки server/.")
                )
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Ошибка генерации голоса ($code).")))
            }
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val voiceObj = json.optJSONObject("voice") ?: json
            Result.success(parseVoiceObject(voiceObj))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "designVoiceProfile failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun fetchVoiceSampleAudio(
        voiceId: String,
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<SynthesizedAudio> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val encodedId = URLEncoder.encode(voiceId.trim(), Charsets.UTF_8.name()).replace("+", "%20")
            val req = Request.Builder()
                .url("$baseUrl/audio/voices/$encodedId/sample")
                .withAuth(apiKey)
                .get()
                .build()
            val (code, bytes) = execute(req, STATUS_TIMEOUT_MS * 3)
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Образец голоса не найден ($code).")))
            }
            if (bytes.isEmpty()) {
                return@withContext Result.failure(IOException("Сервер вернул пустой образец голоса."))
            }
            val container = when {
                bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> AudioContainer.WAV
                bytes.size >= 4 && bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() -> AudioContainer.OGG
                else -> AudioContainer.MP3
            }
            Result.success(SynthesizedAudio(pcmBytes = bytes, sampleRate = 24000, container = container))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "fetchVoiceSampleAudio failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun deleteVoiceProfile(
        voiceId: String,
        customBaseUrl: String = "",
        explicitApiKey: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val (baseUrl, apiKey) = resolveEndpoint(customBaseUrl, explicitApiKey)
            val encodedId = URLEncoder.encode(voiceId.trim(), Charsets.UTF_8.name()).replace("+", "%20")
            val req = Request.Builder()
                .url("$baseUrl/audio/voices/$encodedId")
                .withAuth(apiKey)
                .delete()
                .build()
            val (code, bytes) = execute(req, STATUS_TIMEOUT_MS)
            if (code !in 200..299) {
                return@withContext Result.failure(IOException(extractError(bytes, "Не удалось удалить голос ($code).")))
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG_QWEN_CLIENT, "deleteVoiceProfile failed: ${e.message}")
            Result.failure(e)
        }
    }

    private fun parseModelStatus(json: JSONObject): RemoteModelStatus {
        val modelsArr = json.optJSONArray("available_models")
        val models = if (modelsArr != null && modelsArr.length() > 0) {
            buildList {
                for (i in 0 until modelsArr.length()) {
                    val m = modelsArr.optJSONObject(i) ?: continue
                    val id = m.optString("id").trim()
                    if (id.isEmpty()) continue
                    add(
                        RemoteModelOption(
                            id = id,
                            label = m.optString("label", id),
                            hint = m.optString("hint", ""),
                            vramEstimate = m.optString("vram_estimate", ""),
                            kind = m.optString("kind", "base")
                        )
                    )
                }
            }.ifEmpty { DEFAULT_QWEN_MODELS }
        } else {
            DEFAULT_QWEN_MODELS
        }
        return RemoteModelStatus(
            activeModelId = json.optString("active_model", "none").ifBlank { "none" },
            busyState = json.optString("busy_state", "idle").ifBlank { "idle" },
            gpuName = json.optString("gpu_name", ""),
            vramUsedMb = json.optInt("vram_used_mb", 0),
            vramTotalMb = json.optInt("vram_total_mb", 0),
            availableModels = models,
            extendedApiSupported = true,
            message = json.optString("message", "")
        )
    }

    private fun parseVoicesArray(arr: JSONArray): List<VoiceProfileInfo> = buildList {
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                is JSONObject -> {
                    val parsed = parseVoiceObject(item)
                    if (parsed.voiceId.isNotBlank()) add(parsed)
                }
                is String -> {
                    val id = item.trim()
                    if (id.isNotBlank()) {
                        add(VoiceProfileInfo(voiceId = id, displayName = id, hasSample = false))
                    }
                }
            }
        }
    }

    private fun parseVoiceObject(obj: JSONObject): VoiceProfileInfo {
        val id = obj.optString("voice_id").ifBlank { obj.optString("id") }.trim()
        val display = obj.optString("display_name")
            .ifBlank { obj.optString("name") }
            .ifBlank { id }
            .trim()
        return VoiceProfileInfo(
            voiceId = id,
            displayName = display,
            instruct = obj.optString("instruct", ""),
            language = obj.optString("language", "Russian"),
            refText = obj.optString("ref_text", ""),
            xVectorOnly = obj.optBoolean("x_vector_only", false),
            durationSec = obj.optDouble("duration_sec", 0.0),
            hasSample = obj.optBoolean("has_sample", false)
        )
    }

    private fun extractError(bytes: ByteArray, fallback: String): String {
        val raw = runCatching { String(bytes, Charsets.UTF_8).trim() }.getOrDefault("")
        if (raw.isEmpty()) return fallback
        return runCatching {
            val json = JSONObject(raw)
            json.optString("detail")
                .ifBlank { json.optJSONObject("error")?.optString("message").orEmpty() }
                .ifBlank { json.optString("message") }
                .ifBlank { fallback }
        }.getOrDefault(fallback)
    }
}
