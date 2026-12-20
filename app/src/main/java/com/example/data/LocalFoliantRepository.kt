package com.example.data

import android.content.Context
import android.util.Log
import com.google.firebase.Timestamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.UUID

private const val TAG = "LocalFoliantRepo"
private const val STORE_FILE_NAME = "foliant_local_store.json"
const val LOCAL_USER_ID = "local-user"

/**
 * On-device replacement for [FoliantRepository] used when the build has no Firebase
 * configuration (google-services.json). Keeps books metadata, annotations, vocabulary and
 * reader settings in a JSON file inside the app's private storage so the app launches and is
 * fully usable offline; cloud sync / Google Sign-In / AI stay unavailable.
 */
class LocalFoliantRepository(context: Context) : FoliantDataSource {

    private val storeFile = File(context.applicationContext.filesDir, STORE_FILE_NAME)
    private val mutex = Mutex()

    private val _books = MutableStateFlow<List<BookRecord>>(emptyList())
    private val _annotations = MutableStateFlow<List<AnnotationRecord>>(emptyList())
    private val _vocabulary = MutableStateFlow<List<VocabularyRecord>>(emptyList())
    private val _settings = MutableStateFlow(ReaderSettings(userId = LOCAL_USER_ID))

    init {
        loadFromDisk()
    }

    // --- Streams ---

    override fun observeBooks(uid: String): Flow<List<BookRecord>> =
        _books.map { list ->
            list.sortedByDescending { it.updatedAt?.seconds ?: 0L }
        }

    override fun observeAnnotations(uid: String): Flow<List<AnnotationRecord>> =
        _annotations.map { list ->
            list.sortedByDescending { it.createdAt?.seconds ?: 0L }
        }

    override fun observeVocabulary(uid: String): Flow<List<VocabularyRecord>> =
        _vocabulary.map { list ->
            list.sortedByDescending { it.createdAt?.seconds ?: 0L }
        }

