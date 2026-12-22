package com.example.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import com.example.data.AiCompanionService
import com.example.data.AudioContainer
import com.example.data.BookCompanionData
import com.example.data.BookCompanionStore
import com.example.data.BookNarratorProfile
import com.example.data.BookRecord
import com.example.data.BookVoiceCast
import com.example.data.ChapterCastScript
import com.example.data.ChapterTranslationStatus
import com.example.data.ChapterVoiceSegment
import com.example.data.GeminiSettingsStore
import com.example.data.NARRATOR_ROLE_ID
import com.example.data.NarrationCastMode
import com.example.data.NeuralTtsProvider
import com.example.data.ParsedBook
import com.example.data.QWEN_MODEL_BASE_0_6B
import com.example.data.QWEN_MODEL_BASE_1_7B
import com.example.data.QwenTtsServerClient
import com.example.data.TextDisplayMode
import com.example.data.TtsEngineMode
import com.example.data.TtsVoiceStyle
import com.example.data.VoiceRoleProfile
import com.example.data.defaultNarratorRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "ChapterAudioManager"

enum class ChapterAudioStatus {
    NONE,
    QUEUED,
    GENERATING,
    READY,
    ERROR
}

data class ChapterAudioState(
    val chapterIndex: Int,
    val title: String,
    val status: ChapterAudioStatus = ChapterAudioStatus.NONE,
    val doneParagraphs: Int = 0,
    val totalParagraphs: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isMultiVoice: Boolean = false,
    val fileExtension: String = "",
    val errorMessage: String? = null
)

data class BookAudioProgress(
    val bookId: String,
    val running: Boolean = false,
    val analyzingCast: Boolean = false,
    val activeChapterIndex: Int = -1,
    val startChapterIndex: Int = 0,
    val chapters: List<ChapterAudioState> = emptyList(),
    val bookAudioBytes: Long = 0L,
    val statusText: String = "",
    val errorMessage: String? = null
)

fun buildNeuralTtsCacheModelKey(
    provider: NeuralTtsProvider,
    customBaseUrl: String,
    model: String
): String = if (provider == NeuralTtsProvider.CUSTOM) {
    "${provider.name}|$customBaseUrl|$model"
} else {
    "${provider.name}|$model"
}

fun buildNeuralTtsStyleKey(
    provider: NeuralTtsProvider,
    style: TtsVoiceStyle
): String = if (provider == NeuralTtsProvider.GEMINI) style.name else "default"

/**
 * Generates chapter-by-chapter audiobook audio (single-voice OR experimental AI multi-voice
 * cast) using the user's selected neural TTS provider/model/key. Every finished chapter is
 * persisted as a single playable and shareable WAV/MP3 file inside filesDir/audiobooks/<bookId>/
 * and marked READY immediately while subsequent chapters keep generating.
 */
