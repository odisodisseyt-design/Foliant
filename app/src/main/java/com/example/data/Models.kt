package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class BookFormat(val label: String) {
    EPUB("EPUB"),
    FB2("FB2"),
    TXT("TXT"),
    MD("MD"),
    PDF("PDF");

    companion object {
        fun fromRaw(raw: String): BookFormat =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TXT
    }
}

enum class BookStatus(val label: String) {
    UNREAD("Новая"),
    READING("Читаю"),
    FINISHED("Прочитано");

    companion object {
        fun fromRaw(raw: String): BookStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UNREAD
    }
}

enum class AnnotationKind(val label: String) {
    BOOKMARK("Закладка"),
    HIGHLIGHT("Выделение"),
    NOTE("Заметка");

    companion object {
        fun fromRaw(raw: String): AnnotationKind =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: HIGHLIGHT
    }
}

enum class HighlightColor(val label: String) {
    AMBER("Янтарь"),
    SAGE("Шалфей"),
    ROSE("Роза"),
    SKY("Небо");

    companion object {
        fun fromRaw(raw: String): HighlightColor =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AMBER
    }
}

enum class ReaderTheme(val label: String) {
    PAPER("Бумага"),
    SEPIA("Сепия"),
    NIGHT("Ночь"),
    OLED("OLED");

    companion object {
        fun fromRaw(raw: String): ReaderTheme =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PAPER
    }
}

enum class ReaderFont(val label: String) {
    LITERATA("Literata"),
    LORA("Lora"),
    MERRIWEATHER("Merriweather"),
    INTER("Inter");

    companion object {
        fun fromRaw(raw: String): ReaderFont =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LITERATA
    }
}

enum class PageMode(val label: String) {
    PAGED("Постранично"),
    SCROLL("Лента");

    companion object {
        fun fromRaw(raw: String): PageMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PAGED
    }
}

@Keep
@IgnoreExtraProperties
data class BookRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val author: String = "",
    val format: String = BookFormat.TXT.name,
    val language: String = "ru",
    val description: String? = null,
    val fileChecksum: String = "",
    val fileSizeBytes: Long = 0L,
    val localFileName: String? = null,
    val totalChapters: Long = 1L,
    val totalUnits: Long = 1L,
    val currentChapterIndex: Long = 0L,
    val currentParagraphIndex: Long = 0L,
    val progressPercent: Double = 0.0,
    val status: String = BookStatus.UNREAD.name,
    val favorite: Boolean = false,
    val sampleBook: Boolean = false,
    @ServerTimestamp val lastOpenedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val bookFormat: BookFormat get() = BookFormat.fromRaw(format)
    val bookStatus: BookStatus get() = BookStatus.fromRaw(status)
}

@Keep
@IgnoreExtraProperties
data class AnnotationRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val bookId: String = "",
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val kind: String = AnnotationKind.HIGHLIGHT.name,
    val chapterIndex: Long = 0L,
    val paragraphIndex: Long = 0L,
    val chapterTitle: String = "",
    val quoteText: String = "",
    val noteText: String? = null,
    val colorKey: String = HighlightColor.AMBER.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val annotationKind: AnnotationKind get() = AnnotationKind.fromRaw(kind)
    val highlightColor: HighlightColor get() = HighlightColor.fromRaw(colorKey)
}

@Keep
@IgnoreExtraProperties
data class VocabularyRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val word: String = "",
    val translation: String = "",
    val definition: String = "",
    val synonyms: String? = null,
    val contextSentence: String = "",
    val sourceLang: String = "Авто",
    val targetLang: String = "Русский",
    val bookId: String? = null,
    val bookTitle: String? = null,
    val mastered: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ReaderSettings(
    val userId: String = "",
    val theme: String = ReaderTheme.PAPER.name,
    val fontFamily: String = ReaderFont.LITERATA.name,
    val fontSizeSp: Long = 18L,
    val lineHeightMultiplier: Double = 1.58,
    val horizontalMarginDp: Long = 22L,
    val paragraphSpacingDp: Long = 12L,
    val justifyText: Boolean = true,
    val pageMode: String = PageMode.PAGED.name,
    val ttsSpeed: Double = 1.0,
    val ttsPitch: Double = 1.0,
    val targetLanguage: String = "Русский",
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val readerTheme: ReaderTheme get() = ReaderTheme.fromRaw(theme)
    val readerFont: ReaderFont get() = ReaderFont.fromRaw(fontFamily)
    val readerPageMode: PageMode get() = PageMode.fromRaw(pageMode)
}

// --- Local parsed book representation ---

enum class BlockKind {
    PARAGRAPH,
    HEADING,
    SUBHEADING,
    QUOTE,
    EPIGRAPH,
    POEM,
    CODE
}

data class TextBlock(
    val index: Int,
    val text: String,
    val kind: BlockKind = BlockKind.PARAGRAPH
)

data class BookChapter(
    val index: Int,
    val title: String,
    val blocks: List<TextBlock>
)

data class ParsedBook(
    val title: String,
    val author: String,
    val description: String?,
    val language: String,
    val format: BookFormat,
    val chapters: List<BookChapter>,
    val coverBytes: ByteArray? = null,
    val isPdf: Boolean = false,
    val pdfPageCount: Int = 0
) {
    val totalUnits: Int
        get() = if (isPdf) pdfPageCount.coerceAtLeast(1)
        else chapters.sumOf { it.blocks.size }.coerceAtLeast(1)

    val totalChaptersCount: Int
        get() = if (isPdf) pdfPageCount.coerceAtLeast(1)
        else chapters.size.coerceAtLeast(1)
}

data class ZipBookCandidate(
    val entryName: String,
    val displayName: String,
    val format: BookFormat,
    val sizeBytes: Long
)

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val isStreaming: Boolean = false
)
