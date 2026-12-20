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
 * Stores the user-supplied Gemini API key and model preferences privately on-device.
 * The preference file (`foliant_ai_settings.xml`) is excluded from Auto Backup and
 * device transfer rules so the key never leaves the device except in API requests.
 */
class GeminiSettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<GeminiConfig> = _config.asStateFlow()

    fun getConfig(): GeminiConfig = _config.value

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

    companion object {
        const val PREFS_NAME = "foliant_ai_settings"
        const val DEFAULT_PRIMARY_MODEL = "gemini-3.8-flash"
        const val DEFAULT_FALLBACK_MODEL = "gemini-3.5-flash-lite"

        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_PRIMARY_MODEL = "gemini_primary_model"
        private const val KEY_FALLBACK_MODEL = "gemini_fallback_model"
    }
}
