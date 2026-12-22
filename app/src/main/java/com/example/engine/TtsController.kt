package com.example.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.data.AiCompanionService
import com.example.data.AudioContainer
import com.example.data.BlockKind
import com.example.data.BookCompanionStore
import com.example.data.DEFAULT_GEMINI_TTS_MODEL
import com.example.data.GeminiSettingsStore
import com.example.data.NeuralTtsProvider
import com.example.data.TtsEngineMode
import com.example.data.TtsPausePreset
import com.example.data.TtsVoiceStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

private const val TAG = "TtsController"

data class SystemVoiceOption(
    val name: String,
    val displayLabel: String,
    val quality: Int,
    val isOffline: Boolean
)

data class TtsParagraphItem(
    val text: String,
    val kind: BlockKind = BlockKind.PARAGRAPH
)

data class TtsUiState(
    val initialized: Boolean = false,
    val speaking: Boolean = false,
    val buffering: Boolean = false,
    val paused: Boolean = false,
    val visible: Boolean = false,
    val activeParagraphIndex: Int = -1,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val engineMode: TtsEngineMode = TtsEngineMode.SYSTEM_OFFLINE,
    val neuralTtsProvider: NeuralTtsProvider = NeuralTtsProvider.GEMINI,
    val neuralTtsModel: String = DEFAULT_GEMINI_TTS_MODEL,
    val neuralTtsVoice: String = "Kore",
    val geminiVoiceName: String = "Kore",
    val geminiVoiceStyle: TtsVoiceStyle = TtsVoiceStyle.CALM_NARRATOR,
    val pausePreset: TtsPausePreset = TtsPausePreset.NATURAL,
    val expressiveIntonation: Boolean = true,
    val selectedVoiceName: String? = null,
    val availableSystemVoices: List<SystemVoiceOption> = emptyList(),
    val availableLanguages: List<String> = emptyList(),
    val selectedLanguageTag: String = "ru-RU",
    val sleepTimerMinutes: Int? = null,
    val sleepRemainingSeconds: Int? = null,
    val stopAtChapterEnd: Boolean = false,
    val errorMessage: String? = null,
    val neuralFallbackSuggested: Boolean = false
)

private data class CachedAudioClip(
    val file: File?,
    val bytes: ByteArray,
    val container: AudioContainer
)

