package com.example.data

import kotlinx.coroutines.flow.Flow

/**
 * Single data-access contract used by the ViewModels.
 *
 * Implemented by [FoliantRepository] (Firebase Firestore, used when google-services.json is
 * present) and by [LocalFoliantRepository] (on-device JSON storage, used when the app is
 * built without Firebase configuration so it still launches and works offline).
 */
interface FoliantDataSource {

    fun observeBooks(uid: String): Flow<List<BookRecord>>

    fun observeAnnotations(uid: String): Flow<List<AnnotationRecord>>

    fun observeVocabulary(uid: String): Flow<List<VocabularyRecord>>

    fun observeReaderSettings(uid: String): Flow<ReaderSettings>

    suspend fun createBook(
        title: String,
        author: String,
        format: BookFormat,
        language: String,
        description: String?,
        fileChecksum: String,
        fileSizeBytes: Long,
        localFileName: String?,
        totalChapters: Int,
        totalUnits: Int,
        sampleBook: Boolean = false
    ): Result<String>

    suspend fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        totalChapters: Int,
        progressPercent: Double,
        status: BookStatus
    ): Result<Unit>

    suspend fun toggleBookFavorite(bookId: String, favorite: Boolean): Result<Unit>

    suspend fun updateBookLocalFile(
        bookId: String,
        localFileName: String,
        totalChapters: Int,
        totalUnits: Int
    ): Result<Unit>

    suspend fun deleteBook(bookId: String): Result<Unit>

    suspend fun addAnnotation(
        bookId: String,
        bookTitle: String,
        bookAuthor: String,
        kind: AnnotationKind,
        chapterIndex: Int,
        paragraphIndex: Int,
        chapterTitle: String,
        quoteText: String,
        noteText: String?,
        color: HighlightColor
    ): Result<String>

    suspend fun updateAnnotationNote(
        annotationId: String,
        noteText: String,
        color: HighlightColor,
        kind: AnnotationKind
    ): Result<Unit>

    suspend fun deleteAnnotation(annotationId: String): Result<Unit>

    suspend fun addVocabularyEntry(
        word: String,
        translation: String,
        definition: String,
        synonyms: String?,
        contextSentence: String,
        sourceLang: String,
        targetLang: String,
        bookId: String?,
        bookTitle: String?
    ): Result<String>

    suspend fun toggleVocabularyMastered(entryId: String, mastered: Boolean): Result<Unit>

    suspend fun deleteVocabularyEntry(entryId: String): Result<Unit>

    suspend fun saveReaderSettings(settings: ReaderSettings): Result<Unit>
}