class ChapterAudioManager(
    context: Context,
    private val settingsStore: GeminiSettingsStore,
    private val companionService: AiCompanionService,
    private val companionStore: BookCompanionStore,
    val audiobookStore: AudiobookLibraryStore = AudiobookLibraryStore(context),
    val qwenServerClient: QwenTtsServerClient = QwenTtsServerClient(settingsStore)
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _progressMap = MutableStateFlow<Map<String, BookAudioProgress>>(emptyMap())
    val progressMap: StateFlow<Map<String, BookAudioProgress>> = _progressMap.asStateFlow()

    private val _castMap = MutableStateFlow<Map<String, BookVoiceCast>>(emptyMap())
    val castMap: StateFlow<Map<String, BookVoiceCast>> = _castMap.asStateFlow()

    private val _narratorProfileMap = MutableStateFlow<Map<String, BookNarratorProfile>>(emptyMap())
    val narratorProfileMap: StateFlow<Map<String, BookNarratorProfile>> = _narratorProfileMap.asStateFlow()

    private val _chapterSegmentsMap = MutableStateFlow<Map<String, List<ChapterSegmentMeta>>>(emptyMap())
    val chapterSegmentsMap: StateFlow<Map<String, List<ChapterSegmentMeta>>> = _chapterSegmentsMap.asStateFlow()

    private val _regeneratingSegmentKey = MutableStateFlow<String?>(null)
    val regeneratingSegmentKey: StateFlow<String?> = _regeneratingSegmentKey.asStateFlow()

    private val _playingSegmentKey = MutableStateFlow<String?>(null)
    val playingSegmentKey: StateFlow<String?> = _playingSegmentKey.asStateFlow()

    private val _previewingRoleId = MutableStateFlow<String?>(null)
    val previewingRoleId: StateFlow<String?> = _previewingRoleId.asStateFlow()

    private val _playingSavedKey = MutableStateFlow<String?>(null)
    val playingSavedKey: StateFlow<String?> = _playingSavedKey.asStateFlow()

    private val jobs = mutableMapOf<String, Job>()
    private var previewPlayer: MediaPlayer? = null
    private var previewTrack: AudioTrack? = null
    private var previewJob: Job? = null

    fun buildItemsForChapter(
        parsedBook: ParsedBook,
        chapterIndex: Int,
        companionData: BookCompanionData?
    ): List<TtsParagraphItem> {
        val chapter = parsedBook.chapters.getOrNull(chapterIndex) ?: return emptyList()
        val tr = companionData?.translations?.get(chapterIndex)
        val useTranslated = companionData?.displayMode == TextDisplayMode.TRANSLATED &&
            tr != null &&
            tr.blocks.isNotEmpty()
        return chapter.blocks.mapNotNull { block ->
            val rawText = if (useTranslated) tr?.blocks?.get(block.index) ?: block.text else block.text
            val clean = rawText.trim()
            if (clean.isEmpty()) null else TtsParagraphItem(clean, block.kind)
        }
    }

    fun inspectBookChapters(
        bookId: String,
        parsedBook: ParsedBook,
        companionData: BookCompanionData? = null
    ) {
        if (parsedBook.isPdf) return
        val existing = _progressMap.value[bookId]
        if (existing?.running == true || existing?.analyzingCast == true) return
        scope.launch {
            // Load saved multi-voice cast map and per-book narrator profile if present
            audiobookStore.loadVoiceCast(bookId)?.let { savedCast ->
                _castMap.update { it + (bookId to savedCast) }
            }
            audiobookStore.loadNarratorProfile(bookId)?.let { profile ->
                _narratorProfileMap.update { it + (bookId to profile) }
            }

            val saved = settingsStore.getTtsSettings()
            val provider = saved.neuralTtsProvider
            val model = saved.neuralTtsModel.ifBlank { provider.defaultModel }
            val voice = if (provider == NeuralTtsProvider.GEMINI) saved.geminiVoiceName else saved.neuralTtsVoice
            val style = saved.geminiVoiceStyle
            val baseUrl = saved.neuralTtsCustomBaseUrl
            val cacheModelKey = buildNeuralTtsCacheModelKey(provider, baseUrl, model)
            val styleKey = buildNeuralTtsStyleKey(provider, style)

            val states = parsedBook.chapters.mapIndexed { idx, ch ->
                val items = buildItemsForChapter(parsedBook, idx, companionData)
                val manifest = audiobookStore.loadChapterManifest(bookId, idx)
                val savedFile = audiobookStore.getSavedChapterAudioFile(bookId, idx)
                if (savedFile != null && savedFile.exists() && savedFile.length() > 64L) {
                    ChapterAudioState(
                        chapterIndex = idx,
                        title = ch.title.ifBlank { "Глава ${idx + 1}" },
                        status = ChapterAudioStatus.READY,
                        doneParagraphs = manifest?.segmentCount?.takeIf { it > 0 } ?: items.size,
                        totalParagraphs = manifest?.segmentCount?.takeIf { it > 0 } ?: items.size,
                        fileSizeBytes = savedFile.length(),
                        isMultiVoice = manifest?.isMultiVoice ?: false,
                        fileExtension = savedFile.extension.lowercase()
                    )
                } else {
                    var readyCount = 0
                    for (item in items) {
                        val norm = RussianTtsProsody.normalizeForRussianSpeech(item.text).ifBlank { item.text }
                        if (companionStore.findCachedAudio(bookId, cacheModelKey, voice, styleKey, norm) != null) {
                            readyCount++
                        }
                    }
                    val status = if (items.isNotEmpty() && readyCount >= items.size) {
                        ChapterAudioStatus.READY
                    } else {
                        ChapterAudioStatus.NONE
                    }
                    ChapterAudioState(
                        chapterIndex = idx,
                        title = ch.title.ifBlank { "Глава ${idx + 1}" },
                        status = status,
                        doneParagraphs = readyCount,
                        totalParagraphs = items.size
                    )
                }
            }
            val readyChapters = states.count { it.status == ChapterAudioStatus.READY }
            val totalBytes = audiobookStore.getBookAudioBytes(bookId)
            _progressMap.update { map ->
                map + (bookId to BookAudioProgress(
                    bookId = bookId,
                    running = false,
                    chapters = states,
                    bookAudioBytes = totalBytes,
                    statusText = if (readyChapters > 0) "Готово глав: $readyChapters из ${states.size}" else ""
                ))
            }
        }
    }

    // --- Experimental AI Multi-Voice Casting ---

    fun analyzeCastForChapter(
        book: BookRecord,
        parsedBook: ParsedBook,
        chapterIndex: Int,
        companionData: BookCompanionData? = null,
        onComplete: ((Result<BookVoiceCast>) -> Unit)? = null
    ) {
        if (parsedBook.isPdf || parsedBook.chapters.isEmpty()) return
        val safeIdx = chapterIndex.coerceIn(0, parsedBook.chapters.lastIndex)
        jobs[book.id]?.cancel()

        val saved = settingsStore.getTtsSettings()
        val provider = saved.neuralTtsProvider
        val defaultVoice = if (provider == NeuralTtsProvider.GEMINI) saved.geminiVoiceName else saved.neuralTtsVoice
        val prevProgress = _progressMap.value[book.id] ?: BookAudioProgress(bookId = book.id)

        _progressMap.update { map ->
            map + (book.id to prevProgress.copy(
                running = false,
                analyzingCast = true,
                statusText = "ИИ ищет персонажей и реплики в главе ${safeIdx + 1}…",
                errorMessage = null
            ))
        }

        val job = scope.launch {
            try {
                val existingCast = _castMap.value[book.id] ?: audiobookStore.loadVoiceCast(book.id)
                val existingRoles = existingCast?.roles?.takeIf { it.isNotEmpty() }
                    ?: listOf(defaultNarratorRole(provider, defaultVoice))

                val items = buildItemsForChapter(parsedBook, safeIdx, companionData)
                val paragraphs = items.mapIndexed { idx, item -> idx to item.text }
                val chTitle = parsedBook.chapters[safeIdx].title.ifBlank { "Глава ${safeIdx + 1}" }

                val (roles, script) = companionService.analyzeChapterVoices(
                    bookTitle = book.title,
                    chapterIndex = safeIdx,
                    chapterTitle = chTitle,
                    paragraphs = paragraphs,
                    existingRoles = existingRoles,
                    ttsProvider = provider,
                    defaultVoice = defaultVoice
                )

                val updatedScripts = (existingCast?.chapterScripts.orEmpty()) + (safeIdx to script)
                val newCast = BookVoiceCast(
                    bookId = book.id,
                    roles = roles,
                    chapterScripts = updatedScripts,
                    updatedAt = System.currentTimeMillis()
                )
                audiobookStore.saveVoiceCast(newCast)
                _castMap.update { it + (book.id to newCast) }

                val current = _progressMap.value[book.id] ?: prevProgress
                _progressMap.update { map ->
                    map + (book.id to current.copy(
                        analyzingCast = false,
                        statusText = "Найдено ролей: ${roles.size} · реплик в гл. ${safeIdx + 1}: ${script.segments.size}. Проверьте голоса перед озвучкой.",
                        errorMessage = null
                    ))
                }
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(Result.success(newCast))
                }
            } catch (e: CancellationException) {
                val current = _progressMap.value[book.id] ?: prevProgress
                _progressMap.update { map ->
                    map + (book.id to current.copy(analyzingCast = false, statusText = "Анализ ролей отменён."))
                }
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Multi-voice cast analysis failed", e)
                val msg = e.localizedMessage ?: "Не удалось определить роли."
                val current = _progressMap.value[book.id] ?: prevProgress
                _progressMap.update { map ->
                    map + (book.id to current.copy(
                        analyzingCast = false,
                        statusText = "",
                        errorMessage = msg
                    ))
                }
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(Result.failure(e))
                }
            } finally {
                jobs.remove(book.id)
            }
        }
        jobs[book.id] = job
    }

    fun updateRole(
        bookId: String,
        roleId: String,
        voiceId: String,
        styleInstruction: String
    ) {
        val current = _castMap.value[bookId] ?: return
        val updatedRoles = current.roles.map { role ->
            if (role.id == roleId) {
                role.copy(voiceId = voiceId.trim(), styleInstruction = styleInstruction.trim())
            } else role
        }
        val updated = current.copy(roles = updatedRoles, updatedAt = System.currentTimeMillis())
        _castMap.update { it + (bookId to updated) }
        scope.launch { audiobookStore.saveVoiceCast(updated) }
    }

    fun mergeRoleInto(
        bookId: String,
        sourceRoleId: String,
        targetRoleId: String
    ) {
        if (sourceRoleId == targetRoleId || sourceRoleId == NARRATOR_ROLE_ID) return
        val current = _castMap.value[bookId] ?: return
        val targetRole = current.roles.firstOrNull { it.id == targetRoleId } ?: return

        val updatedScripts = current.chapterScripts.mapValues { (_, script) ->
            script.copy(
                segments = script.segments.map { seg ->
                    if (seg.roleId == sourceRoleId) {
                        seg.copy(roleId = targetRole.id, roleName = targetRole.name)
                    } else seg
                }
            )
        }
        val allCounts = updatedScripts.values
            .flatMap { it.segments }
            .groupingBy { it.roleId }
            .eachCount()

        val updatedRoles = current.roles
            .filterNot { it.id == sourceRoleId }
            .map { it.copy(lineCount = allCounts[it.id] ?: it.lineCount) }

        val updated = current.copy(
            roles = updatedRoles,
            chapterScripts = updatedScripts,
            updatedAt = System.currentTimeMillis()
        )
        _castMap.update { it + (bookId to updated) }
        scope.launch { audiobookStore.saveVoiceCast(updated) }
    }

    fun previewRoleVoice(
        role: VoiceRoleProfile,
        onError: (String) -> Unit
    ) {
        previewJob?.cancel()
        stopPreview()
        _previewingRoleId.value = role.id

        val saved = settingsStore.getTtsSettings()
        val provider = saved.neuralTtsProvider
        val model = saved.neuralTtsModel.ifBlank { provider.defaultModel }
        val baseUrl = saved.neuralTtsCustomBaseUrl
        val sampleText = "Здравствуйте! Я говорю голосом роли «${role.name}»."

        previewJob = scope.launch {
            try {
                val audio = companionService.synthesizeSpeech(
                    provider = provider,
                    text = sampleText,
                    model = model,
                    voiceName = role.voiceId.ifBlank { provider.defaultVoice },
                    style = saved.geminiVoiceStyle,
                    customBaseUrl = baseUrl,
                    customInstruction = role.styleInstruction.takeIf { it.isNotBlank() }
                )
                playPreviewAudio(audio.pcmBytes, audio.sampleRate, audio.container)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Voice preview failed for role=${role.id}", e)
                withContext(Dispatchers.Main) {
                    onError(e.localizedMessage ?: "Не удалось проиграть пробу голоса.")
                }
            } finally {
                _previewingRoleId.value = null
            }
        }
    }

    private fun playPreviewAudio(bytes: ByteArray, sampleRate: Int, container: AudioContainer) {
        stopPreview()
        if (container == AudioContainer.PCM_24K) {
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
                .setBufferSizeInBytes(maxOf(minBuf, bytes.size.coerceAtMost(64 * 1024)))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            previewTrack = track
            track.play()
            track.write(bytes, 0, bytes.size)
            track.stop()
            track.release()
            if (previewTrack === track) previewTrack = null
        } else {
            val tmp = File(appContext.cacheDir, "role_preview.${container.extension}")
            tmp.writeBytes(bytes)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tmp.absolutePath)
                setOnCompletionListener {
                    it.release()
                    if (previewPlayer === it) previewPlayer = null
                    tmp.delete()
                }
                prepare()
                start()
            }
            previewPlayer = player
        }
    }

    fun playSampleBytes(bytes: ByteArray, sampleRate: Int = 24000, container: AudioContainer = AudioContainer.WAV) {
        scope.launch {
            runCatching { playPreviewAudio(bytes, sampleRate, container) }
                .onFailure { Log.w(TAG, "Failed to play voice sample", it) }
        }
    }

    fun saveNarratorProfile(bookId: String, profile: BookNarratorProfile) {
        _narratorProfileMap.update { it + (bookId to profile) }
        scope.launch {
            audiobookStore.saveNarratorProfile(bookId, profile)
        }
    }

    fun loadChapterSegments(bookId: String, chapterIndex: Int) {
        val key = "${bookId}_$chapterIndex"
        scope.launch {
            val manifest = audiobookStore.loadChapterManifest(bookId, chapterIndex)
            if (manifest != null) {
                _chapterSegmentsMap.update { it + (key to manifest.segments) }
            }
        }
    }

    fun playSegmentAudio(
        bookId: String,
        chapterIndex: Int,
        segmentIndex: Int,
        onError: (String) -> Unit = {}
    ) {
        val key = "${bookId}_${chapterIndex}_$segmentIndex"
        if (_playingSegmentKey.value == key) {
            stopPreview()
            return
        }
        val file = audiobookStore.getSegmentAudioFile(bookId, chapterIndex, segmentIndex)
        if (file == null) {
            onError("Фрагмент не найден. Попробуйте переозвучить абзац.")
            return
        }
        AudiobookPlaybackService.pause(appContext)
        stopPreview()
        _playingSegmentKey.value = key
        scope.launch {
            runCatching {
                val bytes = file.readBytes()
                val container = when (file.extension.lowercase()) {
                    "pcm" -> AudioContainer.PCM_24K
                    "wav" -> AudioContainer.WAV
                    "ogg" -> AudioContainer.OGG
                    else -> AudioContainer.MP3
                }
                val rate = audiobookStore.loadChapterManifest(bookId, chapterIndex)?.sampleRate ?: 24000
                playPreviewAudio(bytes, rate, container)
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    onError(e.localizedMessage ?: "Не удалось проиграть абзац.")
                }
            }
            if (_playingSegmentKey.value == key) {
                _playingSegmentKey.value = null
            }
        }
    }

    fun regenerateSegment(
        book: BookRecord,
        chapterIndex: Int,
        segmentIndex: Int,
        customPronunciationText: String,
        onComplete: ((Result<SavedChapterAudioManifest>) -> Unit)? = null
    ) {
        val segKey = "${book.id}_${chapterIndex}_$segmentIndex"
        if (_regeneratingSegmentKey.value != null) return
        _regeneratingSegmentKey.value = segKey

        scope.launch {
            try {
                val manifest = audiobookStore.loadChapterManifest(book.id, chapterIndex)
                    ?: throw IllegalStateException("Манифест главы не найден.")
                val meta = manifest.segments.getOrNull(segmentIndex)
                    ?: throw IllegalStateException("Абзац не найден в сохранённой главе.")

                val saved = settingsStore.getTtsSettings()
                val provider = saved.neuralTtsProvider
                val narrator = _narratorProfileMap.value[book.id] ?: audiobookStore.loadNarratorProfile(book.id)
                val model = resolveEffectiveModel(provider, saved.neuralTtsModel, narrator)
                val baseUrl = saved.neuralTtsCustomBaseUrl
                val style = saved.geminiVoiceStyle

                val cast = _castMap.value[book.id] ?: audiobookStore.loadVoiceCast(book.id)
                val role = if (manifest.isMultiVoice) {
                    cast?.roles?.firstOrNull { it.id == meta.roleId }
                } else null
                val effVoice = role?.voiceId?.takeIf { it.isNotBlank() }
                    ?: manifest.narratorVoiceId.takeIf { it.isNotBlank() }
                    ?: narrator?.voiceId?.takeIf { it.isNotBlank() }
                    ?: if (provider == NeuralTtsProvider.GEMINI) saved.geminiVoiceName else saved.neuralTtsVoice
                val effInstruction = role?.styleInstruction?.takeIf { it.isNotBlank() }
                    ?: narrator?.styleInstruction?.takeIf { it.isNotBlank() }

                val rawText = customPronunciationText.trim().ifBlank { meta.text }
                val textToSpeak = RussianTtsProsody.normalizeForRussianSpeech(rawText).ifBlank { rawText }

                val audio = companionService.synthesizeSpeech(
                    provider = provider,
                    text = textToSpeak,
                    model = model,
                    voiceName = effVoice,
                    style = style,
                    customBaseUrl = baseUrl,
                    customInstruction = effInstruction
                )

                val updatedManifest = audiobookStore.replaceSegmentAndRebuildChapter(
                    bookId = book.id,
                    chapterIndex = chapterIndex,
                    segmentIndex = segmentIndex,
                    newBytes = audio.pcmBytes,
                    newContainer = audio.container,
                    pronunciationOverride = customPronunciationText.trim(),
                    sampleRate = audio.sampleRate
                ) ?: throw IllegalStateException("Не удалось пересобрать аудиофайл главы.")

                _chapterSegmentsMap.update { it + ("${book.id}_$chapterIndex" to updatedManifest.segments) }
                _progressMap.update { map ->
                    val bp = map[book.id] ?: return@update map
                    val updatedChapters = bp.chapters.map { ch ->
                        if (ch.chapterIndex == chapterIndex) {
                            ch.copy(
                                status = ChapterAudioStatus.READY,
                                fileSizeBytes = updatedManifest.sizeBytes,
                                fileExtension = updatedManifest.extension
                            )
                        } else ch
                    }
                    map + (book.id to bp.copy(
                        chapters = updatedChapters,
                        bookAudioBytes = audiobookStore.getBookAudioBytes(book.id),
                        statusText = "Абзац ${segmentIndex + 1} в гл. ${chapterIndex + 1} переозвучен и глава пересобрана."
                    ))
                }
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(Result.success(updatedManifest))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Segment regeneration failed for $segKey", e)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(Result.failure(e))
                }
            } finally {
                if (_regeneratingSegmentKey.value == segKey) {
                    _regeneratingSegmentKey.value = null
                }
            }
        }
    }

    private fun resolveEffectiveModel(
        provider: NeuralTtsProvider,
        configuredModel: String,
        narratorProfile: BookNarratorProfile?
    ): String {
        val base = configuredModel.trim().ifBlank { provider.defaultModel }
        if (provider == NeuralTtsProvider.CUSTOM && narratorProfile != null) {
            val pref = narratorProfile.preferredBaseModel.trim()
            if (pref == QWEN_MODEL_BASE_1_7B || pref == QWEN_MODEL_BASE_0_6B) {
                return pref
            }
        }
        return base
    }

    fun stopPreview() {
        _playingSegmentKey.value = null
        runCatching { previewTrack?.stop(); previewTrack?.release() }
        previewTrack = null
        runCatching { previewPlayer?.stop(); previewPlayer?.release() }
        previewPlayer = null
    }

    // --- Chapter-by-Chapter Generation & Persistent Saving ---

    fun startGenerating(
        book: BookRecord,
        parsedBook: ParsedBook,
        startChapterIndex: Int,
        companionData: BookCompanionData? = null,
        castMode: NarrationCastMode = NarrationCastMode.SINGLE_VOICE
    ) {
        if (parsedBook.isPdf || parsedBook.chapters.isEmpty()) return
        val safeStart = startChapterIndex.coerceIn(0, parsedBook.chapters.lastIndex)

        jobs[book.id]?.cancel()

        val saved = settingsStore.getTtsSettings()
        val provider = saved.neuralTtsProvider
        val narratorProfile = _narratorProfileMap.value[book.id] ?: audiobookStore.loadNarratorProfile(book.id)
        val model = resolveEffectiveModel(provider, saved.neuralTtsModel, narratorProfile)
        val voice = narratorProfile?.voiceId?.takeIf {
            castMode == NarrationCastMode.SINGLE_VOICE && it.isNotBlank()
        } ?: if (provider == NeuralTtsProvider.GEMINI) saved.geminiVoiceName else saved.neuralTtsVoice
        val style = saved.geminiVoiceStyle
        val baseUrl = saved.neuralTtsCustomBaseUrl
        val cacheModelKey = buildNeuralTtsCacheModelKey(provider, baseUrl, model)
        val styleKey = buildNeuralTtsStyleKey(provider, style)

        val currentStates = parsedBook.chapters.mapIndexed { idx, ch ->
            val items = buildItemsForChapter(parsedBook, idx, companionData)
            val prev = _progressMap.value[book.id]?.chapters?.getOrNull(idx)
            val status = when {
                idx < safeStart -> prev?.status ?: ChapterAudioStatus.NONE
                prev?.status == ChapterAudioStatus.READY && !shouldRegenerate(castMode, prev) -> ChapterAudioStatus.READY
                else -> ChapterAudioStatus.QUEUED
            }
            ChapterAudioState(
                chapterIndex = idx,
                title = ch.title.ifBlank { "Глава ${idx + 1}" },
                status = status,
                doneParagraphs = if (status == ChapterAudioStatus.READY) (prev?.totalParagraphs ?: items.size) else 0,
                totalParagraphs = prev?.totalParagraphs?.takeIf { it > 0 } ?: items.size,
                fileSizeBytes = prev?.fileSizeBytes ?: 0L,
                isMultiVoice = prev?.isMultiVoice ?: false,
                fileExtension = prev?.fileExtension.orEmpty()
            )
        }.toMutableList()

        _progressMap.update { map ->
            map + (book.id to BookAudioProgress(
                bookId = book.id,
                running = true,
                activeChapterIndex = safeStart,
                startChapterIndex = safeStart,
                chapters = currentStates.toList(),
                bookAudioBytes = audiobookStore.getBookAudioBytes(book.id),
                statusText = if (castMode == NarrationCastMode.MULTI_VOICE) {
                    "Подготовка многоголосой озвучки (${provider.shortName})…"
                } else {
                    "Подготовка озвучки (${provider.shortName})…"
                }
            ))
        }

        val job = scope.launch {
            try {
                for (chIdx in safeStart until parsedBook.chapters.size) {
                    if (!isActive) break
                    val items = buildItemsForChapter(parsedBook, chIdx, companionData)
                    val chTitle = parsedBook.chapters[chIdx].title.ifBlank { "Глава ${chIdx + 1}" }
                    if (items.isEmpty()) {
                        currentStates[chIdx] = currentStates[chIdx].copy(
                            status = ChapterAudioStatus.READY,
                            doneParagraphs = 0,
                            totalParagraphs = 0,
                            errorMessage = null
                        )
                        publish(book.id, true, chIdx, safeStart, currentStates, "Глава ${chIdx + 1} пуста — пропуск")
                        continue
                    }

                    // Determine segments (either multi-voice role script or single-voice paragraphs)
                    val segments: List<ChapterVoiceSegment>
                    val roleMap: Map<String, VoiceRoleProfile>

                    if (castMode == NarrationCastMode.MULTI_VOICE) {
                        var cast = _castMap.value[book.id] ?: audiobookStore.loadVoiceCast(book.id)
                        var script = cast?.chapterScripts?.get(chIdx)
                        if (script == null || script.segments.isEmpty()) {
                            publish(
                                book.id,
                                true,
                                chIdx,
                                safeStart,
                                currentStates,
                                "ИИ размечает роли в гл. ${chIdx + 1} «$chTitle»…"
                            )
                            val existingRoles = cast?.roles?.takeIf { it.isNotEmpty() }
                                ?: listOf(defaultNarratorRole(provider, voice))
                            val (roles, analyzedScript) = companionService.analyzeChapterVoices(
                                bookTitle = book.title,
                                chapterIndex = chIdx,
                                chapterTitle = chTitle,
                                paragraphs = items.mapIndexed { i, it -> i to it.text },
                                existingRoles = existingRoles,
                                ttsProvider = provider,
                                defaultVoice = voice
                            )
                            val updatedCast = BookVoiceCast(
                                bookId = book.id,
                                roles = roles,
                                chapterScripts = (cast?.chapterScripts.orEmpty()) + (chIdx to analyzedScript),
                                updatedAt = System.currentTimeMillis()
                            )
                            cast = updatedCast
                            audiobookStore.saveVoiceCast(updatedCast)
                            _castMap.update { it + (book.id to updatedCast) }
                            script = analyzedScript
                        }
                        roleMap = cast?.roles.orEmpty().associateBy { it.id }
                        segments = script.segments
                    } else {
                        roleMap = emptyMap()
                        segments = items.mapIndexed { i, item ->
                            ChapterVoiceSegment(
                                paragraphIndex = i,
                                roleId = NARRATOR_ROLE_ID,
                                roleName = "Диктор",
                                text = item.text
                            )
                        }
                    }

                    val totalCount = segments.size
                    currentStates[chIdx] = currentStates[chIdx].copy(
                        status = ChapterAudioStatus.GENERATING,
                        doneParagraphs = 0,
                        totalParagraphs = totalCount,
                        isMultiVoice = castMode == NarrationCastMode.MULTI_VOICE,
                        errorMessage = null
                    )
                    publish(
                        book.id,
                        true,
                        chIdx,
                        safeStart,
                        currentStates,
                        "Озвучивается гл. ${chIdx + 1} «$chTitle» (0/$totalCount)…"
                    )

                    val chapterChunks = mutableListOf<ByteArray>()
                    val chapterSegmentMetas = mutableListOf<ChapterSegmentMeta>()
                    var chapterContainer = AudioContainer.MP3
                    var chapterSampleRate = 24000
                    val isMulti = castMode == NarrationCastMode.MULTI_VOICE

                    for (sIdx in segments.indices) {
                        if (!isActive) break
                        val seg = segments[sIdx]
                        val role = if (isMulti) roleMap[seg.roleId] ?: roleMap[NARRATOR_ROLE_ID] else null
                        val effVoice = role?.voiceId?.takeIf { it.isNotBlank() } ?: voice
                        val effInstruction = if (isMulti) {
                            role?.styleInstruction?.takeIf { it.isNotBlank() }
                        } else {
                            narratorProfile?.styleInstruction?.takeIf { it.isNotBlank() }
                        }
                        val effStyleKey = if (effInstruction != null) {
                            if (isMulti && role != null) "role_${role.id}" else "narrator_${effVoice}"
                        } else styleKey
                        val norm = RussianTtsProsody.normalizeForRussianSpeech(seg.text).ifBlank { seg.text }

                        val chunkBytes: ByteArray
                        val chunkContainer: AudioContainer
                        val cached = companionStore.findCachedAudio(
                            bookId = book.id,
                            model = cacheModelKey,
                            voiceName = effVoice,
                            styleId = effStyleKey,
                            text = norm
                        )
                        if (cached != null) {
                            chunkBytes = companionStore.readCachedAudio(cached.first) ?: ByteArray(0)
                            chunkContainer = cached.second
                        } else {
                            val audio = companionService.synthesizeSpeech(
                                provider = provider,
                                text = norm,
                                model = model,
                                voiceName = effVoice,
                                style = style,
                                customBaseUrl = baseUrl,
                                customInstruction = effInstruction
                            )
                            chunkBytes = audio.pcmBytes
                            chunkContainer = audio.container
                            chapterSampleRate = audio.sampleRate
                            val targetFile = companionStore.audioCacheFile(
                                bookId = book.id,
                                model = cacheModelKey,
                                voiceName = effVoice,
                                styleId = effStyleKey,
                                text = norm,
                                extension = audio.container.extension
                            )
                            companionStore.saveCachedAudio(targetFile, audio.pcmBytes)
                        }
                        if (sIdx == 0) {
                            chapterContainer = chunkContainer
                        }
                        if (chunkBytes.isNotEmpty()) {
                            chapterChunks.add(chunkBytes)
                            chapterSegmentMetas.add(
                                ChapterSegmentMeta(
                                    segmentIndex = chapterSegmentMetas.size,
                                    paragraphIndex = seg.paragraphIndex,
                                    roleId = role?.id ?: seg.roleId,
                                    roleName = role?.name ?: seg.roleName,
                                    text = seg.text
                                )
                            )
                        }
                        val done = sIdx + 1
                        currentStates[chIdx] = currentStates[chIdx].copy(
                            status = ChapterAudioStatus.GENERATING,
                            doneParagraphs = done,
                            totalParagraphs = totalCount
                        )
                        val roleBadge = if (isMulti && role != null) " · ${role.name}" else ""
                        publish(
                            book.id,
                            true,
                            chIdx,
                            safeStart,
                            currentStates,
                            "Гл. ${chIdx + 1} ($done/$totalCount)$roleBadge · ${provider.shortName}"
                        )
                    }

                    if (!isActive) break

                    // Save complete playable + shareable chapter file AND individual segments for single-paragraph regeneration
                    val manifest = audiobookStore.saveChapterWithSegments(
                        bookId = book.id,
                        chapterIndex = chIdx,
                        title = chTitle,
                        container = chapterContainer,
                        chunks = chapterChunks,
                        segmentMetas = chapterSegmentMetas,
                        isMultiVoice = isMulti,
                        providerName = provider.shortName,
                        modelName = model,
                        narratorVoiceId = if (isMulti) "" else voice,
                        sampleRate = chapterSampleRate
                    )
                    if (manifest != null) {
                        _chapterSegmentsMap.update { it + ("${book.id}_$chIdx" to manifest.segments) }
                    }

                    currentStates[chIdx] = currentStates[chIdx].copy(
                        status = ChapterAudioStatus.READY,
                        doneParagraphs = totalCount,
                        totalParagraphs = totalCount,
                        fileSizeBytes = manifest?.sizeBytes ?: 0L,
                        isMultiVoice = isMulti,
                        fileExtension = manifest?.extension.orEmpty(),
                        errorMessage = null
                    )
                    val readyTotal = currentStates.count { it.status == ChapterAudioStatus.READY }
                    publish(
                        book.id,
                        true,
                        chIdx,
                        safeStart,
                        currentStates,
                        "Глава ${chIdx + 1} сохранена — можно слушать и экспортировать! (готово: $readyTotal)"
                    )
                }

                val readyTotal = currentStates.count { it.status == ChapterAudioStatus.READY }
                publish(
                    book.id,
                    running = false,
                    activeChapter = -1,
                    startChapter = safeStart,
                    states = currentStates,
                    statusText = "Озвучка завершена: готово $readyTotal из ${currentStates.size} глав"
                )
            } catch (e: CancellationException) {
                publish(
                    book.id,
                    running = false,
                    activeChapter = -1,
                    startChapter = safeStart,
                    states = currentStates.map {
                        if (it.status == ChapterAudioStatus.GENERATING || it.status == ChapterAudioStatus.QUEUED) {
                            it.copy(status = ChapterAudioStatus.NONE)
                        } else it
                    },
                    statusText = "Озвучка остановлена (готовые главы сохранены)."
                )
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Chapter audio generation failed for book=${book.id}", e)
                val msg = e.localizedMessage ?: "Не удалось озвучить главу."
                val activeIdx = _progressMap.value[book.id]?.activeChapterIndex ?: safeStart
                if (activeIdx in currentStates.indices) {
                    currentStates[activeIdx] = currentStates[activeIdx].copy(
                        status = ChapterAudioStatus.ERROR,
                        errorMessage = msg
                    )
                }
                for (i in currentStates.indices) {
                    if (currentStates[i].status == ChapterAudioStatus.QUEUED) {
                        currentStates[i] = currentStates[i].copy(status = ChapterAudioStatus.NONE)
                    }
                }
                _progressMap.update { map ->
                    map + (book.id to BookAudioProgress(
                        bookId = book.id,
                        running = false,
                        activeChapterIndex = -1,
                        startChapterIndex = safeStart,
                        chapters = currentStates.toList(),
                        bookAudioBytes = audiobookStore.getBookAudioBytes(book.id),
                        statusText = "Остановлено из-за ошибки",
                        errorMessage = msg
                    ))
                }
            } finally {
                jobs.remove(book.id)
            }
        }
        jobs[book.id] = job
    }

    private fun shouldRegenerate(castMode: NarrationCastMode, state: ChapterAudioState): Boolean =
        castMode == NarrationCastMode.MULTI_VOICE && !state.isMultiVoice

    fun stopGenerating(bookId: String) {
        jobs[bookId]?.cancel()
        jobs.remove(bookId)
    }

    fun playSavedChapterFile(
        bookId: String,
        chapterIndex: Int,
        bookTitle: String = "",
        chapterTitle: String = "",
        resumeFromBookmark: Boolean = true,
        onError: (String) -> Unit = {}
    ): Boolean {
        val file = audiobookStore.getSavedChapterAudioFile(bookId, chapterIndex) ?: return false
        val pb = AudiobookPlaybackService.playbackState.value
        if (pb.active && pb.bookId == bookId && pb.chapterIndex == chapterIndex) {
            AudiobookPlaybackService.togglePlayPause(appContext)
            _playingSavedKey.value = if (!pb.isPlaying) "${bookId}_$chapterIndex" else null
            return true
        }
        stopPreview()
        return runCatching {
            val manifest = audiobookStore.loadChapterManifest(bookId, chapterIndex)
            AudiobookPlaybackService.playChapter(
                context = appContext,
                bookId = bookId,
                bookTitle = bookTitle.ifBlank { "Фолиант" },
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle.ifBlank { manifest?.title ?: "Глава ${chapterIndex + 1}" },
                resumeFromBookmark = resumeFromBookmark
            )
            _playingSavedKey.value = "${bookId}_$chapterIndex"
            true
        }.onFailure { e ->
            Log.w(TAG, "Failed to start background playback service", e)
            onError("Не удалось запустить фоновый плеер: ${e.localizedMessage}")
        }.getOrDefault(false)
    }

    fun stopSavedChapterPlayback() {
        AudiobookPlaybackService.stop(appContext)
        _playingSavedKey.value = null
    }

    fun playChapterNow(
        book: BookRecord,
        parsedBook: ParsedBook,
        chapterIndex: Int,
        companionData: BookCompanionData?,
        ttsController: TtsController,
        forceEngineMode: TtsEngineMode? = null
    ) {
        // Prefer saved offline chapter audio file via foreground AudiobookPlaybackService
        if (audiobookStore.getSavedChapterAudioFile(book.id, chapterIndex) != null) {
            ttsController.stop()
            val chTitle = parsedBook.chapters.getOrNull(chapterIndex)?.title.orEmpty()
                .ifBlank { "Глава ${chapterIndex + 1}" }
            if (playSavedChapterFile(book.id, chapterIndex, book.title, chTitle)) return
        }
        val items = buildItemsForChapter(parsedBook, chapterIndex, companionData)
        if (items.isEmpty()) return
        if (forceEngineMode != null) {
            ttsController.setEngineMode(forceEngineMode)
        }
        val langHint = if (companionData?.displayMode == TextDisplayMode.TRANSLATED &&
            companionData.translations[chapterIndex]?.status == ChapterTranslationStatus.DONE
        ) {
            "ru-RU"
        } else {
            book.language.ifBlank { "ru-RU" }
        }
        ttsController.startReadingItems(
            paragraphItems = items,
            startIndex = 0,
            preferredLanguageCode = langHint,
            bookId = book.id
        )
    }

    fun deleteChapterAudio(bookId: String, chapterIndex: Int) {
        if (_playingSavedKey.value == "${bookId}_$chapterIndex") stopSavedChapterPlayback()
        audiobookStore.deleteChapterAudio(bookId, chapterIndex)
        _progressMap.update { map ->
            val bp = map[bookId] ?: return@update map
            val updated = bp.chapters.map { ch ->
                if (ch.chapterIndex == chapterIndex) {
                    ch.copy(
                        status = ChapterAudioStatus.NONE,
                        doneParagraphs = 0,
                        fileSizeBytes = 0L,
                        isMultiVoice = false,
                        fileExtension = ""
                    )
                } else ch
            }
            map + (bookId to bp.copy(
                chapters = updated,
                bookAudioBytes = audiobookStore.getBookAudioBytes(bookId)
            ))
        }
    }

    fun deleteBookAudio(bookId: String) {
        stopGenerating(bookId)
        if (_playingSavedKey.value?.startsWith("${bookId}_") == true) stopSavedChapterPlayback()
        audiobookStore.deleteBookAudio(bookId)
        _castMap.update { it - bookId }
        _progressMap.update { map ->
            val bp = map[bookId] ?: return@update map
            val updated = bp.chapters.map { ch ->
                ch.copy(
                    status = ChapterAudioStatus.NONE,
                    doneParagraphs = 0,
                    fileSizeBytes = 0L,
                    isMultiVoice = false,
                    fileExtension = ""
                )
            }
            map + (bookId to bp.copy(
                chapters = updated,
                bookAudioBytes = 0L,
                statusText = "Аудиофайлы этой книги удалены."
            ))
        }
    }

    private fun publish(
        bookId: String,
        running: Boolean,
        activeChapter: Int,
        startChapter: Int,
        states: List<ChapterAudioState>,
        statusText: String
    ) {
        _progressMap.update { map ->
            map + (bookId to BookAudioProgress(
                bookId = bookId,
                running = running,
                activeChapterIndex = activeChapter,
                startChapterIndex = startChapter,
                chapters = states.toList(),
                bookAudioBytes = audiobookStore.getBookAudioBytes(bookId),
                statusText = statusText,
                errorMessage = null
            ))
        }
    }

    fun release() {
        previewJob?.cancel()
        stopPreview()
        stopSavedChapterPlayback()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
}
