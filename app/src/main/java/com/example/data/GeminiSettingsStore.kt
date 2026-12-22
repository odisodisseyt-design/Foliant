package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GeminiConfig(
    val provider: AiProvider = AiProvider.GEMINI,
    val apiKey: String = "",
    val primaryModel: String = GeminiSettingsStore.DEFAULT_PRIMARY_MODEL,
    val fallbackModel: String = GeminiSettingsStore.DEFAULT_FALLBACK_MODEL,
    val customBaseUrl: String = "",
    val configuredProviders: Set<AiProvider> = emptySet()
) {
    val effectiveBaseUrl: String
        get() = if (provider == AiProvider.CUSTOM) customBaseUrl.trim() else provider.defaultBaseUrl

    val isConfigured: Boolean
        get() = if (provider == AiProvider.CUSTOM) {
            primaryModel.isNotBlank() &&
                effectiveBaseUrl.isNotBlank() &&
                (apiKey.isNotBlank() || isPrivateOrTailscaleEndpoint(effectiveBaseUrl))
        } else {
            apiKey.isNotBlank()
        }
}

/**
 * Stores user-supplied AI provider credentials (Gemini, OpenRouter, OpenAI, NVIDIA NIM,
 * DeepSeek, Groq, or any OpenAI-compatible server), model preferences, and Russian TTS settings
 * privately on-device. Excluded from Auto Backup and device transfer rules.
 */
class GeminiSettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<GeminiConfig> = _config.asStateFlow()

    private val _ttsSettings = MutableStateFlow(readTtsSettings())
    val ttsSettings: StateFlow<TtsSettingsData> = _ttsSettings.asStateFlow()

    fun getConfig(): GeminiConfig = _config.value

    fun getConfigFor(provider: AiProvider): GeminiConfig = readConfigFor(provider)

    /**
     * Always returns the saved Gemini Developer API key (even when another provider is active
     * for text chat/translation) so Gemini Neural TTS can continue to work.
     */
    fun getGeminiApiKey(): String = readApiKey(AiProvider.GEMINI)

    fun getTtsSettings(): TtsSettingsData = _ttsSettings.value

    fun selectProvider(provider: AiProvider) {
        prefs.edit().putString(KEY_ACTIVE_PROVIDER, provider.name).apply()
        _config.value = readConfig()
    }

    fun saveApiKey(rawKey: String, provider: AiProvider = _config.value.provider) {
        val cleaned = rawKey.trim()
        prefs.edit().putString(apiKeyPrefKey(provider), cleaned).apply()
        _config.value = readConfig()
    }

    fun clearApiKey(provider: AiProvider = _config.value.provider) {
        prefs.edit().remove(apiKeyPrefKey(provider)).apply()
        _config.value = readConfig()
    }

    fun saveBaseUrl(rawUrl: String, provider: AiProvider = _config.value.provider) {
        if (provider != AiProvider.CUSTOM) return
        prefs.edit().putString(KEY_CUSTOM_BASE_URL, rawUrl.trim()).apply()
        _config.value = readConfig()
    }

    fun saveModels(
        primaryModel: String,
        fallbackModel: String,
        provider: AiProvider = _config.value.provider
    ) {
        val primary = primaryModel.trim().ifBlank { provider.defaultPrimaryModel }
        val fallback = fallbackModel.trim().ifBlank { provider.defaultFallbackModel }
        prefs.edit()
            .putString(primaryModelPrefKey(provider), primary)
            .putString(fallbackModelPrefKey(provider), fallback)
            .apply()
        _config.value = readConfig()
    }

    fun resetModelsToDefault(provider: AiProvider = _config.value.provider) {
        prefs.edit()
            .putString(primaryModelPrefKey(provider), provider.defaultPrimaryModel)
            .putString(fallbackModelPrefKey(provider), provider.defaultFallbackModel)
            .apply()
        _config.value = readConfig()
    }

    fun selectNeuralTtsProvider(provider: NeuralTtsProvider) {
        prefs.edit().putString(KEY_TTS_PROVIDER, provider.name).apply()
        _ttsSettings.value = readTtsSettings()
    }

    fun saveNeuralTtsApiKey(rawKey: String, provider: NeuralTtsProvider = _ttsSettings.value.neuralTtsProvider) {
        prefs.edit().putString(ttsApiKeyPrefKey(provider), rawKey.trim()).apply()
        _ttsSettings.value = readTtsSettings()
    }

    fun clearNeuralTtsApiKey(provider: NeuralTtsProvider = _ttsSettings.value.neuralTtsProvider) {
        prefs.edit().remove(ttsApiKeyPrefKey(provider)).apply()
        _ttsSettings.value = readTtsSettings()
    }

    fun saveNeuralTtsModel(model: String, provider: NeuralTtsProvider = _ttsSettings.value.neuralTtsProvider) {
        val cleaned = model.trim().ifBlank { provider.defaultModel }
        prefs.edit().putString(ttsModelPrefKey(provider), cleaned).apply()
        if (provider == NeuralTtsProvider.GEMINI) {
            prefs.edit().putString(KEY_TTS_GEMINI_MODEL, cleaned).apply()
        }
        _ttsSettings.value = readTtsSettings()
    }

    fun saveNeuralTtsVoice(voice: String, provider: NeuralTtsProvider = _ttsSettings.value.neuralTtsProvider) {
        val cleaned = voice.trim()
        prefs.edit().putString(ttsVoicePrefKey(provider), cleaned).apply()
        if (provider == NeuralTtsProvider.GEMINI && cleaned.isNotBlank()) {
            prefs.edit().putString(KEY_TTS_GEMINI_VOICE, cleaned).apply()
        }
        _ttsSettings.value = readTtsSettings()
    }

    fun saveNeuralTtsCustomBaseUrl(rawUrl: String) {
        prefs.edit().putString(KEY_TTS_CUSTOM_BASE_URL, rawUrl.trim()).apply()
        _ttsSettings.value = readTtsSettings()
    }

    fun getDedicatedTtsApiKey(provider: NeuralTtsProvider): String =
        prefs.getString(ttsApiKeyPrefKey(provider), "").orEmpty().trim()

    fun getEffectiveTtsApiKey(provider: NeuralTtsProvider): String {
        val dedicated = getDedicatedTtsApiKey(provider)
        if (dedicated.isNotBlank()) return dedicated
        val matching = provider.matchingTextProvider ?: return ""
        return readApiKey(matching)
    }

    fun isNeuralTtsProviderConfigured(provider: NeuralTtsProvider): Boolean {
        val model = readTtsModel(provider)
        if (model.isBlank()) return false
        return if (provider == NeuralTtsProvider.CUSTOM) {
            val url = prefs.getString(KEY_TTS_CUSTOM_BASE_URL, "").orEmpty().trim()
            url.isNotBlank() && (getDedicatedTtsApiKey(provider).isNotBlank() || isPrivateOrTailscaleEndpoint(url))
        } else {
            getEffectiveTtsApiKey(provider).isNotBlank()
        }
    }

    fun getConfiguredNeuralTtsProviders(): Set<NeuralTtsProvider> =
        NeuralTtsProvider.entries.filter { isNeuralTtsProviderConfigured(it) }.toSet()

    fun getNeuralTtsConfigFor(provider: NeuralTtsProvider): TtsSettingsData =
        readTtsSettings(providerOverride = provider)

    fun updateTtsSettings(transform: (TtsSettingsData) -> TtsSettingsData) {
        val next = transform(_ttsSettings.value)
        val p = next.neuralTtsProvider
        prefs.edit()
            .putString(KEY_TTS_ENGINE, next.engineMode.name)
            .putString(KEY_TTS_PROVIDER, p.name)
            .putString(KEY_TTS_GEMINI_VOICE, next.geminiVoiceName.ifBlank { "Kore" })
            .putString(KEY_TTS_GEMINI_STYLE, next.geminiVoiceStyle.name)
            .putString(KEY_TTS_GEMINI_MODEL, next.geminiTtsModel.ifBlank { DEFAULT_GEMINI_TTS_MODEL })
            .putString(KEY_TTS_PAUSE_PRESET, next.pausePreset.name)
            .putBoolean(KEY_TTS_EXPRESSIVE, next.expressiveIntonation)
            .apply {
                if (next.systemVoiceName.isNullOrBlank()) remove(KEY_TTS_SYSTEM_VOICE)
                else putString(KEY_TTS_SYSTEM_VOICE, next.systemVoiceName)
            }
            .apply()
        _ttsSettings.value = readTtsSettings()
    }

    private fun readConfig(): GeminiConfig {
        val provider = AiProvider.fromRaw(
            prefs.getString(KEY_ACTIVE_PROVIDER, AiProvider.GEMINI.name).orEmpty()
        )
        return readConfigFor(provider)
    }

    private fun readConfigFor(provider: AiProvider): GeminiConfig {
        val key = readApiKey(provider)
        val primary = prefs.getString(primaryModelPrefKey(provider), provider.defaultPrimaryModel)
            .orEmpty().trim().ifBlank { provider.defaultPrimaryModel }
        val fallback = prefs.getString(fallbackModelPrefKey(provider), provider.defaultFallbackModel)
            .orEmpty().trim().ifBlank { provider.defaultFallbackModel }
        val baseUrl = if (provider == AiProvider.CUSTOM) {
            prefs.getString(KEY_CUSTOM_BASE_URL, "").orEmpty().trim()
        } else {
            provider.defaultBaseUrl
        }
        val configured = AiProvider.entries.filter { p ->
            if (p == AiProvider.CUSTOM) {
                val u = prefs.getString(KEY_CUSTOM_BASE_URL, "").orEmpty().trim()
                val m = prefs.getString(primaryModelPrefKey(p), "").orEmpty().trim()
                m.isNotBlank() && u.isNotBlank() && (readApiKey(p).isNotBlank() || isPrivateOrTailscaleEndpoint(u))
            } else {
                readApiKey(p).isNotBlank()
            }
        }.toSet()
        return GeminiConfig(
            provider = provider,
            apiKey = key,
            primaryModel = primary,
            fallbackModel = fallback,
            customBaseUrl = baseUrl,
            configuredProviders = configured
        )
    }

    private fun readApiKey(provider: AiProvider): String =
        prefs.getString(apiKeyPrefKey(provider), "").orEmpty().trim()

    private fun apiKeyPrefKey(provider: AiProvider): String =
        if (provider == AiProvider.GEMINI) KEY_API_KEY else "ai_key_${provider.name.lowercase()}"

    private fun primaryModelPrefKey(provider: AiProvider): String =
        if (provider == AiProvider.GEMINI) KEY_PRIMARY_MODEL else "ai_primary_model_${provider.name.lowercase()}"

    private fun fallbackModelPrefKey(provider: AiProvider): String =
        if (provider == AiProvider.GEMINI) KEY_FALLBACK_MODEL else "ai_fallback_model_${provider.name.lowercase()}"

    private fun ttsApiKeyPrefKey(provider: NeuralTtsProvider): String =
        "tts_api_key_${provider.name.lowercase()}"

    private fun ttsModelPrefKey(provider: NeuralTtsProvider): String =
        if (provider == NeuralTtsProvider.GEMINI) KEY_TTS_GEMINI_MODEL else "tts_model_${provider.name.lowercase()}"

    private fun ttsVoicePrefKey(provider: NeuralTtsProvider): String =
        if (provider == NeuralTtsProvider.GEMINI) KEY_TTS_GEMINI_VOICE else "tts_voice_${provider.name.lowercase()}"

    private fun readTtsModel(provider: NeuralTtsProvider): String =
        prefs.getString(ttsModelPrefKey(provider), provider.defaultModel)
            .orEmpty().trim().ifBlank { provider.defaultModel }

    private fun readTtsVoice(provider: NeuralTtsProvider): String {
        val saved = prefs.getString(ttsVoicePrefKey(provider), null)
        return saved?.trim() ?: provider.defaultVoice
    }

    private fun readTtsSettings(providerOverride: NeuralTtsProvider? = null): TtsSettingsData {
        val provider = providerOverride ?: NeuralTtsProvider.fromRaw(
            prefs.getString(KEY_TTS_PROVIDER, NeuralTtsProvider.GEMINI.name).orEmpty()
        )
        val geminiVoice = prefs.getString(KEY_TTS_GEMINI_VOICE, "Kore").orEmpty().ifBlank { "Kore" }
        val geminiModel = prefs.getString(KEY_TTS_GEMINI_MODEL, DEFAULT_GEMINI_TTS_MODEL).orEmpty().ifBlank { DEFAULT_GEMINI_TTS_MODEL }
        return TtsSettingsData(
            engineMode = TtsEngineMode.fromRaw(prefs.getString(KEY_TTS_ENGINE, TtsEngineMode.SYSTEM_OFFLINE.name).orEmpty()),
            neuralTtsProvider = provider,
            neuralTtsModel = readTtsModel(provider),
            neuralTtsVoice = if (provider == NeuralTtsProvider.GEMINI) geminiVoice else readTtsVoice(provider),
            neuralTtsCustomBaseUrl = prefs.getString(KEY_TTS_CUSTOM_BASE_URL, "").orEmpty().trim(),
            neuralTtsApiKey = getDedicatedTtsApiKey(provider),
            geminiVoiceName = geminiVoice,
            geminiVoiceStyle = TtsVoiceStyle.fromRaw(prefs.getString(KEY_TTS_GEMINI_STYLE, TtsVoiceStyle.CALM_NARRATOR.name).orEmpty()),
            geminiTtsModel = geminiModel,
            pausePreset = TtsPausePreset.fromRaw(prefs.getString(KEY_TTS_PAUSE_PRESET, TtsPausePreset.NATURAL.name).orEmpty()),
            expressiveIntonation = prefs.getBoolean(KEY_TTS_EXPRESSIVE, true),
            systemVoiceName = prefs.getString(KEY_TTS_SYSTEM_VOICE, null)?.takeIf { it.isNotBlank() }
        )
    }

    companion object {
        const val PREFS_NAME = "foliant_ai_settings"
        const val DEFAULT_PRIMARY_MODEL = "gemini-3.8-flash"
        const val DEFAULT_FALLBACK_MODEL = "gemini-3.5-flash-lite"

        private const val KEY_ACTIVE_PROVIDER = "ai_active_provider"
        private const val KEY_CUSTOM_BASE_URL = "ai_custom_base_url"

        // Preserved keys for seamless backward compatibility with existing Gemini settings
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_PRIMARY_MODEL = "gemini_primary_model"
        private const val KEY_FALLBACK_MODEL = "gemini_fallback_model"

        private const val KEY_TTS_ENGINE = "tts_engine_mode"
        private const val KEY_TTS_PROVIDER = "tts_neural_provider"
        private const val KEY_TTS_CUSTOM_BASE_URL = "tts_custom_base_url"
        private const val KEY_TTS_GEMINI_VOICE = "tts_gemini_voice"
        private const val KEY_TTS_GEMINI_STYLE = "tts_gemini_style"
        private const val KEY_TTS_GEMINI_MODEL = "tts_gemini_model"
        private const val KEY_TTS_PAUSE_PRESET = "tts_pause_preset"
        private const val KEY_TTS_EXPRESSIVE = "tts_expressive_intonation"
        private const val KEY_TTS_SYSTEM_VOICE = "tts_system_voice"
    }
}