class TtsController(
    context: Context,
    private val settingsStore: GeminiSettingsStore? = null,
    private val companionService: AiCompanionService? = null,
    private val companionStore: BookCompanionStore? = null
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tts: TextToSpeech? = null
    private var audioTrack: AudioTrack? = null
    private var mediaPlayer: MediaPlayer? = null
    private var neuralJob: Job? = null
    private var prefetchJob: Deferred<CachedAudioClip?>? = null
    private var prefetchedKey: String? = null
    private var sleepJob: Job? = null

    private var items: List<TtsParagraphItem> = emptyList()
    private var currentBookId: String = "default"
    private var currentIndex: Int = 0
    private var playbackToken: Long = 0L
    private var pendingSegments: List<SpeechSegment> = emptyList()
    private var currentSegmentIndex: Int = 0

    private val _state = MutableStateFlow(
        settingsStore?.getTtsSettings()?.let { saved ->
            TtsUiState(
                engineMode = saved.engineMode,
                neuralTtsProvider = saved.neuralTtsProvider,
                neuralTtsModel = saved.neuralTtsModel,
                neuralTtsVoice = saved.neuralTtsVoice,
                geminiVoiceName = saved.geminiVoiceName,
                geminiVoiceStyle = saved.geminiVoiceStyle,
                pausePreset = saved.pausePreset,
                expressiveIntonation = saved.expressiveIntonation,
                selectedVoiceName = saved.systemVoiceName
            )
        } ?: TtsUiState()
    )
    val state: StateFlow<TtsUiState> = _state.asStateFlow()

    var onParagraphChanged: ((Int) -> Unit)? = null
    var onChapterFinished: (() -> Boolean)? = null

    init {
        runCatching {
            tts = TextToSpeech(appContext, this)
        }.onFailure { err ->
            _state.update { it.copy(errorMessage = err.localizedMessage ?: "TTS недоступен на устройстве.") }
        }
        settingsStore?.let { store ->
            scope.launch {
                store.ttsSettings.collect { saved ->
                    _state.update { st ->
                        st.copy(
                            neuralTtsProvider = saved.neuralTtsProvider,
                            neuralTtsModel = saved.neuralTtsModel,
                            neuralTtsVoice = saved.neuralTtsVoice,
                            geminiVoiceName = saved.geminiVoiceName,
                            geminiVoiceStyle = saved.geminiVoiceStyle
                        )
                    }
                }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _state.update { it.copy(initialized = false, errorMessage = "Системный движок озвучки не удалось запустить.") }
            return
        }
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == null) return
                scope.launch { handleSystemUtteranceDone(utteranceId) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == null || !utteranceId.startsWith("seg_${playbackToken}_")) return
                scope.launch {
                    _state.update { it.copy(speaking = false, buffering = false, errorMessage = "Ошибка воспроизведения системного TTS.") }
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

        val voiceOptions = loadVoicesForLanguage(engine, Locale.forLanguageTag(langTag).language)
        val savedName = _state.value.selectedVoiceName
        val chosenVoice = voiceOptions.firstOrNull { it.name == savedName } ?: voiceOptions.firstOrNull()
        chosenVoice?.let { applySystemVoice(engine, it.name) }

        engine.setSpeechRate(_state.value.speed)
        engine.setPitch(_state.value.pitch)

        _state.update {
            it.copy(
                initialized = true,
                availableLanguages = if (langs.isEmpty()) listOf(langTag, "en-US") else langs.take(24),
                selectedLanguageTag = langTag,
                availableSystemVoices = voiceOptions,
                selectedVoiceName = chosenVoice?.name,
                errorMessage = null
            )
        }
    }

    private fun loadVoicesForLanguage(engine: TextToSpeech, langPrefix: String): List<SystemVoiceOption> {
        return runCatching {
            val filtered = engine.voices.orEmpty()
                .filter { it.locale.language.equals(langPrefix, ignoreCase = true) }
                .sortedWith(
                    compareByDescending<Voice> { it.quality }
                        .thenBy { it.isNetworkConnectionRequired }
                        .thenBy { it.name }
                )
            filtered.take(12).mapIndexed { idx, v ->
                val tag = if (v.isNetworkConnectionRequired) "онлайн" else "офлайн"
                val qualityBadge = when {
                    v.quality >= Voice.QUALITY_VERY_HIGH -> "HD"
                    v.quality >= Voice.QUALITY_HIGH -> "Высокое"
                    else -> "Станд."
                }
                val shortCode = v.name.substringAfterLast("-").take(10).ifBlank { "Голос ${idx + 1}" }
                SystemVoiceOption(
                    name = v.name,
                    displayLabel = "$shortCode • $qualityBadge ($tag)",
                    quality = v.quality,
                    isOffline = !v.isNetworkConnectionRequired
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun applySystemVoice(engine: TextToSpeech, voiceName: String) {
        runCatching {
            engine.voices?.firstOrNull { it.name == voiceName }?.let { engine.voice = it }
        }
    }

    fun startReading(
        paragraphs: List<String>,
        startIndex: Int,
        preferredLanguageCode: String? = null,
        bookId: String = "default"
    ) {
        startReadingItems(
            paragraphItems = paragraphs.map { TtsParagraphItem(it, BlockKind.PARAGRAPH) },
            startIndex = startIndex,
            preferredLanguageCode = preferredLanguageCode,
            bookId = bookId
        )
    }

    fun startReadingItems(
        paragraphItems: List<TtsParagraphItem>,
        startIndex: Int,
        preferredLanguageCode: String? = null,
        bookId: String = "default"
    ) {
        if (paragraphItems.isEmpty()) return
        currentBookId = bookId
        items = paragraphItems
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
                val updatedVoices = tts?.let { loadVoicesForLanguage(it, locale.language) }.orEmpty()
                val chosen = updatedVoices.firstOrNull { it.name == _state.value.selectedVoiceName }
                    ?: updatedVoices.firstOrNull()
                chosen?.let { v -> tts?.let { applySystemVoice(it, v.name) } }
                _state.update {
                    it.copy(
                        selectedLanguageTag = locale.toLanguageTag(),
                        availableSystemVoices = updatedVoices,
                        selectedVoiceName = chosen?.name
                    )
                }
            }
        }

        _state.update {
            it.copy(
                visible = true,
                speaking = true,
                paused = false,
                activeParagraphIndex = currentIndex,
                errorMessage = null,
                neuralFallbackSuggested = false
            )
        }
        speakCurrent()
    }

    fun updateChapterParagraphs(paragraphs: List<String>, startIndex: Int = 0) {
        updateChapterItems(paragraphs.map { TtsParagraphItem(it, BlockKind.PARAGRAPH) }, startIndex)
    }

    fun updateChapterItems(paragraphItems: List<TtsParagraphItem>, startIndex: Int = 0) {
        items = paragraphItems
        currentIndex = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        cancelPrefetch()
        if (_state.value.speaking) {
            speakCurrent()
        }
    }

    fun togglePlayPause() {
        val st = _state.value
        if (st.speaking || st.buffering) {
            stopActivePlaybackOnly()
            _state.update { it.copy(speaking = false, buffering = false, paused = true) }
        } else if (items.isNotEmpty()) {
            _state.update {
                it.copy(
                    speaking = true,
                    paused = false,
                    visible = true,
                    errorMessage = null,
                    neuralFallbackSuggested = false
                )
            }
            speakCurrent()
        }
    }

    fun skipNext() {
        if (items.isEmpty()) return
        if (currentIndex < items.lastIndex) {
            currentIndex++
            speakCurrent()
        } else if (onChapterFinished?.invoke() == true) {
            // callback loads next chapter
        } else {
            stop()
        }
    }

    fun skipPrev() {
        if (items.isEmpty()) return
        if (currentIndex > 0) currentIndex--
        speakCurrent()
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        tts?.setSpeechRate(clamped)
        _state.update { it.copy(speed = clamped) }
        audioTrack?.let { track ->
            runCatching {
                track.playbackParams = PlaybackParams().setSpeed(clamped).setPitch(_state.value.pitch)
            }
        }
        mediaPlayer?.let { mp ->
            runCatching {
                mp.playbackParams = mp.playbackParams.setSpeed(clamped).setPitch(_state.value.pitch)
            }
        }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.7f, 1.5f)
        tts?.setPitch(clamped)
        _state.update { it.copy(pitch = clamped) }
        audioTrack?.let { track ->
            runCatching {
                track.playbackParams = PlaybackParams().setSpeed(_state.value.speed).setPitch(clamped)
            }
        }
        mediaPlayer?.let { mp ->
            runCatching {
                mp.playbackParams = mp.playbackParams.setSpeed(_state.value.speed).setPitch(clamped)
            }
        }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setEngineMode(mode: TtsEngineMode) {
        if (mode == _state.value.engineMode) return
        val wasActive = _state.value.speaking || _state.value.buffering
        stopActivePlaybackOnly()
        cancelPrefetch()
        settingsStore?.updateTtsSettings { it.copy(engineMode = mode) }
        _state.update {
            it.copy(
                engineMode = mode,
                errorMessage = null,
                neuralFallbackSuggested = false,
                buffering = false
            )
        }
        if (wasActive && items.isNotEmpty()) {
            speakCurrent()
        }
    }

    fun setNeuralTtsProvider(provider: NeuralTtsProvider) {
        if (provider == _state.value.neuralTtsProvider) return
        val wasActive = _state.value.speaking || _state.value.buffering
        stopActivePlaybackOnly()
        cancelPrefetch()
        settingsStore?.selectNeuralTtsProvider(provider)
        val updated = settingsStore?.getTtsSettings()
        _state.update {
            it.copy(
                neuralTtsProvider = provider,
                neuralTtsModel = updated?.neuralTtsModel ?: provider.defaultModel,
                neuralTtsVoice = updated?.neuralTtsVoice ?: provider.defaultVoice,
                errorMessage = null,
                neuralFallbackSuggested = false,
                buffering = false
            )
        }
        if (wasActive && _state.value.engineMode == TtsEngineMode.NEURAL_GEMINI && items.isNotEmpty()) {
            speakCurrent()
        }
    }

    fun setGeminiVoice(voiceName: String) {
        settingsStore?.updateTtsSettings { it.copy(geminiVoiceName = voiceName) }
        cancelPrefetch()
        _state.update {
            it.copy(
                geminiVoiceName = voiceName,
                neuralTtsVoice = if (it.neuralTtsProvider == NeuralTtsProvider.GEMINI) voiceName else it.neuralTtsVoice,
                errorMessage = null
            )
        }
        if ((_state.value.speaking || _state.value.buffering) &&
            _state.value.engineMode == TtsEngineMode.NEURAL_GEMINI &&
            _state.value.neuralTtsProvider == NeuralTtsProvider.GEMINI
        ) {
            speakCurrent()
        }
    }

    fun setGeminiStyle(style: TtsVoiceStyle) {
        settingsStore?.updateTtsSettings { it.copy(geminiVoiceStyle = style) }
        cancelPrefetch()
        _state.update { it.copy(geminiVoiceStyle = style, errorMessage = null) }
        if ((_state.value.speaking || _state.value.buffering) &&
            _state.value.engineMode == TtsEngineMode.NEURAL_GEMINI &&
            _state.value.neuralTtsProvider == NeuralTtsProvider.GEMINI
        ) {
            speakCurrent()
        }
    }

    fun setPausePreset(preset: TtsPausePreset) {
        settingsStore?.updateTtsSettings { it.copy(pausePreset = preset) }
        _state.update { it.copy(pausePreset = preset) }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setExpressiveIntonation(enabled: Boolean) {
        settingsStore?.updateTtsSettings { it.copy(expressiveIntonation = enabled) }
        _state.update { it.copy(expressiveIntonation = enabled) }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setSystemVoice(voiceName: String) {
        settingsStore?.updateTtsSettings { it.copy(systemVoiceName = voiceName) }
        tts?.let { applySystemVoice(it, voiceName) }
        _state.update { it.copy(selectedVoiceName = voiceName) }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setLanguageTag(tag: String) {
        val locale = Locale.forLanguageTag(tag)
        tts?.language = locale
        val updatedVoices = tts?.let { loadVoicesForLanguage(it, locale.language) }.orEmpty()
        val chosen = updatedVoices.firstOrNull()
        chosen?.let { v -> tts?.let { applySystemVoice(it, v.name) } }
        _state.update {
            it.copy(
                selectedLanguageTag = tag,
                availableSystemVoices = updatedVoices,
                selectedVoiceName = chosen?.name
            )
        }
        if (_state.value.speaking && _state.value.engineMode == TtsEngineMode.SYSTEM_OFFLINE) {
            speakCurrent()
        }
    }

    fun setSleepTimer(minutes: Int?, stopAtChapterEnd: Boolean = false) {
        sleepJob?.cancel()
        if (stopAtChapterEnd) {
            _state.update { it.copy(stopAtChapterEnd = true, sleepTimerMinutes = null, sleepRemainingSeconds = null) }
            return
        }
        if (minutes == null || minutes <= 0) {
            _state.update { it.copy(stopAtChapterEnd = false, sleepTimerMinutes = null, sleepRemainingSeconds = null) }
            return
        }
        _state.update { it.copy(stopAtChapterEnd = false, sleepTimerMinutes = minutes, sleepRemainingSeconds = minutes * 60) }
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
        val normalized = if (_state.value.selectedLanguageTag.startsWith("ru", true)) {
            RussianTtsProsody.normalizeForRussianSpeech(text.take(400))
        } else text.take(400)
        tts?.speak(normalized, TextToSpeech.QUEUE_FLUSH, Bundle(), "oneshot_${System.currentTimeMillis()}")
    }

    fun stop(hideBar: Boolean = false) {
        sleepJob?.cancel()
        stopActivePlaybackOnly()
        cancelPrefetch()
        _state.update {
            it.copy(
                speaking = false,
                buffering = false,
                paused = false,
                visible = if (hideBar) false else it.visible,
                activeParagraphIndex = if (hideBar) -1 else currentIndex,
                sleepTimerMinutes = null,
                sleepRemainingSeconds = null,
                stopAtChapterEnd = false,
                errorMessage = null,
                neuralFallbackSuggested = false
            )
        }
    }

    private fun stopActivePlaybackOnly() {
        playbackToken++
        neuralJob?.cancel()
        neuralJob = null
        releaseAudioTrack()
        releaseMediaPlayer()
        tts?.stop()
    }

    private fun cancelPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchedKey = null
    }

    private fun releaseAudioTrack() {
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
            runCatching { track.release() }
        }
    }

    private fun releaseMediaPlayer() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }

    private fun handleParagraphFinished() {
        if (!_state.value.speaking && !_state.value.buffering) return
        if (currentIndex < items.lastIndex) {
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
        val item = items.getOrNull(currentIndex)
        val rawText = item?.text?.trim().orEmpty()
        if (item == null || rawText.isEmpty()) {
            handleParagraphFinished()
            return
        }

        stopActivePlaybackOnly()
        val token = playbackToken
        _state.update {
            it.copy(
                activeParagraphIndex = currentIndex,
                speaking = true,
                paused = false,
                errorMessage = null,
                neuralFallbackSuggested = false
            )
        }
        onParagraphChanged?.invoke(currentIndex)

        if (_state.value.engineMode == TtsEngineMode.NEURAL_GEMINI && companionService != null) {
            speakWithGeminiNeural(item, token)
        } else {
            speakWithSystemRussian(item, token)
        }
    }

    // --- System offline Russian TTS with punctuation pauses & intonation ---

    private fun speakWithSystemRussian(item: TtsParagraphItem, token: Long) {
        val engine = tts ?: run {
            _state.update { it.copy(speaking = false, errorMessage = "Системный TTS недоступен.") }
            return
        }
        val st = _state.value
        val isRussian = st.selectedLanguageTag.startsWith("ru", true) || item.text.any { it in '\u0400'..'\u04FF' }
        pendingSegments = if (isRussian) {
            RussianTtsProsody.buildSegments(
                rawParagraph = item.text,
                kind = item.kind,
                preset = st.pausePreset,
                expressiveIntonation = st.expressiveIntonation
            )
        } else {
            listOf(SpeechSegment(item.text.take(3600), st.pausePreset.paragraphPauseMs))
        }
        if (pendingSegments.isEmpty()) {
            handleParagraphFinished()
            return
        }
        currentSegmentIndex = 0
        _state.update { it.copy(buffering = false) }
        enqueueCurrentSystemSegment(engine, token)
    }

    private fun enqueueCurrentSystemSegment(engine: TextToSpeech, token: Long) {
        if (token != playbackToken) return
        val seg = pendingSegments.getOrNull(currentSegmentIndex) ?: run {
            handleParagraphFinished()
            return
        }
        val st = _state.value
        engine.setPitch((st.pitch * seg.pitchMultiplier).coerceIn(0.65f, 1.6f))
        engine.setSpeechRate((st.speed * seg.rateMultiplier).coerceIn(0.5f, 2.5f))

        val isLast = currentSegmentIndex == pendingSegments.lastIndex
        val utterId = if (isLast) "seg_${token}_end_$currentSegmentIndex" else "seg_${token}_mid_$currentSegmentIndex"
        val silenceId = "sil_${token}_$currentSegmentIndex"

        engine.speak(seg.text.take(3600), TextToSpeech.QUEUE_FLUSH, Bundle(), utterId)
        if (seg.pauseAfterMs > 0L) {
            engine.playSilentUtterance(seg.pauseAfterMs, TextToSpeech.QUEUE_ADD, silenceId)
        }
    }

    private fun handleSystemUtteranceDone(utteranceId: String) {
        val tokenPrefix = "seg_${playbackToken}_"
        val silPrefix = "sil_${playbackToken}_"
        if (!utteranceId.startsWith(tokenPrefix) && !utteranceId.startsWith(silPrefix)) return

        // If utterance had a trailing silence, wait for the silence utterance to finish
        val segIdx = utteranceId.substringAfterLast('_').toIntOrNull() ?: return
        if (utteranceId.startsWith(tokenPrefix)) {
            val seg = pendingSegments.getOrNull(segIdx)
            if (seg != null && seg.pauseAfterMs > 0L) return
        }

        if (segIdx != currentSegmentIndex) return
        val nextSegIdx = currentSegmentIndex + 1
        if (nextSegIdx < pendingSegments.size) {
            currentSegmentIndex = nextSegIdx
            tts?.let { enqueueCurrentSystemSegment(it, playbackToken) }
        } else {
            handleParagraphFinished()
        }
    }

    // --- Multi-provider Neural Russian TTS with caching & next-paragraph prefetch ---

    private fun speakWithGeminiNeural(item: TtsParagraphItem, token: Long) {
        val service = companionService ?: return
        val st = _state.value
        val saved = settingsStore?.getTtsSettings()
        val provider = saved?.neuralTtsProvider ?: st.neuralTtsProvider
        val model = saved?.neuralTtsModel?.ifBlank { provider.defaultModel } ?: provider.defaultModel
        val voiceName = if (provider == NeuralTtsProvider.GEMINI) {
            saved?.geminiVoiceName?.ifBlank { "Kore" } ?: st.geminiVoiceName
        } else {
            saved?.neuralTtsVoice.orEmpty()
        }
        val style = saved?.geminiVoiceStyle ?: st.geminiVoiceStyle
        val customBaseUrl = saved?.neuralTtsCustomBaseUrl.orEmpty()
        val text = RussianTtsProsody.normalizeForRussianSpeech(item.text).ifBlank { item.text.trim() }
        val cacheModelKey = buildNeuralTtsCacheModelKey(provider, customBaseUrl, model)
        val styleKey = buildNeuralTtsStyleKey(provider, style)
        val cacheKey = "$currentBookId|$cacheModelKey|$voiceName|$styleKey|$text"

        neuralJob = scope.launch {
            _state.update {
                it.copy(
                    buffering = true,
                    errorMessage = null,
                    neuralFallbackSuggested = false,
                    neuralTtsProvider = provider,
                    neuralTtsModel = model,
                    neuralTtsVoice = voiceName
                )
            }
            try {
                val clip = if (prefetchedKey == cacheKey && prefetchJob != null) {
                    val result = prefetchJob?.await()
                    cancelPrefetch()
                    result
                } else {
                    loadOrSynthesizeAudio(service, provider, cacheModelKey, model, voiceName, style, styleKey, customBaseUrl, text)
                } ?: throw IllegalStateException("Не удалось получить аудио от ${provider.shortName}.")

                if (token != playbackToken || !isActive) return@launch

                // Start prefetching next paragraph while current plays
                schedulePrefetchForNext(provider, cacheModelKey, model, voiceName, style, styleKey, customBaseUrl)

                _state.update { it.copy(buffering = false, speaking = true) }
                if (clip.container == AudioContainer.PCM_24K) {
                    playPcm24k(clip.bytes, token)
                } else {
                    playEncodedAudio(clip, token)
                }

                if (token != playbackToken || !isActive) return@launch
                val pauseMs = st.pausePreset.paragraphPauseMs
                if (pauseMs > 0L) delay(pauseMs)
                if (token == playbackToken && isActive && _state.value.speaking) {
                    handleParagraphFinished()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token != playbackToken) return@launch
                Log.w(TAG, "Neural TTS error (${provider.name})", e)
                _state.update {
                    it.copy(
                        speaking = false,
                        buffering = false,
                        paused = true,
                        errorMessage = e.localizedMessage ?: "Ошибка нейро-озвучки (${provider.shortName}).",
                        neuralFallbackSuggested = true
                    )
                }
            }
        }
    }

    private fun schedulePrefetchForNext(
        provider: NeuralTtsProvider,
        cacheModelKey: String,
        model: String,
        voiceName: String,
        style: TtsVoiceStyle,
        styleKey: String,
        customBaseUrl: String
    ) {
        val nextItem = items.getOrNull(currentIndex + 1) ?: return
        val nextText = RussianTtsProsody.normalizeForRussianSpeech(nextItem.text).ifBlank { nextItem.text.trim() }
        if (nextText.isBlank()) return
        val key = "$currentBookId|$cacheModelKey|$voiceName|$styleKey|$nextText"
        if (prefetchedKey == key) return
        cancelPrefetch()
        val service = companionService ?: return
        prefetchedKey = key
        prefetchJob = scope.async(Dispatchers.IO) {
            runCatching {
                loadOrSynthesizeAudio(service, provider, cacheModelKey, model, voiceName, style, styleKey, customBaseUrl, nextText)
            }.getOrNull()
        }
    }

    private suspend fun loadOrSynthesizeAudio(
        service: AiCompanionService,
        provider: NeuralTtsProvider,
        cacheModelKey: String,
        model: String,
        voiceName: String,
        style: TtsVoiceStyle,
        styleKey: String,
        customBaseUrl: String,
        text: String
    ): CachedAudioClip = withContext(Dispatchers.IO) {
        companionStore?.findCachedAudio(currentBookId, cacheModelKey, voiceName, styleKey, text)?.let { (file, container) ->
            val bytes = companionStore.readCachedAudio(file)
            if (bytes != null) {
                return@withContext CachedAudioClip(file = file, bytes = bytes, container = container)
            }
        }
        val audio = service.synthesizeSpeech(
            provider = provider,
            text = text,
            model = model,
            voiceName = voiceName,
            style = style,
            customBaseUrl = customBaseUrl
        )
        val cacheFile = companionStore?.audioCacheFile(
            bookId = currentBookId,
            model = cacheModelKey,
            voiceName = voiceName,
            styleId = styleKey,
            text = text,
            extension = audio.container.extension
        )
        if (cacheFile != null) {
            companionStore.saveCachedAudio(cacheFile, audio.pcmBytes)
        }
        CachedAudioClip(file = cacheFile, bytes = audio.pcmBytes, container = audio.container)
    }

    private suspend fun playEncodedAudio(clip: CachedAudioClip, token: Long) {
        val tempFile = if (clip.file == null || !clip.file.exists()) {
            withContext(Dispatchers.IO) {
                File.createTempFile("foliant_tts_", ".${clip.container.extension}", appContext.cacheDir).apply {
                    writeBytes(clip.bytes)
                }
            }
        } else null
        val sourceFile = clip.file?.takeIf { it.exists() } ?: tempFile ?: return

        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val mp = MediaPlayer()
                mediaPlayer = mp
                cont.invokeOnCancellation {
                    if (mediaPlayer === mp) releaseMediaPlayer() else runCatching { mp.release() }
                }
                try {
                    mp.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    mp.setDataSource(sourceFile.absolutePath)
                    mp.setOnCompletionListener {
                        if (cont.isActive) cont.resume(Unit)
                    }
                    mp.setOnErrorListener { _, _, _ ->
                        if (cont.isActive) cont.resume(Unit)
                        true
                    }
                    mp.prepare()
                    if (token != playbackToken) {
                        if (cont.isActive) cont.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    runCatching {
                        val st = _state.value
                        mp.playbackParams = mp.playbackParams.setSpeed(st.speed).setPitch(st.pitch)
                    }
                    mp.start()
                } catch (e: Exception) {
                    if (mediaPlayer === mp) releaseMediaPlayer() else runCatching { mp.release() }
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        } finally {
            releaseMediaPlayer()
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    private suspend fun playPcm24k(pcmBytes: ByteArray, token: Long) = withContext(Dispatchers.IO) {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        try {
            runCatching {
                val st = _state.value
                track.playbackParams = PlaybackParams().setSpeed(st.speed).setPitch(st.pitch)
            }
            track.play()

            val chunkSize = minBuf
            var offset = 0
            while (offset < pcmBytes.size && isActive && token == playbackToken) {
                val count = (pcmBytes.size - offset).coerceAtMost(chunkSize)
                val written = track.write(pcmBytes, offset, count)
                if (written < 0) break
                offset += count
            }
            // Wait briefly for remaining hardware buffer to drain
            if (isActive && token == playbackToken) {
                val drainMs = ((minBuf.toDouble() / (sampleRate * 2)) * 1000.0 / _state.value.speed).toLong().coerceIn(80L, 400L)
                delay(drainMs)
            }
        } finally {
            if (audioTrack === track) {
                releaseAudioTrack()
            } else {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    fun release() {
        sleepJob?.cancel()
        stopActivePlaybackOnly()
        cancelPrefetch()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
