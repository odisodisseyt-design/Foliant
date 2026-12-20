package com.example.engine

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class TtsUiState(
    val initialized: Boolean = false,
    val speaking: Boolean = false,
    val paused: Boolean = false,
    val visible: Boolean = false,
    val activeParagraphIndex: Int = -1,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val selectedVoiceName: String? = null,
    val availableLanguages: List<String> = emptyList(),
    val selectedLanguageTag: String = "ru-RU",
    val sleepTimerMinutes: Int? = null,
    val sleepRemainingSeconds: Int? = null,
    val stopAtChapterEnd: Boolean = false,
    val errorMessage: String? = null
)

class TtsController(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tts: TextToSpeech? = null
    private var paragraphs: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var sleepJob: Job? = null

    private val _state = MutableStateFlow(TtsUiState())
    val state: StateFlow<TtsUiState> = _state.asStateFlow()

    var onParagraphChanged: ((Int) -> Unit)? = null
    var onChapterFinished: (() -> Boolean)? = null // returns true if next chapter loaded

    init {
        runCatching {
            tts = TextToSpeech(appContext, this)
        }.onFailure { err ->
            _state.update { it.copy(errorMessage = err.localizedMessage ?: "TTS недоступен на устройстве.") }
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _state.update { it.copy(initialized = false, errorMessage = "Движок озвучки не удалось запустить.") }
            return
        }
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                scope.launch {
                    handleUtteranceCompleted()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                scope.launch {
                    _state.update { it.copy(speaking = false, errorMessage = "Ошибка воспроизведения TTS.") }
                }
            }
        })

        val langs = runCatching {
            engine.availableLanguages?.map { it.toLanguageTag() }?.distinct()?.sorted().orEmpty()
        }.getOrDefault(emptyList())

        val defaultLocale = Locale.forLanguageTag("ru-RU")
        val langTag = if (engine.isLanguageAvailable(defaultLocale) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = defaultLocale
            "ru-RU"
        } else {
            val sys = Locale.getDefault()
            engine.language = sys
            sys.toLanguageTag()
        }

        engine.setSpeechRate(_state.value.speed)
        engine.setPitch(_state.value.pitch)

        _state.update {
            it.copy(
                initialized = true,
                availableLanguages = if (langs.isEmpty()) listOf(langTag, "en-US") else langs.take(24),
                selectedLanguageTag = langTag,
                errorMessage = null
            )
        }
    }

    fun startReading(items: List<String>, startIndex: Int, preferredLanguageCode: String? = null) {
        if (items.isEmpty()) return
        paragraphs = items
        currentIndex = startIndex.coerceIn(0, items.lastIndex)
        if (!preferredLanguageCode.isNullOrBlank() && _state.value.initialized) {
            val locale = Locale.forLanguageTag(
                when {
                    preferredLanguageCode.startsWith("ru", true) -> "ru-RU"
                    preferredLanguageCode.startsWith("en", true) -> "en-US"
                    else -> preferredLanguageCode
                }
            )
            if ((tts?.isLanguageAvailable(locale) ?: -1) >= TextToSpeech.LANG_AVAILABLE) {
                tts?.language = locale
                _state.update { it.copy(selectedLanguageTag = locale.toLanguageTag()) }
            }
        }
        _state.update {
            it.copy(visible = true, speaking = true, paused = false, activeParagraphIndex = currentIndex, errorMessage = null)
        }
        speakCurrent()
    }

    fun updateChapterParagraphs(items: List<String>, startIndex: Int = 0) {
        paragraphs = items
        currentIndex = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        if (_state.value.speaking) {
            speakCurrent()
        }
    }

    fun togglePlayPause() {
        val st = _state.value
        if (st.speaking) {
            tts?.stop()
            _state.update { it.copy(speaking = false, paused = true) }
        } else {
            if (paragraphs.isNotEmpty()) {
                _state.update { it.copy(speaking = true, paused = false, visible = true) }
                speakCurrent()
            }
        }
    }

    fun skipNext() {
        if (paragraphs.isEmpty()) return
        if (currentIndex < paragraphs.lastIndex) {
            currentIndex++
            speakCurrent()
        } else if (onChapterFinished?.invoke() == true) {
            // callback updates paragraphs and continues
        } else {
            stop()
        }
    }

    fun skipPrev() {
        if (paragraphs.isEmpty()) return
        if (currentIndex > 0) {
            currentIndex--
            speakCurrent()
        } else {
            speakCurrent()
        }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        tts?.setSpeechRate(clamped)
        _state.update { it.copy(speed = clamped) }
        if (_state.value.speaking) speakCurrent()
    }

    fun setPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.7f, 1.5f)
        tts?.setPitch(clamped)
        _state.update { it.copy(pitch = clamped) }
        if (_state.value.speaking) speakCurrent()
    }

    fun setLanguageTag(tag: String) {
        val locale = Locale.forLanguageTag(tag)
        tts?.language = locale
        val bestVoice: Voice? = runCatching {
            tts?.voices?.firstOrNull { it.locale.language == locale.language && !it.isNetworkConnectionRequired }
        }.getOrNull()
        if (bestVoice != null) runCatching { tts?.voice = bestVoice }
        _state.update { it.copy(selectedLanguageTag = tag, selectedVoiceName = bestVoice?.name) }
        if (_state.value.speaking) speakCurrent()
    }

    fun setSleepTimer(minutes: Int?, stopAtChapterEnd: Boolean = false) {
        sleepJob?.cancel()
        if (stopAtChapterEnd) {
            _state.update {
                it.copy(stopAtChapterEnd = true, sleepTimerMinutes = null, sleepRemainingSeconds = null)
            }
            return
        }
        if (minutes == null || minutes <= 0) {
            _state.update {
                it.copy(stopAtChapterEnd = false, sleepTimerMinutes = null, sleepRemainingSeconds = null)
            }
            return
        }
        _state.update {
            it.copy(stopAtChapterEnd = false, sleepTimerMinutes = minutes, sleepRemainingSeconds = minutes * 60)
        }
        sleepJob = scope.launch {
            var remaining = minutes * 60
            while (remaining > 0) {
                delay(1000L)
                remaining--
                _state.update { it.copy(sleepRemainingSeconds = remaining) }
            }
            stop()
        }
    }

    fun speakOneShot(text: String, languageHint: String? = null) {
        if (!_state.value.initialized || text.isBlank()) return
        if (!languageHint.isNullOrBlank()) {
            val tag = when {
                languageHint.contains("анг", true) || languageHint.equals("en", true) -> "en-US"
                languageHint.contains("рус", true) || languageHint.equals("ru", true) -> "ru-RU"
                else -> languageHint
            }
            runCatching {
                val loc = Locale.forLanguageTag(tag)
                if ((tts?.isLanguageAvailable(loc) ?: -1) >= TextToSpeech.LANG_AVAILABLE) {
                    tts?.language = loc
                }
            }
        }
        val params = Bundle()
        tts?.speak(text.take(400), TextToSpeech.QUEUE_FLUSH, params, "oneshot_${System.currentTimeMillis()}")
    }

    fun stop(hideBar: Boolean = false) {
        sleepJob?.cancel()
        tts?.stop()
        _state.update {
            it.copy(
                speaking = false,
                paused = false,
                visible = if (hideBar) false else it.visible,
                activeParagraphIndex = if (hideBar) -1 else currentIndex,
                sleepTimerMinutes = null,
                sleepRemainingSeconds = null,
                stopAtChapterEnd = false
            )
        }
    }

    private fun handleUtteranceCompleted() {
        if (!_state.value.speaking) return
        if (currentIndex < paragraphs.lastIndex) {
            currentIndex++
            speakCurrent()
        } else {
            if (_state.value.stopAtChapterEnd) {
                stop()
                return
            }
            val advanced = onChapterFinished?.invoke() ?: false
            if (!advanced) {
                stop()
            }
        }
    }

    private fun speakCurrent() {
        val text = paragraphs.getOrNull(currentIndex)?.trim().orEmpty()
        if (text.isEmpty()) {
            handleUtteranceCompleted()
            return
        }
        _state.update { it.copy(activeParagraphIndex = currentIndex, speaking = true, paused = false) }
        onParagraphChanged?.invoke(currentIndex)
        val params = Bundle()
        tts?.speak(text.take(3800), TextToSpeech.QUEUE_FLUSH, params, "p_$currentIndex")
    }

    fun release() {
        sleepJob?.cancel()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
