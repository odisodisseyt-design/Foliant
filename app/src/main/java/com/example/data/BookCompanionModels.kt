package com.example.data

enum class BookOpenAction {
    READ,
    TRANSLATE_ALL,
    OPEN_AUDIO
}

enum class TextDisplayMode(val label: String) {
    ORIGINAL("Оригинал"),
    TRANSLATED("Перевод"),
    BILINGUAL("Билингва");

    companion object {
        fun fromRaw(raw: String): TextDisplayMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ORIGINAL
    }
}

enum class TranslationStyle(val label: String, val promptGuidance: String) {
    LITERARY(
        "Литературный",
        "Переводи как опытный художественный переводчик: живой, естественный, богатый русский язык, сохраняй ритм, интонации, метафоры и характер речи персонажей."
    ),
    FAITHFUL(
        "Точный",
        "Переводи максимально близко к смыслу и структуре оригинала, сохраняя точную терминологию, авторские обороты и нюансы без вольных сокращений."
    ),
    ADAPTED(
        "Адаптация",
        "Переводи на лёгкий, современный и очень понятный русский язык, упрощая громоздкие конструкции и поясняя редкие идиомы внутри естественной фразы."
    );

    companion object {
        fun fromRaw(raw: String): TranslationStyle =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LITERARY
    }
}

