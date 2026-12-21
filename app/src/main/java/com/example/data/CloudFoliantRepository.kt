package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

private const val TAG = "CloudFoliantRepo"

data class LocalStoreSnapshot(
    val books: List<BookRecord>,
    val annotations: List<AnnotationRecord>,
    val vocabulary: List<VocabularyRecord>,
    val settings: ReaderSettings
)

/**
 * Cloud Firestore implementation of [FoliantDataSource], active only when the user voluntarily
 * signs in with Google. All data is isolated under /users/{uid}/... inside the named database.
 */
class CloudFoliantRepository(
    private val db: FirebaseFirestore
) : FoliantDataSource {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Для работы с облаком войдите через Google.")
        }
        return uid
    }

    private fun booksCol(uid: String) =
        db.collection("users").document(uid).collection("books")

    private fun annotationsCol(uid: String) =
        db.collection("users").document(uid).collection("annotations")

    private fun vocabularyCol(uid: String) =
        db.collection("users").document(uid).collection("vocabulary")

    private fun settingsDoc(uid: String) =
        db.collection("users").document(uid).collection("settings").document("reader")

    private fun unwrapAndLog(error: Throwable, uid: String, op: OperationType, path: String) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val root = firestoreError ?: (error as? Exception)
        if (root != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(root, op, path)
        }
    }

    // --- Streams ---

    override fun observeBooks(uid: String): Flow<List<BookRecord>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) return@flow
        val path = "users/$uid/books"
        emitAll(
            booksCol(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents
                        .mapNotNull { docToBook(it) }
                        .sortedByDescending { it.updatedAt ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, uid, OperationType.LIST, path)
                    throw error
                }
        )
    }

    override fun observeAnnotations(uid: String): Flow<List<AnnotationRecord>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) return@flow
        val path = "users/$uid/annotations"
        emitAll(
            annotationsCol(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents
                        .mapNotNull { docToAnnotation(it) }
                        .sortedByDescending { it.createdAt ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, uid, OperationType.LIST, path)
                    throw error
                }
        )
    }

    override fun observeVocabulary(uid: String): Flow<List<VocabularyRecord>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) return@flow
        val path = "users/$uid/vocabulary"
        emitAll(
            vocabularyCol(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents
                        .mapNotNull { docToVocabulary(it) }
                        .sortedByDescending { it.createdAt ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, uid, OperationType.LIST, path)
                    throw error
                }
        )
    }

    override fun observeReaderSettings(uid: String): Flow<ReaderSettings> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) return@flow
        val path = "users/$uid/settings/reader"
        emitAll(
            settingsDoc(uid)
                .snapshots()
                .map { snapshot -> docToSettings(snapshot, uid) ?: ReaderSettings(userId = uid) }
                .catch { error ->
                    unwrapAndLog(error, uid, OperationType.GET, path)
                    throw error
                }
        )
    }

    // --- Books ---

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
            val bookId = generateId("book")
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path

            val payload = mapOf<String, Any?>(
                "userId" to uid,
                "title" to title.trim().ifBlank { "Без названия" }.take(300),
                "author" to author.trim().take(200),
                "format" to format.name,
                "language" to language.trim().ifBlank { "ru" }.take(32),
                "description" to description?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
                "fileChecksum" to fileChecksum.trim().ifBlank { bookId }.take(128),
                "fileSizeBytes" to fileSizeBytes.coerceIn(0L, 2_000_000_000L),
                "localFileName" to localFileName?.trim()?.take(256)?.takeIf { it.isNotEmpty() },
                "totalChapters" to totalChapters.coerceIn(1, 50_000).toLong(),
                "totalUnits" to totalUnits.coerceIn(1, 500_000).toLong(),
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
            require(bookId.isNotBlank()) { "Book ID must not be blank" }
            val docRef = booksCol(uid).document(bookId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "currentChapterIndex" to chapterIndex.coerceIn(0, (totalChapters - 1).coerceAtLeast(0)).toLong(),
                    "currentParagraphIndex" to paragraphIndex.coerceIn(0, 500_000).toLong(),
                    "progressPercent" to progressPercent.coerceIn(0.0, 100.0),
                    "status" to status.name,
                    "lastOpenedAt" to FieldValue.serverTimestamp(),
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
                    "localFileName" to localFileName.trim().take(256),
                    "totalChapters" to totalChapters.coerceIn(1, 50_000).toLong(),
                    "totalUnits" to totalUnits.coerceIn(1, 500_000).toLong(),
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
            val related = annotationsCol(uid).whereEqualTo("bookId", bookId).get().await()
            related.documents.forEach { it.reference.delete().await() }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Annotations ---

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
            val annId = generateId("ann")
            val docRef = annotationsCol(uid).document(annId)
            docPath = docRef.path
            val payload = mapOf<String, Any?>(
                "userId" to uid,
                "bookId" to bookId,
                "bookTitle" to bookTitle.trim().ifBlank { "Книга" }.take(300),
                "bookAuthor" to bookAuthor.trim().take(200),
                "kind" to kind.name,
                "chapterIndex" to chapterIndex.coerceIn(0, 50_000).toLong(),
                "paragraphIndex" to paragraphIndex.coerceIn(0, 500_000).toLong(),
                "chapterTitle" to chapterTitle.trim().take(200),
                "quoteText" to quoteText.trim().ifBlank { "Закладка" }.take(4000),
                "noteText" to noteText?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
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

    // --- Vocabulary ---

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
            val entryId = generateId("voc")
            val docRef = vocabularyCol(uid).document(entryId)
            docPath = docRef.path
            val payload = mapOf<String, Any?>(
                "userId" to uid,
                "word" to word.trim().ifBlank { "Слово" }.take(200),
                "translation" to translation.trim().take(1000),
                "definition" to definition.trim().take(3000),
                "synonyms" to synonyms?.trim()?.take(500)?.takeIf { it.isNotEmpty() },
                "contextSentence" to contextSentence.trim().take(2000),
                "sourceLang" to sourceLang.trim().ifBlank { "Авто" }.take(64),
                "targetLang" to targetLang.trim().ifBlank { "Русский" }.take(64),
                "bookId" to bookId?.trim()?.take(128)?.takeIf { it.isNotEmpty() },
                "bookTitle" to bookTitle?.trim()?.take(300)?.takeIf { it.isNotEmpty() },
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

    // --- Settings ---

    override suspend fun saveReaderSettings(settings: ReaderSettings): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/settings/reader"
        return try {
            val uid = requireUserId()
            val docRef = settingsDoc(uid)
            docPath = docRef.path
            val payload = mapOf<String, Any>(
                "userId" to uid,
                "theme" to settings.readerTheme.name,
                "fontFamily" to settings.readerFont.name,
                "fontSizeSp" to settings.fontSizeSp.coerceIn(10L, 48L),
                "lineHeightMultiplier" to settings.lineHeightMultiplier.coerceIn(1.0, 3.0),
                "horizontalMarginDp" to settings.horizontalMarginDp.coerceIn(0L, 80L),
                "paragraphSpacingDp" to settings.paragraphSpacingDp.coerceIn(0L, 48L),
                "justifyText" to settings.justifyText,
                "pageMode" to settings.readerPageMode.name,
                "ttsSpeed" to settings.ttsSpeed.coerceIn(0.4, 2.5),
                "ttsPitch" to settings.ttsPitch.coerceIn(0.5, 2.0),
                "targetLanguage" to settings.targetLanguage.trim().ifBlank { "Русский" }.take(64),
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

    /**
     * Merges locally stored books, annotations, vocabulary, and reader settings into Firestore
     * without duplicating items already present in the cloud.
     */
    suspend fun syncLocalSnapshotToCloud(snapshot: LocalStoreSnapshot): Result<Int> {
        val basePath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            var uploadedCount = 0

            val existingBooksSnap = booksCol(uid).get().await()
            val existingByChecksum = mutableMapOf<String, String>()
            existingBooksSnap.documents.forEach { doc ->
                val checksum = doc.getString("fileChecksum").orEmpty()
                if (checksum.isNotBlank()) existingByChecksum[checksum] = doc.id
            }

            val localToCloudBookId = mutableMapOf<String, String>()
            for (book in snapshot.books) {
                val checksum = book.fileChecksum.ifBlank { book.id }
                val existingCloudId = existingByChecksum[checksum]
                if (existingCloudId != null) {
                    localToCloudBookId[book.id] = existingCloudId
                } else {
                    val targetId = if (isValidDocId(book.id)) book.id else generateId("book")
                    val payload = mapOf<String, Any?>(
                        "userId" to uid,
                        "title" to book.title.trim().ifBlank { "Без названия" }.take(300),
                        "author" to book.author.trim().take(200),
                        "format" to book.bookFormat.name,
                        "language" to book.language.trim().ifBlank { "ru" }.take(32),
                        "description" to book.description?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
                        "fileChecksum" to checksum.take(128),
                        "fileSizeBytes" to book.fileSizeBytes.coerceIn(0L, 2_000_000_000L),
                        "localFileName" to book.localFileName?.trim()?.take(256)?.takeIf { it.isNotEmpty() },
                        "totalChapters" to book.totalChapters.coerceIn(1L, 50_000L),
                        "totalUnits" to book.totalUnits.coerceIn(1L, 500_000L),
                        "currentChapterIndex" to book.currentChapterIndex.coerceIn(0L, 50_000L),
                        "currentParagraphIndex" to book.currentParagraphIndex.coerceIn(0L, 500_000L),
                        "progressPercent" to book.progressPercent.coerceIn(0.0, 100.0),
                        "status" to book.bookStatus.name,
                        "favorite" to book.favorite,
                        "sampleBook" to book.sampleBook,
                        "lastOpenedAt" to FieldValue.serverTimestamp(),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ).filterValues { it != null }
                    booksCol(uid).document(targetId).set(payload).await()
                    localToCloudBookId[book.id] = targetId
                    existingByChecksum[checksum] = targetId
                    uploadedCount++
                }
            }

            val existingAnnKeys = annotationsCol(uid).get().await().documents.map { doc ->
                "${doc.getString("bookId")}|${doc.getLong("chapterIndex")}|${doc.getLong("paragraphIndex")}|${doc.getString("quoteText")?.take(120)}"
            }.toMutableSet()

            for (ann in snapshot.annotations) {
                val mappedBookId = localToCloudBookId[ann.bookId] ?: ann.bookId
                if (!isValidDocId(mappedBookId)) continue
                val key = "$mappedBookId|${ann.chapterIndex}|${ann.paragraphIndex}|${ann.quoteText.take(120)}"
                if (key in existingAnnKeys) continue
                val targetId = if (isValidDocId(ann.id)) ann.id else generateId("ann")
                val payload = mapOf<String, Any?>(
                    "userId" to uid,
                    "bookId" to mappedBookId,
                    "bookTitle" to ann.bookTitle.trim().ifBlank { "Книга" }.take(300),
                    "bookAuthor" to ann.bookAuthor.trim().take(200),
                    "kind" to ann.annotationKind.name,
                    "chapterIndex" to ann.chapterIndex.coerceIn(0L, 50_000L),
                    "paragraphIndex" to ann.paragraphIndex.coerceIn(0L, 500_000L),
                    "chapterTitle" to ann.chapterTitle.trim().take(200),
                    "quoteText" to ann.quoteText.trim().ifBlank { "Закладка" }.take(4000),
                    "noteText" to ann.noteText?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
                    "colorKey" to ann.highlightColor.name,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                annotationsCol(uid).document(targetId).set(payload).await()
                existingAnnKeys.add(key)
                uploadedCount++
            }

            val existingVocabKeys = vocabularyCol(uid).get().await().documents.map { doc ->
                doc.getString("word").orEmpty().lowercase().trim()
            }.toMutableSet()

            for (entry in snapshot.vocabulary) {
                val key = entry.word.lowercase().trim()
                if (key.isEmpty() || key in existingVocabKeys) continue
                val targetId = if (isValidDocId(entry.id)) entry.id else generateId("voc")
                val mappedBookId = entry.bookId?.let { localToCloudBookId[it] ?: it }
                val payload = mapOf<String, Any?>(
                    "userId" to uid,
                    "word" to entry.word.trim().ifBlank { "Слово" }.take(200),
                    "translation" to entry.translation.trim().take(1000),
                    "definition" to entry.definition.trim().take(3000),
                    "synonyms" to entry.synonyms?.trim()?.take(500)?.takeIf { it.isNotEmpty() },
                    "contextSentence" to entry.contextSentence.trim().take(2000),
                    "sourceLang" to entry.sourceLang.trim().ifBlank { "Авто" }.take(64),
                    "targetLang" to entry.targetLang.trim().ifBlank { "Русский" }.take(64),
                    "bookId" to mappedBookId?.take(128)?.takeIf { it.isNotEmpty() },
                    "bookTitle" to entry.bookTitle?.trim()?.take(300)?.takeIf { it.isNotEmpty() },
                    "mastered" to entry.mastered,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                vocabularyCol(uid).document(targetId).set(payload).await()
                existingVocabKeys.add(key)
                uploadedCount++
            }

            val cloudSettings = settingsDoc(uid).get().await()
            if (!cloudSettings.exists()) {
                saveReaderSettings(snapshot.settings).getOrThrow()
            }

            Log.d(TAG, "Local -> Cloud merge finished; uploaded=$uploadedCount")
            Result.success(uploadedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, basePath)
            Result.failure(e)
        }
    }

    // --- Safe Mappers ---

    private fun docToBook(doc: DocumentSnapshot): BookRecord? {
        val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return BookRecord(
            id = doc.id,
            userId = data["userId"] as? String ?: "",
            title = data["title"] as? String ?: "Без названия",
            author = data["author"] as? String ?: "",
            format = BookFormat.fromRaw(data["format"] as? String ?: "").name,
            language = data["language"] as? String ?: "ru",
            description = data["description"] as? String,
            fileChecksum = data["fileChecksum"] as? String ?: doc.id,
            fileSizeBytes = (data["fileSizeBytes"] as? Number)?.toLong() ?: 0L,
            localFileName = data["localFileName"] as? String,
            totalChapters = ((data["totalChapters"] as? Number)?.toLong() ?: 1L).coerceAtLeast(1L),
            totalUnits = ((data["totalUnits"] as? Number)?.toLong() ?: 1L).coerceAtLeast(1L),
            currentChapterIndex = (data["currentChapterIndex"] as? Number)?.toLong() ?: 0L,
            currentParagraphIndex = (data["currentParagraphIndex"] as? Number)?.toLong() ?: 0L,
            progressPercent = (data["progressPercent"] as? Number)?.toDouble() ?: 0.0,
            status = BookStatus.fromRaw(data["status"] as? String ?: "").name,
            favorite = data["favorite"] as? Boolean ?: false,
            sampleBook = data["sampleBook"] as? Boolean ?: false,
            lastOpenedAt = (data["lastOpenedAt"] as? Timestamp)?.toDate()?.time,
            createdAt = (data["createdAt"] as? Timestamp)?.toDate()?.time,
            updatedAt = (data["updatedAt"] as? Timestamp)?.toDate()?.time
        )
    }

    private fun docToAnnotation(doc: DocumentSnapshot): AnnotationRecord? {
        val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return AnnotationRecord(
            id = doc.id,
            userId = data["userId"] as? String ?: "",
            bookId = data["bookId"] as? String ?: "",
            bookTitle = data["bookTitle"] as? String ?: "",
            bookAuthor = data["bookAuthor"] as? String ?: "",
            kind = AnnotationKind.fromRaw(data["kind"] as? String ?: "").name,
            chapterIndex = (data["chapterIndex"] as? Number)?.toLong() ?: 0L,
            paragraphIndex = (data["paragraphIndex"] as? Number)?.toLong() ?: 0L,
            chapterTitle = data["chapterTitle"] as? String ?: "",
            quoteText = data["quoteText"] as? String ?: "",
            noteText = data["noteText"] as? String,
            colorKey = HighlightColor.fromRaw(data["colorKey"] as? String ?: "").name,
            createdAt = (data["createdAt"] as? Timestamp)?.toDate()?.time,
            updatedAt = (data["updatedAt"] as? Timestamp)?.toDate()?.time
        )
    }

    private fun docToVocabulary(doc: DocumentSnapshot): VocabularyRecord? {
        val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return VocabularyRecord(
            id = doc.id,
            userId = data["userId"] as? String ?: "",
            word = data["word"] as? String ?: "",
            translation = data["translation"] as? String ?: "",
            definition = data["definition"] as? String ?: "",
            synonyms = data["synonyms"] as? String,
            contextSentence = data["contextSentence"] as? String ?: "",
            sourceLang = data["sourceLang"] as? String ?: "Авто",
            targetLang = data["targetLang"] as? String ?: "Русский",
            bookId = data["bookId"] as? String,
            bookTitle = data["bookTitle"] as? String,
            mastered = data["mastered"] as? Boolean ?: false,
            createdAt = (data["createdAt"] as? Timestamp)?.toDate()?.time,
            updatedAt = (data["updatedAt"] as? Timestamp)?.toDate()?.time
        )
    }

    private fun docToSettings(doc: DocumentSnapshot, uid: String): ReaderSettings? {
        if (!doc.exists()) return null
        val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return ReaderSettings(
            userId = data["userId"] as? String ?: uid,
            theme = ReaderTheme.fromRaw(data["theme"] as? String ?: "").name,
            fontFamily = ReaderFont.fromRaw(data["fontFamily"] as? String ?: "").name,
            fontSizeSp = (data["fontSizeSp"] as? Number)?.toLong() ?: 18L,
            lineHeightMultiplier = (data["lineHeightMultiplier"] as? Number)?.toDouble() ?: 1.58,
            horizontalMarginDp = (data["horizontalMarginDp"] as? Number)?.toLong() ?: 22L,
            paragraphSpacingDp = (data["paragraphSpacingDp"] as? Number)?.toLong() ?: 12L,
            justifyText = data["justifyText"] as? Boolean ?: true,
            pageMode = PageMode.fromRaw(data["pageMode"] as? String ?: "").name,
            ttsSpeed = (data["ttsSpeed"] as? Number)?.toDouble() ?: 1.0,
            ttsPitch = (data["ttsPitch"] as? Number)?.toDouble() ?: 1.0,
            targetLanguage = data["targetLanguage"] as? String ?: "Русский",
            updatedAt = (data["updatedAt"] as? Timestamp)?.toDate()?.time
        )
    }

    private fun isValidDocId(id: String): Boolean =
        id.length in 1..128 && id.matches(Regex("^[a-zA-Z0-9_\\-]+$"))

    private fun generateId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}"
}
