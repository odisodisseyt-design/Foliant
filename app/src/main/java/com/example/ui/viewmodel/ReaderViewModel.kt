package com.example.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AiAssistantRepository
import com.example.data.AiCompanionService
import com.example.data.AnnotationKind
import com.example.data.BookCompanionData
import com.example.data.BookCompanionStore
import com.example.data.BookRecord
import com.example.data.BookStatus
import com.example.data.ChapterTranslationStatus
import com.example.data.ChatMessage
import com.example.data.FoliantDataSource
import com.example.data.GlossaryEntry
import com.example.data.HighlightColor
import com.example.data.ParsedBook
import com.example.data.ReaderSettings
import com.example.data.TextBlock
import com.example.data.TextDisplayMode
import com.example.data.TranslatedChapter
import com.example.data.TranslationJobProgress
import com.example.data.TranslationStyle
import com.example.engine.BookParsers
import com.example.engine.BookStorage
import com.example.engine.TtsController
import com.example.engine.TtsParagraphItem
import com.example.engine.TtsUiState
import com.example.ui.state.AiStreamState
import com.example.ui.state.DictionaryCardResult
import com.example.ui.state.DictionaryLookupState
import com.example.ui.state.UiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val TAG = "ReaderViewModel"

class ReaderViewModel(
    private val book: BookRecord,
    private val repository: FoliantDataSource,
    private val aiRepository: AiAssistantRepository,
    private val companionService: AiCompanionService,
    private val companionStore: BookCompanionStore,
    private val bookStorage: BookStorage,
    val ttsController: TtsController
) : ViewModel() {

    private val _bookState = MutableStateFlow<UiState<ParsedBook>>(UiState.Loading)
    val bookState: StateFlow<UiState<ParsedBook>> = _bookState.asStateFlow()

    private val _currentChapterIndex = MutableStateFlow(book.currentChapterIndex.toInt().coerceAtLeast(0))
    val currentChapterIndex: StateFlow<Int> = _currentChapterIndex.asStateFlow()

    private val _currentParagraphIndex = MutableStateFlow(book.currentParagraphIndex.toInt().coerceAtLeast(0))
    val currentParagraphIndex: StateFlow<Int> = _currentParagraphIndex.asStateFlow()

    private val _progressPercent = MutableStateFlow(book.progressPercent)
    val progressPercent: StateFlow<Double> = _progressPercent.asStateFlow()

    private val _brightnessOverride = MutableStateFlow<Float?>(null)
    val brightnessOverride: StateFlow<Float?> = _brightnessOverride.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    // AI Assistant state
    private val _aiMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val aiMessages: StateFlow<List<ChatMessage>> = _aiMessages.asStateFlow()

    private val _aiStreamState = MutableStateFlow<AiStreamState>(AiStreamState.Idle)
    val aiStreamState: StateFlow<AiStreamState> = _aiStreamState.asStateFlow()

    // Dictionary & translation state
    private val _lookupState = MutableStateFlow<DictionaryLookupState>(DictionaryLookupState.Idle)
    val lookupState: StateFlow<DictionaryLookupState> = _lookupState.asStateFlow()

    private val _explainState = MutableStateFlow<AiStreamState>(AiStreamState.Idle)
    val explainState: StateFlow<AiStreamState> = _explainState.asStateFlow()

    // Local PDF file reference when format == PDF
    private val _pdfFile = MutableStateFlow<File?>(null)
    val pdfFile: StateFlow<File?> = _pdfFile.asStateFlow()

    val ttsState: StateFlow<TtsUiState> = ttsController.state

    // Translation, Auto-Glossary & Spoiler-Free Handbook state
    private val _companionData = MutableStateFlow(BookCompanionData())
    val companionData: StateFlow<BookCompanionData> = _companionData.asStateFlow()

    private val _translationProgress = MutableStateFlow(TranslationJobProgress())
    val translationProgress: StateFlow<TranslationJobProgress> = _translationProgress.asStateFlow()

    private val _handbookLoading = MutableStateFlow(false)
    val handbookLoading: StateFlow<Boolean> = _handbookLoading.asStateFlow()

    private val _handbookError = MutableStateFlow<String?>(null)
    val handbookError: StateFlow<String?> = _handbookError.asStateFlow()

    private var saveProgressJob: Job? = null
    private var aiJob: Job? = null
    private var lookupJob: Job? = null
    private var translationJob: Job? = null
    private var handbookJob: Job? = null

    init {
        ttsController.onParagraphChanged = { pIdx ->
            _currentParagraphIndex.value = pIdx
            scheduleProgressSave()
        }
        ttsController.onChapterFinished = {
            val parsed = (_bookState.value as? UiState.Success)?.data
            if (parsed != null && _currentChapterIndex.value + 1 < parsed.chapters.size) {
                val nextIdx = _currentChapterIndex.value + 1
                _currentChapterIndex.value = nextIdx
                _currentParagraphIndex.value = 0
                ttsController.updateChapterItems(buildTtsItemsForChapter(parsed, nextIdx), 0)
                scheduleProgressSave()
                true
            } else {
                false
            }
        }
        viewModelScope.launch {
            _companionData.value = companionStore.load(book.id)
        }
        loadBookContent()
    }

    private fun loadBookContent() {
        viewModelScope.launch {
            _bookState.value = UiState.Loading
            try {
                val localFile = bookStorage.getBookFile(book.localFileName)
                if (localFile == null) {
                    _bookState.value = UiState.Error(
                        "Локальный файл книги не найден на этом устройстве. Вернитесь на Полку, чтобы привязать файл."
                    )
                    return@launch
                }
                val parsed = withContext(Dispatchers.IO) {
                    BookParsers.parseFile(localFile, book.bookFormat, book.title)
                }
                if (parsed.isPdf) {
                    _pdfFile.value = localFile
                }
                val safeChapter = book.currentChapterIndex.toInt().coerceIn(0, (parsed.totalChaptersCount - 1).coerceAtLeast(0))
                val maxPara = if (parsed.isPdf) 0 else (parsed.chapters.getOrNull(safeChapter)?.blocks?.lastIndex ?: 0)
                val safePara = book.currentParagraphIndex.toInt().coerceIn(0, maxPara.coerceAtLeast(0))
                _currentChapterIndex.value = safeChapter
                _currentParagraphIndex.value = safePara
                _progressPercent.value = computeProgress(parsed, safeChapter, safePara)
                _bookState.value = UiState.Success(parsed)
                scheduleProgressSave(delayMs = 400L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse book", e)
                _bookState.value = UiState.Error(e.localizedMessage ?: "Не удалось открыть книгу.")
            }
        }
    }

    private fun computeProgress(parsed: ParsedBook, chapterIdx: Int, paraIdx: Int): Double {
        if (parsed.isPdf) {
            return if (parsed.pdfPageCount <= 1) 100.0
            else ((chapterIdx + 1).toDouble() / parsed.pdfPageCount.toDouble() * 100.0).coerceIn(0.0, 100.0)
        }
        val totalUnits = parsed.chapters.sumOf { it.blocks.size }.coerceAtLeast(1)
        val completedBefore = parsed.chapters.take(chapterIdx).sumOf { it.blocks.size }
        val currentUnits = (completedBefore + paraIdx + 1).coerceIn(1, totalUnits)
        return (currentUnits.toDouble() / totalUnits.toDouble() * 100.0).coerceIn(0.0, 100.0)
    }

    fun navigateTo(chapterIndex: Int, paragraphIndex: Int = 0) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        val safeChapter = chapterIndex.coerceIn(0, (parsed.totalChaptersCount - 1).coerceAtLeast(0))
        val maxPara = if (parsed.isPdf) 0 else (parsed.chapters.getOrNull(safeChapter)?.blocks?.lastIndex ?: 0)
        val safePara = paragraphIndex.coerceIn(0, maxPara.coerceAtLeast(0))
        _currentChapterIndex.value = safeChapter
        _currentParagraphIndex.value = safePara
        _progressPercent.value = computeProgress(parsed, safeChapter, safePara)
        if (ttsController.state.value.speaking && !parsed.isPdf) {
            ttsController.updateChapterItems(buildTtsItemsForChapter(parsed, safeChapter), safePara)
        }
        scheduleProgressSave()
    }

    fun updateParagraphPosition(paragraphIndex: Int) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) return
        val maxPara = parsed.chapters.getOrNull(_currentChapterIndex.value)?.blocks?.lastIndex ?: 0
        val safePara = paragraphIndex.coerceIn(0, maxPara.coerceAtLeast(0))
        _currentParagraphIndex.value = safePara
        _progressPercent.value = computeProgress(parsed, _currentChapterIndex.value, safePara)
        scheduleProgressSave()
    }

    fun jumpByProgressFraction(fraction: Float) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        val f = fraction.coerceIn(0f, 1f)
        if (parsed.isPdf) {
            val page = (f * (parsed.pdfPageCount - 1)).toInt()
            navigateTo(page, 0)
            return
        }
        val totalUnits = parsed.totalUnits.coerceAtLeast(1)
        val targetUnit = (f * (totalUnits - 1)).toInt()
        var acc = 0
        for (ch in parsed.chapters) {
            if (targetUnit < acc + ch.blocks.size) {
                navigateTo(ch.index, targetUnit - acc)
                return
            }
            acc += ch.blocks.size
        }
        navigateTo(parsed.chapters.lastIndex, parsed.chapters.last().blocks.lastIndex.coerceAtLeast(0))
    }

    fun setBrightnessOverride(value: Float?) {
        _brightnessOverride.value = value?.coerceIn(0.08f, 1.0f)
    }

    private fun scheduleProgressSave(delayMs: Long = 1200L) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        saveProgressJob?.cancel()
        saveProgressJob = viewModelScope.launch {
            delay(delayMs)
            val pct = _progressPercent.value
            val status = when {
                pct >= 98.5 -> BookStatus.FINISHED
                pct > 0.5 -> BookStatus.READING
                else -> BookStatus.READING
            }
            repository.updateReadingProgress(
                bookId = book.id,
                chapterIndex = _currentChapterIndex.value,
                paragraphIndex = _currentParagraphIndex.value,
                totalChapters = parsed.totalChaptersCount,
                progressPercent = pct,
                status = status
            )
        }
    }

    fun saveProgressImmediately() {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        saveProgressJob?.cancel()
        val pct = _progressPercent.value
        val status = if (pct >= 98.5) BookStatus.FINISHED else BookStatus.READING
        viewModelScope.launch {
            repository.updateReadingProgress(
                bookId = book.id,
                chapterIndex = _currentChapterIndex.value,
                paragraphIndex = _currentParagraphIndex.value,
                totalChapters = parsed.totalChaptersCount,
                progressPercent = pct,
                status = status
            )
        }
    }

    // --- TTS ---

    private fun buildTtsItemsForChapter(parsed: ParsedBook, chapterIdx: Int): List<TtsParagraphItem> {
        val ch = parsed.chapters.getOrNull(chapterIdx) ?: return emptyList()
        val data = _companionData.value
        val useTranslation = data.displayMode != TextDisplayMode.ORIGINAL
        val translatedBlocks = if (useTranslation) data.translations[chapterIdx]?.blocks.orEmpty() else emptyMap()
        return ch.blocks.map { block ->
            val spoken = translatedBlocks[block.index]?.takeIf { it.isNotBlank() } ?: block.text
            TtsParagraphItem(text = spoken, kind = block.kind)
        }
    }

    private fun preferredTtsLanguage(parsed: ParsedBook): String {
        val data = _companionData.value
        val hasTranslatedChapter = data.translations[_currentChapterIndex.value]?.blocks?.isNotEmpty() == true
        return if (data.displayMode != TextDisplayMode.ORIGINAL && hasTranslatedChapter) "ru-RU" else parsed.language
    }

    fun startTtsFrom(paragraphIndex: Int, settings: ReaderSettings) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) {
            _toastMessage.value = "Озвучка PDF доступна для текстовых книг (EPUB, FB2, TXT, MD)."
            return
        }
        val items = buildTtsItemsForChapter(parsed, _currentChapterIndex.value)
        ttsController.setSpeed(settings.ttsSpeed.toFloat())
        ttsController.setPitch(settings.ttsPitch.toFloat())
        ttsController.startReadingItems(
            paragraphItems = items,
            startIndex = paragraphIndex,
            preferredLanguageCode = preferredTtsLanguage(parsed),
            bookId = book.id
        )
    }

    // --- Translation, Auto-Glossary & Spoiler-Free Handbook ---

    private fun persistCompanion(next: BookCompanionData) {
        _companionData.value = next
        viewModelScope.launch {
            companionStore.save(book.id, next)
        }
    }

    fun setDisplayMode(mode: TextDisplayMode) {
        val next = _companionData.value.copy(displayMode = mode)
        persistCompanion(next)
        val parsed = (_bookState.value as? UiState.Success)?.data
        if (parsed != null && !parsed.isPdf && ttsController.state.value.speaking) {
            ttsController.updateChapterItems(
                buildTtsItemsForChapter(parsed, _currentChapterIndex.value),
                _currentParagraphIndex.value
            )
        }
    }

    fun setTranslationStyle(style: TranslationStyle) {
        persistCompanion(_companionData.value.copy(style = style))
    }

    fun updateGlossaryEntry(entry: GlossaryEntry) {
        val updated = _companionData.value.glossary.map {
            if (it.id == entry.id) entry.copy(manualOverride = true) else it
        }
        persistCompanion(_companionData.value.copy(glossary = updated))
        _toastMessage.value = "Термин глоссария обновлён."
    }

    fun addManualGlossaryEntry(original: String, translation: String, category: String, note: String) {
        val orig = original.trim()
        val trans = translation.trim()
        if (orig.isEmpty() || trans.isEmpty()) return
        val newEntry = GlossaryEntry(
            id = "g_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            original = orig,
            translation = trans,
            category = category.ifBlank { "Термин" },
            note = note.trim(),
            manualOverride = true
        )
        persistCompanion(_companionData.value.copy(glossary = _companionData.value.glossary + newEntry))
        _toastMessage.value = "Термин добавлен в глоссарий."
    }

    fun deleteGlossaryEntry(entryId: String) {
        val next = _companionData.value.glossary.filterNot { it.id == entryId }
        persistCompanion(_companionData.value.copy(glossary = next))
    }

    fun translateCurrentChapter() {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) {
            _toastMessage.value = "Поглавный перевод поддерживается для EPUB, FB2, TXT и MD."
            return
        }
        launchTranslationQueue(parsed, listOf(_currentChapterIndex.value))
    }

    fun translateEntireBook() {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) {
            _toastMessage.value = "Поглавный перевод поддерживается для EPUB, FB2, TXT и MD."
            return
        }
        val currentTranslations = _companionData.value.translations
        val remaining = parsed.chapters.map { it.index }.filter { idx ->
            currentTranslations[idx]?.status != ChapterTranslationStatus.DONE
        }
        if (remaining.isEmpty()) {
            _toastMessage.value = "Вся книга уже переведена на русский."
            return
        }
        launchTranslationQueue(parsed, remaining)
    }

    fun pauseTranslation() {
        translationJob?.cancel()
        translationJob = null
        _translationProgress.update {
            it.copy(
                running = false,
                paused = true,
                statusText = "Перевод на паузе. Прогресс сохранён."
            )
        }
    }

    fun clearTranslations() {
        translationJob?.cancel()
        translationJob = null
        _translationProgress.value = TranslationJobProgress()
        persistCompanion(
            _companionData.value.copy(
                displayMode = TextDisplayMode.ORIGINAL,
                translations = emptyMap()
            )
        )
        _toastMessage.value = "Перевод книги очищен."
    }

    private fun launchTranslationQueue(parsed: ParsedBook, chapterIndices: List<Int>) {
        if (chapterIndices.isEmpty()) return
        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            val totalBooksChapters = parsed.chapters.size
            val style = _companionData.value.style
            var completedNow = _companionData.value.translations.values.count { it.status == ChapterTranslationStatus.DONE }

            _translationProgress.value = TranslationJobProgress(
                running = true,
                paused = false,
                currentChapterIndex = chapterIndices.first(),
                totalChapters = totalBooksChapters,
                completedChapters = completedNow,
                statusText = "Подготовка перевода…"
            )

            try {
                for (chIdx in chapterIndices) {
                    val chapter = parsed.chapters.getOrNull(chIdx) ?: continue
                    _translationProgress.update {
                        it.copy(
                            currentChapterIndex = chIdx,
                            completedChapters = completedNow,
                            statusText = "Обновляем глоссарий для главы ${chIdx + 1}…"
                        )
                    }

                    // 1. Auto-glossary extraction for new names/terms
                    val chapterText = chapter.blocks.joinToString("\n") { it.text }
                    val existingGlossary = _companionData.value.glossary
                    val newTerms = runCatching {
                        companionService.extractGlossaryTerms(
                            bookTitle = parsed.title,
                            bookAuthor = parsed.author,
                            chapterText = chapterText,
                            existingGlossary = existingGlossary
                        )
                    }.getOrElse { e ->
                        if (e is CancellationException) throw e
                        if (e is IllegalStateException && e.message?.contains("API ключ") == true) throw e
                        Log.w(TAG, "Glossary extraction skipped for chapter $chIdx", e)
                        emptyList()
                    }

                    if (newTerms.isNotEmpty()) {
                        val merged = _companionData.value.glossary + newTerms
                        persistCompanion(_companionData.value.copy(glossary = merged))
                    }

                    // 2. Chunked translation preserving paragraph indices
                    val translatedBlocks = _companionData.value.translations[chIdx]?.blocks.orEmpty().toMutableMap()
                    var translatedTitle = _companionData.value.translations[chIdx]?.translatedTitle.orEmpty()
                    val chunks = buildTranslationChunks(chapter.blocks, maxChars = 2200)
                    var previousContext = ""

                    chunks.forEachIndexed { chunkIdx, chunk ->
                        _translationProgress.update {
                            it.copy(
                                statusText = "Перевод главы ${chIdx + 1} из $totalBooksChapters (блок ${chunkIdx + 1}/${chunks.size})…"
                            )
                        }
                        val chunkRes = companionService.translateChunk(
                            bookTitle = parsed.title,
                            bookAuthor = parsed.author,
                            chapterTitleToTranslate = if (chunkIdx == 0) chapter.title else null,
                            blocks = chunk,
                            style = style,
                            glossary = _companionData.value.glossary,
                            previousContext = previousContext
                        )
                        if (chunkIdx == 0 && !chunkRes.translatedTitle.isNullOrBlank()) {
                            translatedTitle = chunkRes.translatedTitle
                        }
                        translatedBlocks.putAll(chunkRes.blocks)
                        previousContext = chunk.lastOrNull()?.text.orEmpty()

                        // Save incremental progress after every chunk
                        val partialMap = _companionData.value.translations.toMutableMap()
                        partialMap[chIdx] = TranslatedChapter(
                            chapterIndex = chIdx,
                            translatedTitle = translatedTitle.ifBlank { chapter.title },
                            blocks = translatedBlocks.toMap(),
                            status = ChapterTranslationStatus.IN_PROGRESS,
                            updatedAt = System.currentTimeMillis()
                        )
                        persistCompanion(_companionData.value.copy(translations = partialMap))
                    }

                    val doneMap = _companionData.value.translations.toMutableMap()
                    doneMap[chIdx] = TranslatedChapter(
                        chapterIndex = chIdx,
                        translatedTitle = translatedTitle.ifBlank { chapter.title },
                        blocks = translatedBlocks.toMap(),
                        status = ChapterTranslationStatus.DONE,
                        updatedAt = System.currentTimeMillis()
                    )
                    // Switch reader to Translated automatically after the very first finished chapter
                    val nextMode = if (_companionData.value.displayMode == TextDisplayMode.ORIGINAL) {
                        TextDisplayMode.TRANSLATED
                    } else {
                        _companionData.value.displayMode
                    }
                    persistCompanion(_companionData.value.copy(displayMode = nextMode, translations = doneMap))
                    completedNow = doneMap.values.count { it.status == ChapterTranslationStatus.DONE }
                }

                _translationProgress.value = TranslationJobProgress(
                    running = false,
                    paused = false,
                    totalChapters = totalBooksChapters,
                    completedChapters = completedNow,
                    statusText = "Перевод готов ($completedNow из $totalBooksChapters глав)."
                )
                _toastMessage.value = "Перевод завершён!"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Translation failed", e)
                val msg = e.localizedMessage ?: "Не удалось перевести главу."
                val chIdx = _translationProgress.value.currentChapterIndex
                if (chIdx >= 0) {
                    val errMap = _companionData.value.translations.toMutableMap()
                    val existing = errMap[chIdx]
                    errMap[chIdx] = (existing ?: TranslatedChapter(chapterIndex = chIdx)).copy(
                        status = ChapterTranslationStatus.ERROR,
                        errorMessage = msg,
                        updatedAt = System.currentTimeMillis()
                    )
                    persistCompanion(_companionData.value.copy(translations = errMap))
                }
                _translationProgress.update {
                    it.copy(
                        running = false,
                        paused = true,
                        statusText = "Остановлено из-за ошибки",
                        errorMessage = msg
                    )
                }
            }
        }
    }

    private fun buildTranslationChunks(blocks: List<TextBlock>, maxChars: Int): List<List<TextBlock>> {
        val result = mutableListOf<List<TextBlock>>()
        var current = mutableListOf<TextBlock>()
        var chars = 0
        for (block in blocks) {
            if (block.text.isBlank()) continue
            if (current.isNotEmpty() && chars + block.text.length > maxChars) {
                result.add(current)
                current = mutableListOf()
                chars = 0
            }
            current.add(block)
            chars += block.text.length
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    fun refreshHandbook() {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) {
            _handbookError.value = "Справочник доступен для текстовых книг (EPUB, FB2, TXT, MD)."
            return
        }
        val upToChapter = _currentChapterIndex.value
        handbookJob?.cancel()
        handbookJob = viewModelScope.launch {
            _handbookLoading.value = true
            _handbookError.value = null
            try {
                val digest = buildString {
                    val startIdx = (upToChapter - 5).coerceAtLeast(0)
                    for (i in startIdx..upToChapter) {
                        val ch = parsed.chapters.getOrNull(i) ?: continue
                        appendLine("=== Глава ${i + 1}: ${ch.title} ===")
                        val chText = ch.blocks.joinToString("\n") { it.text }.take(4000)
                        appendLine(chText)
                        appendLine()
                    }
                }
                val handbook = companionService.generateHandbook(
                    bookTitle = parsed.title,
                    bookAuthor = parsed.author,
                    coveredUpToChapter = upToChapter,
                    chaptersDigest = digest,
                    existingHandbook = _companionData.value.handbook
                )
                persistCompanion(_companionData.value.copy(handbook = handbook))
                _toastMessage.value = "Справочник обновлён до главы ${upToChapter + 1}."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Handbook generation failed", e)
                _handbookError.value = e.localizedMessage ?: "Не удалось обновить справочник."
            } finally {
                _handbookLoading.value = false
            }
        }
    }

    // --- Bookmarks, highlights & notes ---

    fun toggleBookmarkAtCurrent() {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        val chIdx = _currentChapterIndex.value
        val pIdx = _currentParagraphIndex.value
        val chapter = parsed.chapters.getOrNull(chIdx) ?: return
        val excerpt = if (parsed.isPdf) "Страница ${chIdx + 1}"
        else chapter.blocks.getOrNull(pIdx)?.text?.take(180).orEmpty().ifBlank { chapter.title }
        viewModelScope.launch {
            repository.addAnnotation(
                bookId = book.id,
                bookTitle = book.title,
                bookAuthor = book.author,
                kind = AnnotationKind.BOOKMARK,
                chapterIndex = chIdx,
                paragraphIndex = pIdx,
                chapterTitle = chapter.title,
                quoteText = excerpt,
                noteText = null,
                color = HighlightColor.AMBER
            ).onSuccess {
                _toastMessage.value = "Закладка сохранена."
            }.onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось сохранить закладку."
            }
        }
    }

    fun saveHighlight(
        chapterIndex: Int,
        paragraphIndex: Int,
        quoteText: String,
        noteText: String?,
        color: HighlightColor
    ) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        val chTitle = parsed.chapters.getOrNull(chapterIndex)?.title ?: "Глава ${chapterIndex + 1}"
        val kind = if (!noteText.isNullOrBlank()) AnnotationKind.NOTE else AnnotationKind.HIGHLIGHT
        viewModelScope.launch {
            repository.addAnnotation(
                bookId = book.id,
                bookTitle = book.title,
                bookAuthor = book.author,
                kind = kind,
                chapterIndex = chapterIndex,
                paragraphIndex = paragraphIndex,
                chapterTitle = chTitle,
                quoteText = quoteText,
                noteText = noteText,
                color = color
            ).onSuccess {
                _toastMessage.value = if (kind == AnnotationKind.NOTE) "Заметка и выделение сохранены." else "Цитата сохранена."
            }.onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось сохранить выделение."
            }
        }
    }

    // --- Dictionary & AI Lookup ---

    fun lookupSelection(selectedText: String, contextSentence: String, targetLanguage: String) {
        lookupJob?.cancel()
        lookupJob = viewModelScope.launch {
            _explainState.value = AiStreamState.Idle
            _lookupState.value = DictionaryLookupState.Loading
            try {
                val card = aiRepository.lookupWordOrPhrase(
                    selectedText = selectedText.trim(),
                    contextSentence = contextSentence.take(800),
                    bookTitle = book.title,
                    targetLanguage = targetLanguage
                )
                _lookupState.value = DictionaryLookupState.Success(card)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Dictionary lookup timed out", e)
                _lookupState.value = DictionaryLookupState.Error("Превышено время ожидания словаря. Попробуйте снова.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Dictionary lookup failed", e)
                _lookupState.value = DictionaryLookupState.Error(
                    e.localizedMessage ?: "Не удалось получить перевод и толкование."
                )
            }
        }
    }

    fun explainSelection(selectedText: String, contextSentence: String) {
        lookupJob?.cancel()
        lookupJob = viewModelScope.launch {
            _lookupState.value = DictionaryLookupState.Idle
            _explainState.value = AiStreamState.Loading
            val prompt = """
                Книга: «${book.title}» (автор: ${book.author}).
                Объясни просто, ясно и по существу, что означает это слово, выражение или отрывок именно в этом контексте книги (без спойлеров к следующим главам).
                Фрагмент: "$selectedText"
                Контекст: "$contextSentence"
            """.trimIndent()
            try {
                var lastText = ""
                aiRepository.streamPrompt(prompt).collect { partial ->
                    lastText = partial
                    _explainState.value = AiStreamState.Streaming(partial)
                }
                _explainState.value = AiStreamState.Success(lastText)
            } catch (e: TimeoutCancellationException) {
                _explainState.value = AiStreamState.Error("Время ожидания ИИ истекло. Попробуйте ещё раз.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Explain selection failed", e)
                _explainState.value = AiStreamState.Error(e.localizedMessage ?: "Не удалось получить разбор от ИИ.")
            }
        }
    }

    fun resetSelectionAiStates() {
        lookupJob?.cancel()
        _lookupState.value = DictionaryLookupState.Idle
        _explainState.value = AiStreamState.Idle
    }

    fun saveWordToVocabulary(card: DictionaryCardResult, contextSentence: String) {
        viewModelScope.launch {
            repository.addVocabularyEntry(
                word = card.word,
                translation = card.translation,
                definition = card.definition,
                synonyms = card.synonyms.ifBlank { null },
                contextSentence = contextSentence.take(1500),
                sourceLang = card.sourceLang,
                targetLang = card.targetLang,
                bookId = book.id,
                bookTitle = book.title
            ).onSuccess {
                _toastMessage.value = "«${card.word}» добавлено в словарь."
            }.onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось сохранить слово."
            }
        }
    }

    // --- AI Companion Chat & Quick Actions ---

    private fun buildChapterContextSnippet(): String {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return "Книга: ${book.title}"
        val chIdx = _currentChapterIndex.value
        val chapter = parsed.chapters.getOrNull(chIdx) ?: return "Книга: ${book.title}"
        val pIdx = _currentParagraphIndex.value
        val textSlice = if (parsed.isPdf) {
            "Читатель находится на странице ${chIdx + 1} из ${parsed.pdfPageCount} PDF-документа."
        } else {
            val uptoCurrent = chapter.blocks.take((pIdx + 8).coerceAtLeast(10))
                .joinToString("\n") { it.text }
                .take(4500)
            "Глава ${chIdx + 1}: «${chapter.title}»\n\n$uptoCurrent"
        }
        return "Книга: «${book.title}», автор: ${book.author}.\n$textSlice"
    }

    fun sendAiMessage(userPrompt: String, quickActionPrompt: String? = null) {
        val displayMsg = userPrompt.trim()
        if (displayMsg.isBlank()) return
        val fullPrompt = quickActionPrompt ?: displayMsg
        val historySnapshot = _aiMessages.value.filter { !it.isStreaming }
        val userEntry = ChatMessage(UUID.randomUUID().toString(), isUser = true, text = displayMsg)
        val botId = UUID.randomUUID().toString()
        val botPlaceholder = ChatMessage(botId, isUser = false, text = "", isStreaming = true)

        _aiMessages.value = historySnapshot + userEntry + botPlaceholder
        _aiStreamState.value = AiStreamState.Loading

        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            try {
                val contextText = buildChapterContextSnippet()
                var finalReply = ""
                aiRepository.streamChat(historySnapshot, contextText, fullPrompt).collect { partial ->
                    finalReply = partial
                    _aiStreamState.value = AiStreamState.Streaming(partial)
                    _aiMessages.update { list ->
                        list.map { if (it.id == botId) it.copy(text = partial, isStreaming = true) else it }
                    }
                }
                _aiMessages.update { list ->
                    list.map { if (it.id == botId) it.copy(text = finalReply, isStreaming = false) else it }
                }
                _aiStreamState.value = AiStreamState.Success(finalReply)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI chat timed out", e)
                val msg = "Время ожидания ответа ИИ истекло. Попробуйте ещё раз."
                _aiMessages.update { list -> list.filterNot { it.id == botId } }
                _aiStreamState.value = AiStreamState.Error(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI chat failed", e)
                val msg = e.localizedMessage ?: "Не удалось связаться с ИИ-помощником."
                _aiMessages.update { list -> list.filterNot { it.id == botId } }
                _aiStreamState.value = AiStreamState.Error(msg)
            }
        }
    }

    fun clearAiChat() {
        aiJob?.cancel()
        _aiMessages.value = emptyList()
        _aiStreamState.value = AiStreamState.Idle
    }

    fun showToastMessage(message: String) { _toastMessage.value = message }

    fun clearToast() { _toastMessage.value = null }

    fun searchInBook(query: String): List<Triple<Int, Int, String>> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return emptyList()
        if (parsed.isPdf) return emptyList()
        val results = mutableListOf<Triple<Int, Int, String>>()
        for (ch in parsed.chapters) {
            for (block in ch.blocks) {
                if (block.text.contains(q, ignoreCase = true)) {
                    results.add(Triple(ch.index, block.index, block.text))
                    if (results.size >= 60) return results
                }
            }
        }
        return results
    }

    override fun onCleared() {
        super.onCleared()
        saveProgressJob?.cancel()
        aiJob?.cancel()
        lookupJob?.cancel()
        translationJob?.cancel()
        handbookJob?.cancel()
        ttsController.stop(hideBar = true)
    }
}
