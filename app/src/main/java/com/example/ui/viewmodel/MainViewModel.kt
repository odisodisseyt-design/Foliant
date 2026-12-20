package com.example.ui.viewmodel

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AnnotationKind
import com.example.data.AnnotationRecord
import com.example.data.BookFormat
import com.example.data.BookRecord
import com.example.data.BookStatus
import com.example.data.FoliantRepository
import com.example.data.HighlightColor
import com.example.data.ReaderSettings
import com.example.data.VocabularyRecord
import com.example.data.ZipBookCandidate
import com.example.engine.BookStorage
import com.example.ui.state.UiState
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LibraryFilter(val label: String) {
    ALL("Все"),
    READING("Читаю"),
    FAVORITES("Избранное"),
    FINISHED("Прочитано")
}

enum class LibrarySort(val label: String) {
    RECENT("Недавние"),
    TITLE("Название"),
    AUTHOR("Автор"),
    PROGRESS("Прогресс")
}

data class PendingZipImport(
    val zipFile: File,
    val candidates: List<ZipBookCandidate>
)

class MainViewModel(
    val uid: String,
    private val repository: FoliantRepository,
    val bookStorage: BookStorage
) : ViewModel() {

    val booksState: StateFlow<UiState<List<BookRecord>>> = repository.observeBooks(uid)
        .map<List<BookRecord>, UiState<List<BookRecord>>> { UiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(UiState.Error((fsErr ?: error).localizedMessage ?: "Не удалось загрузить библиотеку."))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Loading)

    val annotationsState: StateFlow<UiState<List<AnnotationRecord>>> = repository.observeAnnotations(uid)
        .map<List<AnnotationRecord>, UiState<List<AnnotationRecord>>> { UiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(UiState.Error((fsErr ?: error).localizedMessage ?: "Не удалось загрузить цитаты."))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Loading)

    val vocabularyState: StateFlow<UiState<List<VocabularyRecord>>> = repository.observeVocabulary(uid)
        .map<List<VocabularyRecord>, UiState<List<VocabularyRecord>>> { UiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(UiState.Error((fsErr ?: error).localizedMessage ?: "Не удалось загрузить словарь."))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Loading)

    val settingsState: StateFlow<ReaderSettings> = repository.observeReaderSettings(uid)
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(ReaderSettings(userId = uid))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), ReaderSettings(userId = uid))

    private val _selectedFilter = MutableStateFlow(LibraryFilter.ALL)
    val selectedFilter: StateFlow<LibraryFilter> = _selectedFilter.asStateFlow()

    private val _selectedFormat = MutableStateFlow<BookFormat?>(null)
    val selectedFormat: StateFlow<BookFormat?> = _selectedFormat.asStateFlow()

    private val _selectedSort = MutableStateFlow(LibrarySort.RECENT)
    val selectedSort: StateFlow<LibrarySort> = _selectedSort.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _gridView = MutableStateFlow(true)
    val gridView: StateFlow<Boolean> = _gridView.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _pendingZip = MutableStateFlow<PendingZipImport?>(null)
    val pendingZip: StateFlow<PendingZipImport?> = _pendingZip.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _localStorageBytes = MutableStateFlow(bookStorage.calculateLocalSizeBytes())
    val localStorageBytes: StateFlow<Long> = _localStorageBytes.asStateFlow()

    fun setFilter(filter: LibraryFilter) { _selectedFilter.value = filter }
    fun setFormatFilter(format: BookFormat?) { _selectedFormat.value = format }
    fun setSort(sort: LibrarySort) { _selectedSort.value = sort }
    fun setSearchQuery(query: String) { _searchQuery.value = query }
    fun toggleGridView() { _gridView.value = !_gridView.value }
    fun clearToast() { _toastMessage.value = null }
    fun showToast(msg: String) { _toastMessage.value = msg }

    fun refreshLocalStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _localStorageBytes.value = bookStorage.calculateLocalSizeBytes()
        }
    }

    fun clearTempCache() {
        viewModelScope.launch(Dispatchers.IO) {
            bookStorage.clearTempCache()
            _localStorageBytes.value = bookStorage.calculateLocalSizeBytes()
            _toastMessage.value = "Временный кэш очищен."
        }
    }

    fun importBooksFromUris(uris: List<Uri>, onBookReady: ((BookRecord) -> Unit)? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importing.value = true
            try {
                var importedCount = 0
                for (uri in uris) {
                    val result = withContext(Dispatchers.IO) { bookStorage.importFromUri(uri) }
                    when (result) {
                        is BookStorage.ImportUriResult.Imported -> {
                            val stored = result.stored
                            val createRes = repository.createBook(
                                title = stored.parsed.title,
                                author = stored.parsed.author,
                                format = stored.format,
                                language = stored.parsed.language,
                                description = stored.parsed.description,
                                fileChecksum = stored.checksum,
                                fileSizeBytes = stored.sizeBytes,
                                localFileName = stored.fileName,
                                totalChapters = stored.parsed.totalChaptersCount,
                                totalUnits = stored.parsed.totalUnits,
                                sampleBook = false
                            )
                            createRes.onSuccess { bookId ->
                                withContext(Dispatchers.IO) {
                                    bookStorage.saveCover(bookId, stored.parsed.coverBytes)
                                }
                                importedCount++
                                if (uris.size == 1 && onBookReady != null) {
                                    onBookReady(
                                        BookRecord(
                                            id = bookId,
                                            userId = uid,
                                            title = stored.parsed.title,
                                            author = stored.parsed.author,
                                            format = stored.format.name,
                                            language = stored.parsed.language,
                                            description = stored.parsed.description,
                                            fileChecksum = stored.checksum,
                                            fileSizeBytes = stored.sizeBytes,
                                            localFileName = stored.fileName,
                                            totalChapters = stored.parsed.totalChaptersCount.toLong(),
                                            totalUnits = stored.parsed.totalUnits.toLong()
                                        )
                                    )
                                }
                            }.onFailure { err ->
                                _toastMessage.value = err.localizedMessage ?: "Не удалось сохранить книгу в облако."
                            }
                        }
                        is BookStorage.ImportUriResult.NeedsZipSelection -> {
                            _pendingZip.value = PendingZipImport(result.tempZipFile, result.candidates)
                        }
                    }
                }
                if (importedCount > 0) {
                    _toastMessage.value = if (importedCount == 1) "Книга добавлена на полку." else "Добавлено книг: $importedCount."
                }
                refreshLocalStorageStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "Import failed", e)
                _toastMessage.value = e.localizedMessage ?: "Не удалось импортировать файл."
            } finally {
                _importing.value = false
            }
        }
    }

    fun importSelectedFromZip(candidates: List<ZipBookCandidate>) {
        val pending = _pendingZip.value ?: return
        _pendingZip.value = null
        if (candidates.isEmpty()) {
            runCatching { pending.zipFile.delete() }
            return
        }
        viewModelScope.launch {
            _importing.value = true
            try {
                var added = 0
                for (candidate in candidates) {
                    val stored = withContext(Dispatchers.IO) {
                        bookStorage.extractZipCandidate(pending.zipFile, candidate)
                    }
                    repository.createBook(
                        title = stored.parsed.title,
                        author = stored.parsed.author,
                        format = stored.format,
                        language = stored.parsed.language,
                        description = stored.parsed.description,
                        fileChecksum = stored.checksum,
                        fileSizeBytes = stored.sizeBytes,
                        localFileName = stored.fileName,
                        totalChapters = stored.parsed.totalChaptersCount,
                        totalUnits = stored.parsed.totalUnits,
                        sampleBook = false
                    ).onSuccess { bookId ->
                        withContext(Dispatchers.IO) {
                            bookStorage.saveCover(bookId, stored.parsed.coverBytes)
                        }
                        added++
                    }
                }
                _toastMessage.value = "Извлечено книг из архива: $added."
                refreshLocalStorageStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "ZIP extraction failed", e)
                _toastMessage.value = e.localizedMessage ?: "Ошибка распаковки архива."
            } finally {
                runCatching { pending.zipFile.delete() }
                _importing.value = false
            }
        }
    }

    fun dismissPendingZip() {
        _pendingZip.value?.zipFile?.let { runCatching { it.delete() } }
        _pendingZip.value = null
    }

    fun relinkLocalFileForBook(book: BookRecord, uri: Uri, onDone: (BookRecord) -> Unit) {
        viewModelScope.launch {
            _importing.value = true
            try {
                val result = withContext(Dispatchers.IO) { bookStorage.importFromUri(uri) }
                if (result is BookStorage.ImportUriResult.Imported) {
                    val stored = result.stored
                    repository.updateBookLocalFile(
                        bookId = book.id,
                        localFileName = stored.fileName,
                        totalChapters = stored.parsed.totalChaptersCount,
                        totalUnits = stored.parsed.totalUnits
                    ).onSuccess {
                        withContext(Dispatchers.IO) {
                            bookStorage.saveCover(book.id, stored.parsed.coverBytes)
                        }
                        _toastMessage.value = "Файл книги успешно привязан."
                        refreshLocalStorageStats()
                        onDone(book.copy(localFileName = stored.fileName))
                    }.onFailure { err ->
                        _toastMessage.value = err.localizedMessage ?: "Не удалось обновить ссылку на файл."
                    }
                } else {
                    _toastMessage.value = "Для привязки выберите распакованный файл книги."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = e.localizedMessage ?: "Не удалось привязать файл."
            } finally {
                _importing.value = false
            }
        }
    }

    fun openOrCreateWelcomeGuide(onOpen: (BookRecord) -> Unit) {
        val currentBooks = (booksState.value as? UiState.Success)?.data.orEmpty()
        val existingSample = currentBooks.firstOrNull { it.sampleBook && bookStorage.getBookFile(it.localFileName) != null }
        if (existingSample != null) {
            onOpen(existingSample)
            return
        }
        viewModelScope.launch {
            _importing.value = true
            try {
                val stored = withContext(Dispatchers.IO) { bookStorage.createWelcomeGuideFile() }
                repository.createBook(
                    title = "Добро пожаловать в Фолиант",
                    author = "Руководство читателя",
                    format = BookFormat.MD,
                    language = "ru",
                    description = "Короткая интерактивная книга для проверки тем, шрифтов, озвучки, словаря и ИИ-помощника.",
                    fileChecksum = stored.checksum,
                    fileSizeBytes = stored.sizeBytes,
                    localFileName = stored.fileName,
                    totalChapters = stored.parsed.totalChaptersCount,
                    totalUnits = stored.parsed.totalUnits,
                    sampleBook = true
                ).onSuccess { bookId ->
                    val record = BookRecord(
                        id = bookId,
                        userId = uid,
                        title = "Добро пожаловать в Фолиант",
                        author = "Руководство читателя",
                        format = BookFormat.MD.name,
                        language = "ru",
                        fileChecksum = stored.checksum,
                        fileSizeBytes = stored.sizeBytes,
                        localFileName = stored.fileName,
                        totalChapters = stored.parsed.totalChaptersCount.toLong(),
                        totalUnits = stored.parsed.totalUnits.toLong(),
                        status = BookStatus.READING.name,
                        sampleBook = true
                    )
                    refreshLocalStorageStats()
                    onOpen(record)
                }.onFailure { err ->
                    _toastMessage.value = err.localizedMessage ?: "Не удалось создать руководство."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = e.localizedMessage ?: "Ошибка создания руководства."
            } finally {
                _importing.value = false
            }
        }
    }

    fun toggleFavorite(book: BookRecord) {
        viewModelScope.launch {
            repository.toggleBookFavorite(book.id, !book.favorite).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось обновить избранное."
            }
        }
    }

    fun deleteBook(book: BookRecord) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                bookStorage.deleteLocalBook(book.localFileName, book.id)
            }
            repository.deleteBook(book.id).onSuccess {
                _toastMessage.value = "Книга удалена с полки."
                refreshLocalStorageStats()
            }.onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось удалить книгу."
            }
        }
    }

    fun toggleVocabularyMastered(entry: VocabularyRecord) {
        viewModelScope.launch {
            repository.toggleVocabularyMastered(entry.id, !entry.mastered).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось обновить статус слова."
            }
        }
    }

    fun deleteVocabularyEntry(entryId: String) {
        viewModelScope.launch {
            repository.deleteVocabularyEntry(entryId).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось удалить слово."
            }
        }
    }

    fun deleteAnnotation(annotationId: String) {
        viewModelScope.launch {
            repository.deleteAnnotation(annotationId).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось удалить цитату."
            }
        }
    }

    fun updateAnnotationNote(annotation: AnnotationRecord, newNote: String, newColor: HighlightColor) {
        viewModelScope.launch {
            val newKind = if (newNote.isNotBlank() && annotation.annotationKind == AnnotationKind.HIGHLIGHT) {
                AnnotationKind.NOTE
            } else {
                annotation.annotationKind
            }
            repository.updateAnnotationNote(annotation.id, newNote, newColor, newKind).onSuccess {
                _toastMessage.value = "Заметка сохранена."
            }.onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось обновить заметку."
            }
        }
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        val next = transform(settingsState.value).copy(userId = uid)
        viewModelScope.launch {
            repository.saveReaderSettings(next).onFailure { err ->
                _toastMessage.value = err.localizedMessage ?: "Не удалось сохранить настройки."
            }
        }
    }
}
