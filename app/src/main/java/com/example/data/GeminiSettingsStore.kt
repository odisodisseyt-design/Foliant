package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GeminiConfig(
    val apiKey: String = "",
    val primaryModel: String = GeminiSettingsStore.DEFAULT_PRIMARY_MODEL,
    val fallbackModel: String = GeminiSettingsStore.DEFAULT_FALLBACK_MODEL
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank()
}

/**
 * Stores the user-supplied Gemini API key, model preferences, and Russian TTS settings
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

    fun getTtsSettings(): TtsSettingsData = _ttsSettings.value

    fun saveApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        prefs.edit().putString(KEY_API_KEY, cleaned).apply()
        _config.value = readConfig()
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY).apply()
        _config.value = readConfig()
    }

    fun saveModels(primaryModel: String, fallbackModel: String) {
        val primary = primaryModel.trim().ifBlank { DEFAULT_PRIMARY_MODEL }
        val fallback = fallbackModel.trim().ifBlank { DEFAULT_FALLBACK_MODEL }
        prefs.edit()
            .putString(KEY_PRIMARY_MODEL, primary)
            .putString(KEY_FALLBACK_MODEL, fallback)
            .apply()
        _config.value = readConfig()
    }

    fun resetModelsToDefault() {
        prefs.edit()
            .putString(KEY_PRIMARY_MODEL, DEFAULT_PRIMARY_MODEL)
            .putString(KEY_FALLBACK_MODEL, DEFAULT_FALLBACK_MODEL)
            .apply()
        _config.value = readConfig()
    }

    fun updateTtsSettings(transform: (TtsSettingsData) -> TtsSettingsData) {
        val next = transform(_ttsSettings.value)
        prefs.edit()
            .putString(KEY_TTS_ENGINE, next.engineMode.name)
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
        val key = prefs.getString(KEY_API_KEY, "").orEmpty().trim()
        val primary = prefs.getString(KEY_PRIMARY_MODEL, DEFAULT_PRIMARY_MODEL)
            .orEmpty().trim().ifBlank { DEFAULT_PRIMARY_MODEL }
        val fallback = prefs.getString(KEY_FALLBACK_MODEL, DEFAULT_FALLBACK_MODEL)
            .orEmpty().trim().ifBlank { DEFAULT_FALLBACK_MODEL }
        return GeminiConfig(
            apiKey = key,
            primaryModel = primary,
            fallbackModel = fallback
        )
    }

    private fun readTtsSettings(): TtsSettingsData {
        return TtsSettingsData(
            engineMode = TtsEngineMode.fromRaw(prefs.getString(KEY_TTS_ENGINE, TtsEngineMode.SYSTEM_OFFLINE.name).orEmpty()),
            geminiVoiceName = prefs.getString(KEY_TTS_GEMINI_VOICE, "Kore").orEmpty().ifBlank { "Kore" },
            geminiVoiceStyle = TtsVoiceStyle.fromRaw(prefs.getString(KEY_TTS_GEMINI_STYLE, TtsVoiceStyle.CALM_NARRATOR.name).orEmpty()),
            geminiTtsModel = prefs.getString(KEY_TTS_GEMINI_MODEL, DEFAULT_GEMINI_TTS_MODEL).orEmpty().ifBlank { DEFAULT_GEMINI_TTS_MODEL },
            pausePreset = TtsPausePreset.fromRaw(prefs.getString(KEY_TTS_PAUSE_PRESET, TtsPausePreset.NATURAL.name).orEmpty()),
            expressiveIntonation = prefs.getBoolean(KEY_TTS_EXPRESSIVE, true),
            systemVoiceName = prefs.getString(KEY_TTS_SYSTEM_VOICE, null)?.takeIf { it.isNotBlank() }
        )
    }

    companion object {
        const val PREFS_NAME = "foliant_ai_settings"
        const val DEFAULT_PRIMARY_MODEL = "gemini-3.8-flash"
        const val DEFAULT_FALLBACK_MODEL = "gemini-3.5-flash-lite"

        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_PRIMARY_MODEL = "gemini_primary_model"
        private const val KEY_FALLBACK_MODEL = "gemini_fallback_model"

        private const val KEY_TTS_ENGINE = "tts_engine_mode"
        private const val KEY_TTS_GEMINI_VOICE = "tts_gemini_voice"
        private const val KEY_TTS_GEMINI_STYLE = "tts_gemini_style"
        private const val KEY_TTS_GEMINI_MODEL = "tts_gemini_model"
        private const val KEY_TTS_PAUSE_PRESET = "tts_pause_preset"
        private const val KEY_TTS_EXPRESSIVE = "tts_expressive_intonation"
        private const val KEY_TTS_SYSTEM_VOICE = "tts_system_voice"
    }
}
