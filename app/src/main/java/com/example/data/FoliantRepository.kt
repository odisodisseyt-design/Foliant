package com.example.data

import android.content.Context
import com.example.R
import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class FoliantRepository(private val db: FirebaseFirestore) : FoliantDataSource {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("Требуется вход через Google аккаунт для доступа к облаку.")

    private fun generateDocId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}"

    private fun booksCol(uid: String) =
        db.collection("users").document(uid).collection("books")

    private fun annotationsCol(uid: String) =
        db.collection("users").document(uid).collection("annotations")

    private fun vocabularyCol(uid: String) =
        db.collection("users").document(uid).collection("vocabulary")

    private fun readerSettingsDoc(uid: String) =
        db.collection("users").document(uid).collection("settings").document("reader")

    // --- Real-time streams ---

    override fun observeBooks(uid: String): Flow<List<BookRecord>> = flow {
        if (uid.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/books"
        emitAll(
            booksCol(uid)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        BookRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override fun observeAnnotations(uid: String): Flow<List<AnnotationRecord>> = flow {
        if (uid.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/annotations"
        emitAll(
            annotationsCol(uid)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        AnnotationRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override fun observeVocabulary(uid: String): Flow<List<VocabularyRecord>> = flow {
        if (uid.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/vocabulary"
        emitAll(
            vocabularyCol(uid)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VocabularyRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override fun observeReaderSettings(uid: String): Flow<ReaderSettings> = flow {
        if (uid.isBlank()) {
            emit(ReaderSettings())
            return@flow
        }
        val path = "users/$uid/settings/reader"
        emitAll(
            readerSettingsDoc(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObject(
                        ReaderSettings::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ) ?: ReaderSettings(userId = uid)
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    // --- Book mutations ---

    override suspend fun createBook(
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
        sampleBook: Boolean
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/books"
        return try {
            val uid = requireUserId()
            val bookId = generateDocId("book")
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path

            val safeTitle = title.trim().ifBlank { "Без названия" }.take(300)
            val safeAuthor = author.trim().take(200)
            val safeChapters = totalChapters.coerceIn(1, 50000).toLong()
            val safeUnits = totalUnits.coerceIn(1, 500000).toLong()
            val safeChecksum = fileChecksum.trim().ifBlank { bookId }.take(128)
            val safeDesc = description?.trim()?.take(2000)?.takeIf { it.isNotEmpty() }
            val safeLocal = localFileName?.trim()?.take(256)?.takeIf { it.isNotEmpty() }

            val payload = linkedMapOf<String, Any?>(
                "userId" to uid,
                "title" to safeTitle,
                "author" to safeAuthor,
                "format" to format.name,
                "language" to language.trim().ifBlank { "ru" }.take(32),
                "description" to safeDesc,
                "fileChecksum" to safeChecksum,
                "fileSizeBytes" to fileSizeBytes.coerceAtLeast(0L),
                "localFileName" to safeLocal,
                "totalChapters" to safeChapters,
                "totalUnits" to safeUnits,
                "currentChapterIndex" to 0L,
                "currentParagraphIndex" to 0L,
                "progressPercent" to 0.0,
                "status" to BookStatus.UNREAD.name,
                "favorite" to false,
                "sampleBook" to sampleBook,
                "lastOpenedAt" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(bookId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        totalChapters: Int,
        progressPercent: Double,
        status: BookStatus
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/books/$bookId"
        return try {
            val uid = requireUserId()
            require(bookId.isNotBlank())
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path
            val safeChapter = chapterIndex.coerceIn(0, (totalChapters - 1).coerceAtLeast(0)).toLong()
            val payload = mapOf<String, Any>(
                "currentChapterIndex" to safeChapter,
                "currentParagraphIndex" to paragraphIndex.coerceIn(0, 500000).toLong(),
                "progressPercent" to progressPercent.coerceIn(0.0, 100.0),
                "status" to status.name,
                "lastOpenedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun toggleBookFavorite(bookId: String, favorite: Boolean): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/books/$bookId"
        return try {
            val uid = requireUserId()
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "favorite" to favorite,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun updateBookLocalFile(
        bookId: String,
        localFileName: String,
        totalChapters: Int,
        totalUnits: Int
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/books/$bookId"
        return try {
            val uid = requireUserId()
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "localFileName" to localFileName.take(256),
                    "totalChapters" to totalChapters.coerceIn(1, 50000).toLong(),
                    "totalUnits" to totalUnits.coerceIn(1, 500000).toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deleteBook(bookId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/books/$bookId"
        return try {
            val uid = requireUserId()
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Annotation mutations ---

    override suspend fun addAnnotation(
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
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/annotations"
        return try {
            val uid = requireUserId()
            val annId = generateDocId("ann")
            val docRef = annotationsCol(uid).document(annId)
            docPath = docRef.path

            val safeQuote = quoteText.trim().ifBlank { "Закладка" }.take(4000)
            val safeNote = noteText?.trim()?.take(2000)?.takeIf { it.isNotEmpty() }

            val payload = linkedMapOf<String, Any?>(
                "userId" to uid,
                "bookId" to bookId,
                "bookTitle" to bookTitle.trim().ifBlank { "Книга" }.take(300),
                "bookAuthor" to bookAuthor.trim().take(200),
                "kind" to kind.name,
                "chapterIndex" to chapterIndex.coerceIn(0, 50000).toLong(),
                "paragraphIndex" to paragraphIndex.coerceIn(0, 500000).toLong(),
                "chapterTitle" to chapterTitle.trim().take(200),
                "quoteText" to safeQuote,
                "noteText" to safeNote,
                "colorKey" to color.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(annId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun updateAnnotationNote(
        annotationId: String,
        noteText: String,
        color: HighlightColor,
        kind: AnnotationKind
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/annotations/$annotationId"
        return try {
            val uid = requireUserId()
            val docRef = annotationsCol(uid).document(annotationId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "noteText" to noteText.trim().take(2000),
                    "colorKey" to color.name,
                    "kind" to kind.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deleteAnnotation(annotationId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/annotations/$annotationId"
        return try {
            val uid = requireUserId()
            val docRef = annotationsCol(uid).document(annotationId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Vocabulary mutations ---

    override suspend fun addVocabularyEntry(
        word: String,
        translation: String,
        definition: String,
        synonyms: String?,
        contextSentence: String,
        sourceLang: String,
        targetLang: String,
        bookId: String?,
        bookTitle: String?
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/vocabulary"
        return try {
            val uid = requireUserId()
            val entryId = generateDocId("voc")
            val docRef = vocabularyCol(uid).document(entryId)
            docPath = docRef.path

            val safeWord = word.trim().ifBlank { "Слово" }.take(200)
            val safeSynonyms = synonyms?.trim()?.take(500)?.takeIf { it.isNotEmpty() }
            val safeBookId = bookId?.trim()?.take(128)?.takeIf { it.isNotEmpty() }
            val safeBookTitle = bookTitle?.trim()?.take(300)?.takeIf { it.isNotEmpty() }

            val payload = linkedMapOf<String, Any?>(
                "userId" to uid,
                "word" to safeWord,
                "translation" to translation.trim().take(1000),
                "definition" to definition.trim().take(3000),
                "synonyms" to safeSynonyms,
                "contextSentence" to contextSentence.trim().take(2000),
                "sourceLang" to sourceLang.trim().ifBlank { "Авто" }.take(64),
                "targetLang" to targetLang.trim().ifBlank { "Русский" }.take(64),
                "bookId" to safeBookId,
                "bookTitle" to safeBookTitle,
                "mastered" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(entryId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun toggleVocabularyMastered(entryId: String, mastered: Boolean): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/vocabulary/$entryId"
        return try {
            val uid = requireUserId()
            val docRef = vocabularyCol(uid).document(entryId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "mastered" to mastered,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deleteVocabularyEntry(entryId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/vocabulary/$entryId"
        return try {
            val uid = requireUserId()
            val docRef = vocabularyCol(uid).document(entryId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Reader settings ---

    override suspend fun saveReaderSettings(settings: ReaderSettings): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/settings/reader"
        return try {
            val uid = requireUserId()
            val docRef = readerSettingsDoc(uid)
            docPath = docRef.path

            val payload = mapOf<String, Any>(
                "userId" to uid,
                "theme" to settings.readerTheme.name,
                "fontFamily" to settings.readerFont.name,
                "fontSizeSp" to settings.fontSizeSp.coerceIn(13L, 30L),
                "lineHeightMultiplier" to settings.lineHeightMultiplier.coerceIn(1.2, 2.2),
                "horizontalMarginDp" to settings.horizontalMarginDp.coerceIn(8L, 48L),
                "paragraphSpacingDp" to settings.paragraphSpacingDp.coerceIn(4L, 32L),
                "justifyText" to settings.justifyText,
                "pageMode" to settings.readerPageMode.name,
                "ttsSpeed" to settings.ttsSpeed.coerceIn(0.5, 2.5),
                "ttsPitch" to settings.ttsPitch.coerceIn(0.7, 1.5),
                "targetLanguage" to settings.targetLanguage.trim().ifBlank { "Русский" }.take(40),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }
}
