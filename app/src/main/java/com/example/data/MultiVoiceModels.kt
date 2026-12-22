package com.example.data

enum class NarrationCastMode(val label: String) {
    SINGLE_VOICE("Один голос"),
    MULTI_VOICE("По ролям (эксп.)");

    companion object {
        fun fromRaw(raw: String): NarrationCastMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SINGLE_VOICE
    }
}

data class VoiceRoleProfile(
    val id: String,
    val name: String,
    val genderAgeHint: String = "",
    val voiceId: String = "",
    val styleInstruction: String = "",
    val lineCount: Int = 0,
    val isNarrator: Boolean = false
)

data class ChapterVoiceSegment(
    val paragraphIndex: Int,
    val roleId: String,
    val roleName: String,
    val text: String
)

data class ChapterCastScript(
    val chapterIndex: Int,
    val segments: List<ChapterVoiceSegment> = emptyList(),
    val analyzedAt: Long = 0L
)

data class BookVoiceCast(
    val bookId: String,
    val roles: List<VoiceRoleProfile> = emptyList(),
    val chapterScripts: Map<Int, ChapterCastScript> = emptyMap(),
    val updatedAt: Long = 0L
)

val OPENAI_TTS_VOICES = listOf(
    GeminiVoiceOption("alloy", "alloy", "Нейтральный универсальный"),
    GeminiVoiceOption("ash", "ash", "Спокойный мужской"),
    GeminiVoiceOption("ballad", "ballad", "Тёплый бархатный"),
    GeminiVoiceOption("coral", "coral", "Мягкий женский"),
    GeminiVoiceOption("echo", "echo", "Глубокий мужской"),
    GeminiVoiceOption("fable", "fable", "Выразительный сказочник"),
    GeminiVoiceOption("nova", "nova", "Живой женский"),
    GeminiVoiceOption("onyx", "onyx", "Низкий зрелый мужской"),
    GeminiVoiceOption("sage", "sage", "Уверенный спокойный"),
    GeminiVoiceOption("shimmer", "shimmer", "Светлый женский"),
    GeminiVoiceOption("verse", "verse", "Динамичный актёрский")
)

fun suggestedVoicesForProvider(provider: NeuralTtsProvider): List<GeminiVoiceOption> =
    when (provider) {
        NeuralTtsProvider.GEMINI -> GEMINI_TTS_VOICES
        NeuralTtsProvider.OPENAI -> OPENAI_TTS_VOICES
        NeuralTtsProvider.OPENROUTER, NeuralTtsProvider.CUSTOM -> emptyList()
    }

const val NARRATOR_ROLE_ID = "narrator"

fun defaultNarratorRole(provider: NeuralTtsProvider, fallbackVoice: String): VoiceRoleProfile =
    VoiceRoleProfile(
        id = NARRATOR_ROLE_ID,
        name = "Рассказчик",
        genderAgeHint = "Основной голос автора",
        voiceId = fallbackVoice.ifBlank { provider.defaultVoice },
        styleInstruction = "Читай спокойно и выразительно, как опытный диктор аудиокниги на русском языке, с естественными паузами.",
        isNarrator = true
    )