    override fun observeReaderSettings(uid: String): Flow<ReaderSettings> = _settings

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
    ): Result<String> = mutate {
        val bookId = generateId("book")
        val now = nowTimestamp()
        val record = BookRecord(
            id = bookId,
            userId = LOCAL_USER_ID,
            title = title.trim().ifBlank { "Без названия" }.take(300),
            author = author.trim().take(200),
            format = format.name,
            language = language.trim().ifBlank { "ru" }.take(32),
            description = description?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
            fileChecksum = fileChecksum.trim().ifBlank { bookId }.take(128),
            fileSizeBytes = fileSizeBytes.coerceAtLeast(0L),
            localFileName = localFileName?.trim()?.take(256)?.takeIf { it.isNotEmpty() },
            totalChapters = totalChapters.coerceIn(1, 50000).toLong(),
            totalUnits = totalUnits.coerceIn(1, 500000).toLong(),
            currentChapterIndex = 0L,
            currentParagraphIndex = 0L,
            progressPercent = 0.0,
            status = BookStatus.UNREAD.name,
            favorite = false,
            sampleBook = sampleBook,
            lastOpenedAt = now,
            createdAt = now,
            updatedAt = now
        )
        _books.value = _books.value + record
        persistLocked()
        bookId
    }

    override suspend fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        totalChapters: Int,
        progressPercent: Double,
        status: BookStatus
    ): Result<Unit> = mutate {
        val now = nowTimestamp()
        _books.value = _books.value.map { book ->
            if (book.id != bookId) book else book.copy(
                currentChapterIndex = chapterIndex.coerceIn(0, (totalChapters - 1).coerceAtLeast(0)).toLong(),
                currentParagraphIndex = paragraphIndex.coerceIn(0, 500000).toLong(),
                progressPercent = progressPercent.coerceIn(0.0, 100.0),
                status = status.name,
                lastOpenedAt = now,
                updatedAt = now
            )
        }
        persistLocked()
    }

    override suspend fun toggleBookFavorite(bookId: String, favorite: Boolean): Result<Unit> = mutate {
        val now = nowTimestamp()
        _books.value = _books.value.map { book ->
            if (book.id != bookId) book else book.copy(favorite = favorite, updatedAt = now)
        }
        persistLocked()
    }

    override suspend fun updateBookLocalFile(
        bookId: String,
        localFileName: String,
        totalChapters: Int,
        totalUnits: Int
    ): Result<Unit> = mutate {
        val now = nowTimestamp()
        _books.value = _books.value.map { book ->
            if (book.id != bookId) book else book.copy(
                localFileName = localFileName.take(256),
                totalChapters = totalChapters.coerceIn(1, 50000).toLong(),
                totalUnits = totalUnits.coerceIn(1, 500000).toLong(),
                updatedAt = now
            )
        }
        persistLocked()
    }

    override suspend fun deleteBook(bookId: String): Result<Unit> = mutate {
        _books.value = _books.value.filterNot { it.id == bookId }
        _annotations.value = _annotations.value.filterNot { it.bookId == bookId }
        persistLocked()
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
    ): Result<String> = mutate {
        val annId = generateId("ann")
        val now = nowTimestamp()
        val record = AnnotationRecord(
            id = annId,
            userId = LOCAL_USER_ID,
            bookId = bookId,
            bookTitle = bookTitle.trim().ifBlank { "Книга" }.take(300),
            bookAuthor = bookAuthor.trim().take(200),
            kind = kind.name,
            chapterIndex = chapterIndex.coerceIn(0, 50000).toLong(),
            paragraphIndex = paragraphIndex.coerceIn(0, 500000).toLong(),
            chapterTitle = chapterTitle.trim().take(200),
            quoteText = quoteText.trim().ifBlank { "Закладка" }.take(4000),
            noteText = noteText?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
            colorKey = color.name,
            createdAt = now,
            updatedAt = now
        )
        _annotations.value = _annotations.value + record
        persistLocked()
        annId
    }

    override suspend fun updateAnnotationNote(
        annotationId: String,
        noteText: String,
        color: HighlightColor,
        kind: AnnotationKind
    ): Result<Unit> = mutate {
        val now = nowTimestamp()
        _annotations.value = _annotations.value.map { ann ->
            if (ann.id != annotationId) ann else ann.copy(
                noteText = noteText.trim().take(2000),
                colorKey = color.name,
                kind = kind.name,
                updatedAt = now
            )
        }
        persistLocked()
    }

    override suspend fun deleteAnnotation(annotationId: String): Result<Unit> = mutate {
        _annotations.value = _annotations.value.filterNot { it.id == annotationId }
        persistLocked()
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
    ): Result<String> = mutate {
        val entryId = generateId("voc")
        val now = nowTimestamp()
        val record = VocabularyRecord(
            id = entryId,
            userId = LOCAL_USER_ID,
            word = word.trim().ifBlank { "Слово" }.take(200),
            translation = translation.trim().take(1000),
            definition = definition.trim().take(3000),
            synonyms = synonyms?.trim()?.take(500)?.takeIf { it.isNotEmpty() },
            contextSentence = contextSentence.trim().take(2000),
            sourceLang = sourceLang.trim().ifBlank { "Авто" }.take(64),
            targetLang = targetLang.trim().ifBlank { "Русский" }.take(64),
            bookId = bookId?.trim()?.take(128)?.takeIf { it.isNotEmpty() },
            bookTitle = bookTitle?.trim()?.take(300)?.takeIf { it.isNotEmpty() },
            mastered = false,
            createdAt = now,
            updatedAt = now
        )
        _vocabulary.value = _vocabulary.value + record
        persistLocked()
        entryId
    }

    override suspend fun toggleVocabularyMastered(entryId: String, mastered: Boolean): Result<Unit> = mutate {
        val now = nowTimestamp()
        _vocabulary.value = _vocabulary.value.map { entry ->
            if (entry.id != entryId) entry else entry.copy(mastered = mastered, updatedAt = now)
        }
        persistLocked()
    }

    override suspend fun deleteVocabularyEntry(entryId: String): Result<Unit> = mutate {
        _vocabulary.value = _vocabulary.value.filterNot { it.id == entryId }
        persistLocked()
    }

    // --- Reader settings ---

    override suspend fun saveReaderSettings(settings: ReaderSettings): Result<Unit> = mutate {
        _settings.value = settings.copy(
            userId = LOCAL_USER_ID,
            fontSizeSp = settings.fontSizeSp.coerceIn(13L, 30L),
            lineHeightMultiplier = settings.lineHeightMultiplier.coerceIn(1.2, 2.2),
            horizontalMarginDp = settings.horizontalMarginDp.coerceIn(8L, 48L),
            paragraphSpacingDp = settings.paragraphSpacingDp.coerceIn(4L, 32L),
            ttsSpeed = settings.ttsSpeed.coerceIn(0.5, 2.5),
            ttsPitch = settings.ttsPitch.coerceIn(0.7, 1.5),
            targetLanguage = settings.targetLanguage.trim().ifBlank { "Русский" }.take(40),
            updatedAt = nowTimestamp()
        )
        persistLocked()
    }

    // --- Internals ---

    private suspend fun <T> mutate(block: () -> T): Result<T> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                Result.success(block())
            } catch (e: Exception) {
                Log.e(TAG, "Local store operation failed", e)
                Result.failure(e)
            }
        }
    }

    private fun generateId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}"

    private fun nowTimestamp(): Timestamp = Timestamp(Date())

    private fun persistLocked() {
        try {
            val root = JSONObject()
            root.put("version", 1)
            root.put("books", JSONArray().apply { _books.value.forEach { put(bookToJson(it)) } })
            root.put("annotations", JSONArray().apply { _annotations.value.forEach { put(annotationToJson(it)) } })
            root.put("vocabulary", JSONArray().apply { _vocabulary.value.forEach { put(vocabularyToJson(it)) } })
            root.put("settings", settingsToJson(_settings.value))

            val tmp = File(storeFile.parentFile, "$STORE_FILE_NAME.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (storeFile.exists()) storeFile.delete()
            if (!tmp.renameTo(storeFile)) {
                storeFile.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist local store", e)
        }
    }

    private fun loadFromDisk() {
        try {
            if (!storeFile.exists()) return
            val root = JSONObject(storeFile.readText(Charsets.UTF_8))
            _books.value = root.optJSONArray("books")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { bookFromJson(it) } }
            }.orEmpty()
            _annotations.value = root.optJSONArray("annotations")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { annotationFromJson(it) } }
            }.orEmpty()
            _vocabulary.value = root.optJSONArray("vocabulary")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { vocabularyFromJson(it) } }
            }.orEmpty()
            root.optJSONObject("settings")?.let { _settings.value = settingsFromJson(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read local store, starting empty", e)
        }
    }

    private fun JSONObject.putTimestamp(key: String, value: Timestamp?): JSONObject {
        if (value != null) put(key, value.toDate().time) else put(key, JSONObject.NULL)
        return this
    }

    private fun JSONObject.optTimestamp(key: String): Timestamp? {
        if (!has(key) || isNull(key)) return null
        val millis = optLong(key, 0L)
        return if (millis > 0L) Timestamp(Date(millis)) else null
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").takeIf { it.isNotEmpty() }
    }

    private fun bookToJson(b: BookRecord) = JSONObject().apply {
        put("id", b.id)
        put("userId", b.userId)
        put("title", b.title)
        put("author", b.author)
        put("format", b.format)
        put("language", b.language)
        put("description", b.description ?: JSONObject.NULL)
        put("fileChecksum", b.fileChecksum)
        put("fileSizeBytes", b.fileSizeBytes)
        put("localFileName", b.localFileName ?: JSONObject.NULL)
        put("totalChapters", b.totalChapters)
        put("totalUnits", b.totalUnits)
        put("currentChapterIndex", b.currentChapterIndex)
        put("currentParagraphIndex", b.currentParagraphIndex)
        put("progressPercent", b.progressPercent)
        put("status", b.status)
        put("favorite", b.favorite)
        put("sampleBook", b.sampleBook)
        putTimestamp("lastOpenedAt", b.lastOpenedAt)
        putTimestamp("createdAt", b.createdAt)
        putTimestamp("updatedAt", b.updatedAt)
    }

    private fun bookFromJson(o: JSONObject) = BookRecord(
        id = o.optString("id"),
        userId = o.optString("userId", LOCAL_USER_ID),
        title = o.optString("title"),
        author = o.optString("author"),
        format = o.optString("format", BookFormat.TXT.name),
        language = o.optString("language", "ru"),
        description = o.optNullableString("description"),
        fileChecksum = o.optString("fileChecksum"),
        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
        localFileName = o.optNullableString("localFileName"),
        totalChapters = o.optLong("totalChapters", 1L),
        totalUnits = o.optLong("totalUnits", 1L),
        currentChapterIndex = o.optLong("currentChapterIndex", 0L),
        currentParagraphIndex = o.optLong("currentParagraphIndex", 0L),
        progressPercent = o.optDouble("progressPercent", 0.0),
        status = o.optString("status", BookStatus.UNREAD.name),
        favorite = o.optBoolean("favorite", false),
        sampleBook = o.optBoolean("sampleBook", false),
        lastOpenedAt = o.optTimestamp("lastOpenedAt"),
        createdAt = o.optTimestamp("createdAt"),
        updatedAt = o.optTimestamp("updatedAt")
    )

    private fun annotationToJson(a: AnnotationRecord) = JSONObject().apply {
        put("id", a.id)
        put("userId", a.userId)
        put("bookId", a.bookId)
        put("bookTitle", a.bookTitle)
        put("bookAuthor", a.bookAuthor)
        put("kind", a.kind)
        put("chapterIndex", a.chapterIndex)
        put("paragraphIndex", a.paragraphIndex)
        put("chapterTitle", a.chapterTitle)
        put("quoteText", a.quoteText)
        put("noteText", a.noteText ?: JSONObject.NULL)
        put("colorKey", a.colorKey)
        putTimestamp("createdAt", a.createdAt)
        putTimestamp("updatedAt", a.updatedAt)
    }

    private fun annotationFromJson(o: JSONObject) = AnnotationRecord(
        id = o.optString("id"),
        userId = o.optString("userId", LOCAL_USER_ID),
        bookId = o.optString("bookId"),
        bookTitle = o.optString("bookTitle"),
        bookAuthor = o.optString("bookAuthor"),
        kind = o.optString("kind", AnnotationKind.HIGHLIGHT.name),
        chapterIndex = o.optLong("chapterIndex", 0L),
        paragraphIndex = o.optLong("paragraphIndex", 0L),
        chapterTitle = o.optString("chapterTitle"),
        quoteText = o.optString("quoteText"),
        noteText = o.optNullableString("noteText"),
        colorKey = o.optString("colorKey", HighlightColor.AMBER.name),
        createdAt = o.optTimestamp("createdAt"),
        updatedAt = o.optTimestamp("updatedAt")
    )

    private fun vocabularyToJson(v: VocabularyRecord) = JSONObject().apply {
        put("id", v.id)
        put("userId", v.userId)
        put("word", v.word)
        put("translation", v.translation)
        put("definition", v.definition)
        put("synonyms", v.synonyms ?: JSONObject.NULL)
        put("contextSentence", v.contextSentence)
        put("sourceLang", v.sourceLang)
        put("targetLang", v.targetLang)
        put("bookId", v.bookId ?: JSONObject.NULL)
        put("bookTitle", v.bookTitle ?: JSONObject.NULL)
        put("mastered", v.mastered)
        putTimestamp("createdAt", v.createdAt)
        putTimestamp("updatedAt", v.updatedAt)
    }

    private fun vocabularyFromJson(o: JSONObject) = VocabularyRecord(
        id = o.optString("id"),
        userId = o.optString("userId", LOCAL_USER_ID),
        word = o.optString("word"),
        translation = o.optString("translation"),
        definition = o.optString("definition"),
        synonyms = o.optNullableString("synonyms"),
        contextSentence = o.optString("contextSentence"),
        sourceLang = o.optString("sourceLang", "Авто"),
        targetLang = o.optString("targetLang", "Русский"),
        bookId = o.optNullableString("bookId"),
        bookTitle = o.optNullableString("bookTitle"),
        mastered = o.optBoolean("mastered", false),
        createdAt = o.optTimestamp("createdAt"),
        updatedAt = o.optTimestamp("updatedAt")
    )

    private fun settingsToJson(s: ReaderSettings) = JSONObject().apply {
        put("userId", s.userId)
        put("theme", s.theme)
        put("fontFamily", s.fontFamily)
        put("fontSizeSp", s.fontSizeSp)
        put("lineHeightMultiplier", s.lineHeightMultiplier)
        put("horizontalMarginDp", s.horizontalMarginDp)
        put("paragraphSpacingDp", s.paragraphSpacingDp)
        put("justifyText", s.justifyText)
        put("pageMode", s.pageMode)
        put("ttsSpeed", s.ttsSpeed)
        put("ttsPitch", s.ttsPitch)
        put("targetLanguage", s.targetLanguage)
        putTimestamp("updatedAt", s.updatedAt)
    }

    private fun settingsFromJson(o: JSONObject) = ReaderSettings(
        userId = o.optString("userId", LOCAL_USER_ID),
        theme = o.optString("theme", ReaderTheme.PAPER.name),
        fontFamily = o.optString("fontFamily", ReaderFont.LITERATA.name),
        fontSizeSp = o.optLong("fontSizeSp", 18L),
        lineHeightMultiplier = o.optDouble("lineHeightMultiplier", 1.58),
        horizontalMarginDp = o.optLong("horizontalMarginDp", 22L),
        paragraphSpacingDp = o.optLong("paragraphSpacingDp", 12L),
        justifyText = o.optBoolean("justifyText", true),
        pageMode = o.optString("pageMode", PageMode.PAGED.name),
        ttsSpeed = o.optDouble("ttsSpeed", 1.0),
        ttsPitch = o.optDouble("ttsPitch", 1.0),
        targetLanguage = o.optString("targetLanguage", "Русский"),
        updatedAt = o.optTimestamp("updatedAt")
    )
}
