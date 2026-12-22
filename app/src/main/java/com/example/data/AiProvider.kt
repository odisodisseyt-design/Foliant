package com.example.data

import java.net.URI

/**
 * Supported AI backend providers. All non-Gemini providers speak the OpenAI Chat Completions API.
 */
enum class AiProvider(
    val displayName: String,
    val shortName: String,
    val defaultBaseUrl: String,
    val defaultPrimaryModel: String,
    val defaultFallbackModel: String,
    val keyPlaceholder: String,
    val keyHintUrl: String,
    val isOpenAiCompatible: Boolean
) {
    GEMINI(
        displayName = "Google Gemini",
        shortName = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/models",
        defaultPrimaryModel = "gemini-3.8-flash",
        defaultFallbackModel = "gemini-3.5-flash-lite",
        keyPlaceholder = "AIza...",
        keyHintUrl = "aistudio.google.com/apikey",
        isOpenAiCompatible = false
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        shortName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultPrimaryModel = "google/gemini-2.5-flash",
        defaultFallbackModel = "openai/gpt-4o-mini",
        keyPlaceholder = "sk-or-v1-...",
        keyHintUrl = "openrouter.ai/keys",
        isOpenAiCompatible = true
    ),
    OPENAI(
        displayName = "OpenAI",
        shortName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultPrimaryModel = "gpt-4.1-mini",
        defaultFallbackModel = "gpt-4o-mini",
        keyPlaceholder = "sk-...",
        keyHintUrl = "platform.openai.com/api-keys",
        isOpenAiCompatible = true
    ),
    NVIDIA(
        displayName = "NVIDIA NIM",
        shortName = "NVIDIA",
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1",
        defaultPrimaryModel = "meta/llama-3.3-70b-instruct",
        defaultFallbackModel = "mistralai/mistral-small-24b-instruct",
        keyPlaceholder = "nvapi-...",
        keyHintUrl = "build.nvidia.com",
        isOpenAiCompatible = true
    ),
    DEEPSEEK(
        displayName = "DeepSeek",
        shortName = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultPrimaryModel = "deepseek-chat",
        defaultFallbackModel = "deepseek-reasoner",
        keyPlaceholder = "sk-...",
        keyHintUrl = "platform.deepseek.com",
        isOpenAiCompatible = true
    ),
    GROQ(
        displayName = "Groq",
        shortName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultPrimaryModel = "llama-3.3-70b-versatile",
        defaultFallbackModel = "llama-3.1-8b-instant",
        keyPlaceholder = "gsk_...",
        keyHintUrl = "console.groq.com/keys",
        isOpenAiCompatible = true
    ),
    CUSTOM(
        displayName = "Свой сервер (OpenAI API)",
        shortName = "Другой",
        defaultBaseUrl = "",
        defaultPrimaryModel = "",
        defaultFallbackModel = "",
        keyPlaceholder = "API ключ (опционально для локального)",
        keyHintUrl = "Together, Mistral, xAI, Ollama, LM Studio…",
        isOpenAiCompatible = true
    );

    companion object {
        fun fromRaw(raw: String): AiProvider =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: GEMINI
    }
}

/**
 * Validates and normalizes an OpenAI-compatible Base URL.
 * Requires HTTPS for public hosts; allows HTTP for local/LAN and Tailscale private endpoints.
 */
fun normalizeOpenAiBaseUrl(rawUrl: String): Result<String> {
    val trimmed = rawUrl.trim()
        .removeSuffix("/")
        .removeSuffix("/chat/completions")
        .removeSuffix("/audio/speech")
        .removeSuffix("/")
    if (trimmed.isEmpty()) {
        return Result.failure(IllegalArgumentException("Укажите адрес API (Base URL) в Профиле."))
    }
    val uri = runCatching { URI(trimmed) }.getOrNull()
        ?: return Result.failure(IllegalArgumentException("Некорректный формат Base URL."))
    val scheme = uri.scheme?.lowercase().orEmpty()
    val host = uri.host?.lowercase().orEmpty()
    if (host.isBlank()) {
        return Result.failure(IllegalArgumentException("Некорректный адрес сервера в Base URL."))
    }
    val isPrivate = isPrivateOrTailscaleHost(host)
    if (scheme != "https" && !(scheme == "http" && isPrivate)) {
        return Result.failure(
            IllegalArgumentException("Используйте HTTPS для внешних серверов (HTTP разрешён только для локальной сети и Tailscale).")
        )
    }
    return Result.success(trimmed)
}

fun isTailscaleHost(rawHost: String): Boolean {
    val host = rawHost.trim().lowercase().removeSuffix(".")
    if (host.endsWith(".ts.net") || host == "ts.net") return true
    val parts = host.split(".")
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    // Tailscale CGNAT range: 100.64.0.0/10 (100.64.0.0 – 100.127.255.255)
    return octets[0] == 100 && octets[1] in 64..127
}

fun isPrivateOrTailscaleHost(rawHost: String): Boolean {
    val host = rawHost.trim().lowercase()
    return host == "localhost" ||
        host == "127.0.0.1" ||
        host == "10.0.2.2" ||
        host.startsWith("192.168.") ||
        host.startsWith("10.") ||
        isTailscaleHost(host)
}

fun isLocalHttpEndpoint(baseUrl: String): Boolean {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return false
    val host = uri.host?.lowercase().orEmpty()
    return uri.scheme?.lowercase() == "http" && isPrivateOrTailscaleHost(host)
}

/**
 * Returns true when the URL points to a LAN, localhost, or Tailscale host (HTTP or HTTPS).
 * Used to make API keys optional on private home servers secured by Tailscale.
 */
fun isPrivateOrTailscaleEndpoint(baseUrl: String): Boolean {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase().orEmpty()
    val host = uri.host?.lowercase().orEmpty()
    return (scheme == "http" || scheme == "https") && isPrivateOrTailscaleHost(host)
}

fun isTailscaleEndpoint(baseUrl: String): Boolean {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return false
    val host = uri.host?.lowercase().orEmpty()
    return isTailscaleHost(host)
}
