package com.example.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AiAssistantRepository
import com.example.data.AnnotationKind
import com.example.data.BookRecord
import com.example.data.BookStatus
import com.example.data.ChatMessage
import com.example.data.FoliantRepository
import com.example.data.HighlightColor
import com.example.data.ParsedBook
import com.example.data.ReaderSettings
import com.example.engine.BookParsers
import com.example.engine.BookStorage
import com.example.engine.TtsController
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
    private val repository: FoliantRepository,
    private val aiRepository: AiAssistantRepository,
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

    private var saveProgressJob: Job? = null
    private var aiJob: Job? = null
    private var lookupJob: Job? = null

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
                val nextParagraphs = parsed.chapters[nextIdx].blocks.map { it.text }
                ttsController.updateChapterParagraphs(nextParagraphs, 0)
                scheduleProgressSave()
                true
            } else {
                false
            }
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
            val paras = parsed.chapters[safeChapter].blocks.map { it.text }
            ttsController.updateChapterParagraphs(paras, safePara)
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

    fun startTtsFrom(paragraphIndex: Int, settings: ReaderSettings) {
        val parsed = (_bookState.value as? UiState.Success)?.data ?: return
        if (parsed.isPdf) {
            _toastMessage.value = "Озвучка PDF доступна для текстовых книг (EPUB, FB2, TXT, MD)."
            return
        }
        val ch = parsed.chapters.getOrNull(_currentChapterIndex.value) ?: return
        val items = ch.blocks.map { it.text }
        ttsController.setSpeed(settings.ttsSpeed.toFloat())
        ttsController.setPitch(settings.ttsPitch.toFloat())
        ttsController.startReading(items, paragraphIndex, parsed.language)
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
            _explainState.value = AiStreamState.Loading
            val prompt = """
                Книга: «${book.title}» (автор: ${book.author}).
                Объясни глубоко, но лаконично и понятно, что означает этот фрагмент, термин, имя или отсылка (без спойлеров к следующим главам).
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
        ttsController.stop(hideBar = true)
    }
}