enum class ChapterTranslationStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
    ERROR;

    companion object {
        fun fromRaw(raw: String): ChapterTranslationStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

data class TranslatedChapter(
    val chapterIndex: Int,
    val translatedTitle: String = "",
    val blocks: Map<Int, String> = emptyMap(),
    val status: ChapterTranslationStatus = ChapterTranslationStatus.PENDING,
    val errorMessage: String? = null,
    val updatedAt: Long = 0L
)

data class GlossaryEntry(
    val id: String,
    val original: String,
    val translation: String,
    val category: String = "Термин",
    val note: String = "",
    val manualOverride: Boolean = false
)

data class CharacterEntry(
    val name: String,
    val role: String = "",
    val description: String = "",
    val relations: String = "",
    val firstAppearanceChapter: Int = 1
)

data class HandbookItem(
    val title: String,
    val category: String = "Место",
    val description: String = "",
    val firstAppearanceChapter: Int = 1
)

data class BookHandbook(
    val coveredUpToChapter: Int = -1,
    val summary: String = "",
    val characters: List<CharacterEntry> = emptyList(),
    val placesAndTerms: List<HandbookItem> = emptyList(),
    val updatedAt: Long = 0L
)

data class BookCompanionData(
    val displayMode: TextDisplayMode = TextDisplayMode.ORIGINAL,
    val style: TranslationStyle = TranslationStyle.LITERARY,
    val translations: Map<Int, TranslatedChapter> = emptyMap(),
    val glossary: List<GlossaryEntry> = emptyList(),
    val handbook: BookHandbook? = null
)

// --- Dual-mode Russian TTS models ---

enum class TtsEngineMode(val label: String) {
    SYSTEM_OFFLINE("Системный"),
    NEURAL_GEMINI("Нейро-диктор");

    companion object {
        fun fromRaw(raw: String): TtsEngineMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SYSTEM_OFFLINE
    }
}

enum class TtsPausePreset(
    val label: String,
    val commaPauseMs: Long,
    val clausePauseMs: Long,
    val sentencePauseMs: Long,
    val paragraphPauseMs: Long
) {
    SHORT("Короткие", 80L, 160L, 260L, 340L),
    NATURAL("Естественные", 150L, 280L, 460L, 660L),
    LONG("Длинные", 240L, 420L, 700L, 960L);

    companion object {
        fun fromRaw(raw: String): TtsPausePreset =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NATURAL
    }
}

enum class TtsVoiceStyle(val label: String, val instruction: String) {
    CALM_NARRATOR(
        "Спокойный",
        "Читай как спокойный, вдумчивый диктор аудиокниги на чистом русском языке, с естественными паузами на запятых и точках."
    ),
    EXPRESSIVE(
        "Выразительный",
        "Читай выразительно и живо, как профессиональный актёр озвучки, передавая интонации диалогов, вопросов и пауз."
    ),
    COZY_EVENING(
        "Вечерний",
        "Читай мягко, тепло и размеренно, идеально для спокойного вечернего прослушивания перед сном."
    ),
    ENERGETIC(
        "Бодрый",
        "Читай чётко, уверенно и в бодром темпе, с хорошей дикцией и понятными логическими паузами."
    );

    companion object {
        fun fromRaw(raw: String): TtsVoiceStyle =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CALM_NARRATOR
    }
}

data class GeminiVoiceOption(
    val id: String,
    val label: String,
    val hint: String
)

val GEMINI_TTS_VOICES = listOf(
    GeminiVoiceOption("Kore", "Kore", "Тёплый женский"),
    GeminiVoiceOption("Aoede", "Aoede", "Мягкий женский"),
    GeminiVoiceOption("Leda", "Leda", "Чистый женский"),
    GeminiVoiceOption("Charon", "Charon", "Глубокий мужской"),
    GeminiVoiceOption("Puck", "Puck", "Живой мужской"),
    GeminiVoiceOption("Fenrir", "Fenrir", "Выразительный мужской")
)

data class TranslationJobProgress(
    val running: Boolean = false,
    val paused: Boolean = false,
    val currentChapterIndex: Int = -1,
    val totalChapters: Int = 0,
    val completedChapters: Int = 0,
    val statusText: String = "",
    val errorMessage: String? = null
)

enum class NeuralTtsProvider(
    val displayName: String,
    val shortName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val defaultVoice: String,
    val keyPlaceholder: String,
    val keyHintUrl: String,
    val isOpenAiCompatible: Boolean,
    val matchingTextProvider: AiProvider?
) {
    GEMINI(
        displayName = "Google Gemini",
        shortName = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/models",
        defaultModel = DEFAULT_GEMINI_TTS_MODEL,
        defaultVoice = "Kore",
        keyPlaceholder = "AIza...",
        keyHintUrl = "aistudio.google.com/apikey",
        isOpenAiCompatible = false,
        matchingTextProvider = AiProvider.GEMINI
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        shortName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "fish-audio/s3-pro:free",
        defaultVoice = "",
        keyPlaceholder = "sk-or-v1-...",
        keyHintUrl = "openrouter.ai/keys",
        isOpenAiCompatible = true,
        matchingTextProvider = AiProvider.OPENROUTER
    ),
    OPENAI(
        displayName = "OpenAI",
        shortName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini-tts",
        defaultVoice = "alloy",
        keyPlaceholder = "sk-...",
        keyHintUrl = "platform.openai.com/api-keys",
        isOpenAiCompatible = true,
        matchingTextProvider = AiProvider.OPENAI
    ),
    CUSTOM(
        displayName = "Свой сервер (/audio/speech)",
        shortName = "Другой",
        defaultBaseUrl = "",
        defaultModel = "",
        defaultVoice = "",
        keyPlaceholder = "API ключ (опционально для локального)",
        keyHintUrl = "OpenAI-совместимый /v1/audio/speech (Kokoro, Fish Audio, SiliconFlow…)",
        isOpenAiCompatible = true,
        matchingTextProvider = null
    );

    companion object {
        fun fromRaw(raw: String): NeuralTtsProvider =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: GEMINI
    }
}

enum class AudioContainer(val extension: String) {
    PCM_24K("pcm"),
    MP3("mp3"),
    WAV("wav"),
    OGG("ogg")
}

data class TtsSettingsData(
    val engineMode: TtsEngineMode = TtsEngineMode.SYSTEM_OFFLINE,
    val neuralTtsProvider: NeuralTtsProvider = NeuralTtsProvider.GEMINI,
    val neuralTtsModel: String = DEFAULT_GEMINI_TTS_MODEL,
    val neuralTtsVoice: String = "Kore",
    val neuralTtsCustomBaseUrl: String = "",
    val neuralTtsApiKey: String = "",
    val geminiVoiceName: String = "Kore",
    val geminiVoiceStyle: TtsVoiceStyle = TtsVoiceStyle.CALM_NARRATOR,
    val geminiTtsModel: String = DEFAULT_GEMINI_TTS_MODEL,
    val pausePreset: TtsPausePreset = TtsPausePreset.NATURAL,
    val expressiveIntonation: Boolean = true,
    val systemVoiceName: String? = null
) {
    val effectiveTtsBaseUrl: String
        get() = if (neuralTtsProvider == NeuralTtsProvider.CUSTOM) {
            neuralTtsCustomBaseUrl.trim()
        } else {
            neuralTtsProvider.defaultBaseUrl
        }
}

const val DEFAULT_GEMINI_TTS_MODEL = "gemini-3.8-flash-tts"
const val FALLBACK_GEMINI_TTS_MODEL = "gemini-3.8-flash-lite-tts"
