package com.example.engine

import android.content.Context
import android.util.Log
import com.example.data.AiCompanionService
import com.example.data.BlockKind
import com.example.data.BookCompanionData
import com.example.data.BookCompanionStore
import com.example.data.BookRecord
import com.example.data.ChapterTranslationStatus
import com.example.data.GeminiSettingsStore
import com.example.data.NeuralTtsProvider
import com.example.data.ParsedBook
import com.example.data.TextDisplayMode
import com.example.data.TtsEngineMode
import com.example.data.TtsVoiceStyle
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
    val errorMessage: String? = null
)

data class BookAudioProgress(
    val bookId: String,
    val running: Boolean = false,
    val activeChapterIndex: Int = -1,
    val startChapterIndex: Int = 0,
    val chapters: List<ChapterAudioState> = emptyList(),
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
 * Generates chapter-by-chapter audiobook audio using the user's selected neural TTS
 * provider/model/key. Each finished chapter is immediately marked READY so the user
 * can start listening right away while the following chapters synthesize in the background.
 */
class ChapterAudioManager(
    context: Context,
    private val settingsStore: GeminiSettingsStore,
    private val companionService: AiCompanionService,
    private val companionStore: BookCompanionStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _progressMap = MutableStateFlow<Map<String, BookAudioProgress>>(emptyMap())
    val progressMap: StateFlow<Map<String, BookAudioProgress>> = _progressMap.asStateFlow()

    private val jobs = mutableMapOf<String, Job>()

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
        if (existing?.running == true) return
        scope.launch {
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
            val readyChapters = states.count { it.status == ChapterAudioStatus.READY }
            _progressMap.update { map ->
                map + (bookId to BookAudioProgress(
                    bookId = bookId,
                    running = false,
                    chapters = states,
                    statusText = if (readyChapters > 0) "Готово глав: $readyChapters из ${states.size}" else ""
                ))
            }
        }
    }

    fun startGenerating(
        book: BookRecord,
        parsedBook: ParsedBook,
        startChapterIndex: Int,
        companionData: BookCompanionData? = null
    ) {
        if (parsedBook.isPdf || parsedBook.chapters.isEmpty()) return
        val safeStart = startChapterIndex.coerceIn(0, parsedBook.chapters.lastIndex)

        jobs[book.id]?.cancel()

        val saved = settingsStore.getTtsSettings()
        val provider = saved.neuralTtsProvider
        val model = saved.neuralTtsModel.ifBlank { provider.defaultModel }
        val voice = if (provider == NeuralTtsProvider.GEMINI) saved.geminiVoiceName else saved.neuralTtsVoice
        val style = saved.geminiVoiceStyle
        val baseUrl = saved.neuralTtsCustomBaseUrl
        val cacheModelKey = buildNeuralTtsCacheModelKey(provider, baseUrl, model)
        val styleKey = buildNeuralTtsStyleKey(provider, style)

        val currentStates = parsedBook.chapters.mapIndexed { idx, ch ->
            val items = buildItemsForChapter(parsedBook, idx, companionData)
            val prev = _progressMap.value[book.id]?.chapters?.getOrNull(idx)
            val status = when {
                idx < safeStart -> prev?.status ?: ChapterAudioStatus.NONE
                prev?.status == ChapterAudioStatus.READY -> ChapterAudioStatus.READY
                else -> ChapterAudioStatus.QUEUED
            }
            ChapterAudioState(
                chapterIndex = idx,
                title = ch.title.ifBlank { "Глава ${idx + 1}" },
                status = status,
                doneParagraphs = if (status == ChapterAudioStatus.READY) items.size else 0,
                totalParagraphs = items.size
            )
        }.toMutableList()

        _progressMap.update { map ->
            map + (book.id to BookAudioProgress(
                bookId = book.id,
                running = true,
                activeChapterIndex = safeStart,
                startChapterIndex = safeStart,
                chapters = currentStates.toList(),
                statusText = "Подготовка озвучки (${provider.shortName})…"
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

                    currentStates[chIdx] = currentStates[chIdx].copy(
                        status = ChapterAudioStatus.GENERATING,
                        doneParagraphs = 0,
                        totalParagraphs = items.size,
                        errorMessage = null
                    )
                    publish(
                        book.id,
                        true,
                        chIdx,
                        safeStart,
                        currentStates,
                        "Озвучивается гл. ${chIdx + 1} «$chTitle» (0/${items.size})…"
                    )

                    for (pIdx in items.indices) {
                        if (!isActive) break
                        val norm = RussianTtsProsody.normalizeForRussianSpeech(items[pIdx].text)
                            .ifBlank { items[pIdx].text }
                        val alreadyCached = companionStore.findCachedAudio(
                            bookId = book.id,
                            model = cacheModelKey,
                            voiceName = voice,
                            styleId = styleKey,
                            text = norm
                        )
                        if (alreadyCached == null) {
                            val audio = companionService.synthesizeSpeech(
                                provider = provider,
                                text = norm,
                                model = model,
                                voiceName = voice,
                                style = style,
                                customBaseUrl = baseUrl
                            )
                            val targetFile = companionStore.audioCacheFile(
                                bookId = book.id,
                                model = cacheModelKey,
                                voiceName = voice,
                                styleId = styleKey,
                                text = norm,
                                extension = audio.container.extension
                            )
                            companionStore.saveCachedAudio(targetFile, audio.pcmBytes)
                        }
                        val done = pIdx + 1
                        currentStates[chIdx] = currentStates[chIdx].copy(
                            status = ChapterAudioStatus.GENERATING,
                            doneParagraphs = done,
                            totalParagraphs = items.size
                        )
                        publish(
                            book.id,
                            true,
                            chIdx,
                            safeStart,
                            currentStates,
                            "Озвучивается гл. ${chIdx + 1} ($done/${items.size}) · ${provider.shortName}"
                        )
                    }

                    if (!isActive) break
                    currentStates[chIdx] = currentStates[chIdx].copy(
                        status = ChapterAudioStatus.READY,
                        doneParagraphs = items.size,
                        totalParagraphs = items.size,
                        errorMessage = null
                    )
                    val readyTotal = currentStates.count { it.status == ChapterAudioStatus.READY }
                    publish(
                        book.id,
                        true,
                        chIdx,
                        safeStart,
                        currentStates,
                        "Глава ${chIdx + 1} готова — можно слушать! (готово: $readyTotal)"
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

    fun stopGenerating(bookId: String) {
        jobs[bookId]?.cancel()
        jobs.remove(bookId)
    }

    fun playChapterNow(
        book: BookRecord,
        parsedBook: ParsedBook,
        chapterIndex: Int,
        companionData: BookCompanionData?,
        ttsController: TtsController,
        forceEngineMode: TtsEngineMode? = null
    ) {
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
                statusText = statusText,
                errorMessage = null
            ))
        }
    }

    fun release() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
}
