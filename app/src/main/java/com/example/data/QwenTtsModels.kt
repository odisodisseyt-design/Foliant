package com.example.data

/**
 * Models and presets for a self-hosted Qwen3-TTS companion server over Tailscale or LAN.
 */

const val QWEN_MODEL_VOICE_DESIGN_1_7B = "voicedesign_1.7b"
const val QWEN_MODEL_BASE_1_7B = "base_1.7b"
const val QWEN_MODEL_BASE_0_6B = "base_0.6b"

data class RemoteModelOption(
    val id: String,
    val label: String,
    val hint: String = "",
    val vramEstimate: String = "",
    val kind: String = "base" // "voice_design" | "base"
)

data class RemoteModelStatus(
    val activeModelId: String = "none",
    val busyState: String = "idle", // "idle" | "loading" | "generating"
    val gpuName: String = "",
    val vramUsedMb: Int = 0,
    val vramTotalMb: Int = 0,
    val availableModels: List<RemoteModelOption> = DEFAULT_QWEN_MODELS,
    val extendedApiSupported: Boolean = true,
    val message: String = ""
) {
    val isModelLoaded: Boolean
        get() = activeModelId.isNotBlank() && !activeModelId.equals("none", ignoreCase = true)

    val isBusy: Boolean
        get() = busyState.equals("loading", ignoreCase = true) ||
            busyState.equals("generating", ignoreCase = true)

    fun activeModelLabel(): String =
        availableModels.firstOrNull { it.id == activeModelId }?.label
            ?: if (isModelLoaded) activeModelId else "Не загружена"
}

data class VoiceProfileInfo(
    val voiceId: String,
    val displayName: String,
    val instruct: String = "",
    val language: String = "Russian",
    val refText: String = "",
    val xVectorOnly: Boolean = false,
    val durationSec: Double = 0.0,
    val hasSample: Boolean = true
)

data class VoiceDesignRequest(
    val voiceId: String,
    val displayName: String,
    val instruct: String,
    val language: String = "Russian",
    val refText: String = DEFAULT_VOICE_DESIGN_REF_TEXT,
    val xVectorOnly: Boolean = false,
    val overwrite: Boolean = true
)

data class BookNarratorProfile(
    val voiceId: String = "",
    val displayName: String = "",
    val styleInstruction: String = "",
    val preferredBaseModel: String = QWEN_MODEL_BASE_1_7B
)

val DEFAULT_QWEN_MODELS = listOf(
    RemoteModelOption(
        id = QWEN_MODEL_BASE_1_7B,
        label = "Base 1.7B",
        hint = "Лучшее качество озвучки глав по эталону",
        vramEstimate = "~5–6 ГБ",
        kind = "base"
    ),
    RemoteModelOption(
        id = QWEN_MODEL_BASE_0_6B,
        label = "Base 0.6B",
        hint = "Быстрее, с запасом памяти для RTX 3050",
        vramEstimate = "~3–4 ГБ",
        kind = "base"
    ),
    RemoteModelOption(
        id = QWEN_MODEL_VOICE_DESIGN_1_7B,
        label = "VoiceDesign 1.7B",
        hint = "Создание нового голоса по описанию",
        vramEstimate = "~5–6 ГБ",
        kind = "voice_design"
    )
)

val VOICE_DESIGN_LANGUAGES = listOf(
    "Russian" to "Русский",
    "Auto" to "Авто",
    "English" to "English"
)

data class VoiceDesignTagGroup(
    val title: String,
    val tags: List<String>
)

val VOICE_DESIGN_TAG_GROUPS = listOf(
    VoiceDesignTagGroup(
        title = "Пол и возраст",
        tags = listOf(
            "мужской голос 35–40 лет",
            "женский голос 30 лет",
            "зрелый мужской баритон 50+",
            "мягкий женский голос 45+",
            "молодой мужской голос"
        )
    ),
    VoiceDesignTagGroup(
        title = "Тембр",
        tags = listOf(
            "глубокий бархатный тембр",
            "тёплый уютный тембр",
            "чистый ясный тембр",
            "слегка хрипловатый тембр",
            "спокойный низкий тембр"
        )
    ),
    VoiceDesignTagGroup(
        title = "Манера и темп",
        tags = listOf(
            "спокойная подача аудиокниги",
            "неторопливый темп",
            "чёткая дикция и естественные паузы",
            "лёгкая теплота и выразительность",
            "нейтральное повествование без лишних эмоций"
        )
    )
)

const val DEFAULT_VOICE_DESIGN_REF_TEXT =
    "Добрый вечер. Устраивайтесь поудобнее — сейчас я начну читать эту историю спокойно, ясно и неторопливо."

fun slugifyVoiceId(raw: String): String {
    val translit = buildString {
        for (ch in raw.lowercase()) {
            append(
                when (ch) {
                    'а' -> "a"; 'б' -> "b"; 'в' -> "v"; 'г' -> "g"; 'д' -> "d"
                    'е', 'ё' -> "e"; 'ж' -> "zh"; 'з' -> "z"; 'и', 'й' -> "i"; 'к' -> "k"
                    'л' -> "l"; 'м' -> "m"; 'н' -> "n"; 'о' -> "o"; 'п' -> "p"
                    'р' -> "r"; 'с' -> "s"; 'т' -> "t"; 'у' -> "u"; 'ф' -> "f"
                    'х' -> "h"; 'ц' -> "ts"; 'ч' -> "ch"; 'ш' -> "sh"; 'щ' -> "sch"
                    'ы' -> "y"; 'э' -> "e"; 'ю' -> "yu"; 'я' -> "ya"
                    'ъ', 'ь' -> ""
                    in 'a'..'z', in '0'..'9' -> ch.toString()
                    else -> "_"
                }
            )
        }
    }
    return translit.replace(Regex("_+"), "_").trim('_').take(40)
}
