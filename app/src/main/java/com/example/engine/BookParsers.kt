package com.example.engine

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Xml
import com.example.data.BlockKind
import com.example.data.BookChapter
import com.example.data.BookFormat
import com.example.data.ParsedBook
import com.example.data.TextBlock
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

object BookParsers {

    fun parseFile(file: File, format: BookFormat, fallbackTitle: String): ParsedBook {
        return when (format) {
            BookFormat.EPUB -> parseEpub(file, fallbackTitle)
            BookFormat.FB2 -> parseFb2(file.readBytes(), fallbackTitle)
            BookFormat.TXT -> parseTxt(file.readBytes(), fallbackTitle)
            BookFormat.MD -> parseMarkdown(file.readBytes(), fallbackTitle)
            BookFormat.PDF -> parsePdfMeta(file, fallbackTitle)
        }
    }

    fun decodeTextSmart(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // Check BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // Strict UTF-8 check
        try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            // Fall back to Windows-1251 for classic Russian TXT/FB2 books
        }
        return runCatching {
            String(bytes, Charset.forName("windows-1251"))
        }.getOrElse {
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun detectLanguage(sample: String): String {
        val cyrillicCount = sample.take(2000).count { it in '\u0400'..'\u04FF' }
        val latinCount = sample.take(2000).count { it in 'a'..'z' || it in 'A'..'Z' }
        return if (cyrillicCount >= latinCount / 2 && cyrillicCount > 10) "ru" else if (latinCount > 10) "en" else "ru"
    }

    // --- PDF ---

    private fun parsePdfMeta(file: File, fallbackTitle: String): ParsedBook {
        var pageCount = 1
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                pageCount = renderer.pageCount.coerceAtLeast(1)
            }
        }
        val chapters = (0 until pageCount).map { idx ->
            BookChapter(
                index = idx,
                title = "Страница ${idx + 1}",
                blocks = listOf(TextBlock(0, "PDF страница ${idx + 1}", BlockKind.PARAGRAPH))
            )
        }
        return ParsedBook(
            title = fallbackTitle.removeSuffix(".pdf").ifBlank { "PDF документ" },
            author = "PDF документ",
            description = "$pageCount стр. с поддержкой масштабирования и цветовых тем.",
            language = "ru",
            format = BookFormat.PDF,
            chapters = chapters,
            isPdf = true,
            pdfPageCount = pageCount
        )
    }

    // --- TXT ---

    private fun parseTxt(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val raw = decodeTextSmart(bytes)
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val title = fallbackTitle.substringBeforeLast('.').ifBlank { "Текстовая книга" }
        val chapterHeadingRegex = Regex(
            """^\s*(глава|часть|раздел|книга|chapter|part|section)\s+([0-9ivxlcdm]+|[а-яa-z]+).*$""",
            setOf(RegexOption.IGNORE_CASE)
        )

        val rawParagraphs = raw.split(Regex("\n\\s*\n"))
            .flatMap { chunk ->
                val trimmed = chunk.trim()
                if (trimmed.isEmpty()) emptyList()
                else if (trimmed.length > 2200) {
                    trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
                } else {
                    listOf(trimmed.replace(Regex("\n+"), " ").trim())
                }
            }
            .filter { it.isNotBlank() }

        val chapters = mutableListOf<BookChapter>()
        var currentTitle = title
        var currentBlocks = mutableListOf<TextBlock>()

        fun flushChapter() {
            if (currentBlocks.isNotEmpty()) {
                chapters.add(
                    BookChapter(
                        index = chapters.size,
                        title = currentTitle,
                        blocks = currentBlocks.mapIndexed { i, b -> b.copy(index = i) }
                    )
                )
                currentBlocks = mutableListOf()
            }
        }

        for (para in rawParagraphs) {
            if (para.length <= 100 && chapterHeadingRegex.matches(para)) {
                flushChapter()
                currentTitle = para
                currentBlocks.add(TextBlock(currentBlocks.size, para, BlockKind.HEADING))
            } else {
                currentBlocks.add(TextBlock(currentBlocks.size, para, BlockKind.PARAGRAPH))
                // Also split ultra-long TXT books into comfortable readable chapters (~65 paragraphs)
                if (currentBlocks.size >= 65 && chapters.size < 200) {
                    flushChapter()
                    currentTitle = "Раздел ${chapters.size + 1}"
                }
            }
        }
        flushChapter()

        if (chapters.isEmpty()) {
            chapters.add(
                BookChapter(0, title, listOf(TextBlock(0, "Файл пуст.", BlockKind.PARAGRAPH)))
            )
        }

        return ParsedBook(
            title = title,
            author = "Локальный файл",
            description = null,
            language = detectLanguage(raw),
            format = BookFormat.TXT,
            chapters = chapters
        )
    }

    // --- Markdown ---

    private fun parseMarkdown(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val raw = decodeTextSmart(bytes)
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val lines = raw.lines()
        val chapters = mutableListOf<BookChapter>()
        var detectedTitle: String? = null
        var currentTitle = fallbackTitle.substringBeforeLast('.').ifBlank { "Заметка" }
        var currentBlocks = mutableListOf<TextBlock>()
        var inCodeBlock = false
        val codeBuffer = StringBuilder()
        val paraBuffer = StringBuilder()

        fun flushPara() {
            val txt = paraBuffer.toString().trim()
            paraBuffer.clear()
            if (txt.isNotEmpty()) {
                currentBlocks.add(TextBlock(currentBlocks.size, stripInlineMd(txt), BlockKind.PARAGRAPH))
            }
        }

        fun flushChapter() {
            flushPara()
            if (currentBlocks.isNotEmpty()) {
                chapters.add(
                    BookChapter(
                        index = chapters.size,
                        title = currentTitle,
                        blocks = currentBlocks.mapIndexed { i, b -> b.copy(index = i) }
                    )
                )
                currentBlocks = mutableListOf()
            }
        }

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                flushPara()
                if (inCodeBlock) {
                    if (codeBuffer.isNotBlank()) {
                        currentBlocks.add(TextBlock(currentBlocks.size, codeBuffer.toString().trimEnd(), BlockKind.CODE))
                    }
                    codeBuffer.clear()
                    inCodeBlock = false
                } else {
                    inCodeBlock = true
                }
                continue
            }
            if (inCodeBlock) {
                codeBuffer.appendLine(line)
                continue
            }
            when {
                trimmed.isEmpty() -> flushPara()
                trimmed.startsWith("# ") -> {
                    val h = stripInlineMd(trimmed.removePrefix("# ").trim())
                    if (detectedTitle == null) detectedTitle = h
                    if (currentBlocks.isNotEmpty()) flushChapter()
                    currentTitle = h
                    currentBlocks.add(TextBlock(currentBlocks.size, h, BlockKind.HEADING))
                }
                trimmed.startsWith("## ") -> {
                    flushPara()
                    val h = stripInlineMd(trimmed.removePrefix("## ").trim())
                    if (currentBlocks.size > 15) {
                        flushChapter()
                        currentTitle = h
                    }
                    currentBlocks.add(TextBlock(currentBlocks.size, h, BlockKind.SUBHEADING))
                }
                trimmed.startsWith("### ") -> {
                    flushPara()
                    val h = stripInlineMd(trimmed.removePrefix("### ").trim())
                    currentBlocks.add(TextBlock(currentBlocks.size, h, BlockKind.SUBHEADING))
                }
                trimmed.startsWith("> ") -> {
                    flushPara()
                    currentBlocks.add(TextBlock(currentBlocks.size, stripInlineMd(trimmed.removePrefix("> ").trim()), BlockKind.QUOTE))
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    flushPara()
                    currentBlocks.add(TextBlock(currentBlocks.size, "• " + stripInlineMd(trimmed.substring(2).trim()), BlockKind.PARAGRAPH))
                }
                else -> {
                    if (paraBuffer.isNotEmpty()) paraBuffer.append(' ')
                    paraBuffer.append(trimmed)
                }
            }
        }
        if (inCodeBlock && codeBuffer.isNotBlank()) {
            currentBlocks.add(TextBlock(currentBlocks.size, codeBuffer.toString().trimEnd(), BlockKind.CODE))
        }
        flushChapter()

        val finalTitle = detectedTitle ?: fallbackTitle.substringBeforeLast('.').ifBlank { "Markdown" }
        if (chapters.isEmpty()) {
            chapters.add(BookChapter(0, finalTitle, listOf(TextBlock(0, "Документ пуст.", BlockKind.PARAGRAPH))))
        }
        return ParsedBook(
            title = finalTitle,
            author = "Markdown",
            description = null,
            language = detectLanguage(raw),
            format = BookFormat.MD,
            chapters = chapters
        )
    }

    private fun stripInlineMd(input: String): String =
        input
            .replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1")
            .replace(Regex("""\*\*([^*]+)\*\*"""), "$1")
            .replace(Regex("""__([^_]+)__"""), "$1")
            .replace(Regex("""\*([^*]+)\*"""), "$1")
            .replace(Regex("""`([^`]+)`"""), "$1")

    // --- FB2 (Russian literary standard) ---

    private fun parseFb2(bytes: ByteArray, fallbackTitle: String): ParsedBook {
        val encoding = detectXmlEncoding(bytes)
        val decoded = runCatching { String(bytes, Charset.forName(encoding)) }
            .getOrElse { decodeTextSmart(bytes) }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(decoded.toByteArray(Charsets.UTF_8)), "UTF-8")

        var title = ""
        val authors = mutableListOf<String>()
        var firstName = ""
        var lastName = ""
        var description = StringBuilder()
        var lang = "ru"
        var coverId: String? = null
        var coverBytes: ByteArray? = null

        var inTitleInfo = false
        var inAuthor = false
        var inAnnotation = false
        var inBody = false
        var bodyCount = 0
        var inNotesBody = false
        var inEpigraph = false
        var inPoem = false
        var inCite = false
        var inTitle = false
        var inSubtitle = false
        var inBinary = false
        var currentBinaryId: String? = null
        val binaryBuffer = StringBuilder()

        val textBuffer = StringBuilder()
        val chapters = mutableListOf<BookChapter>()
        var currentChapterTitle = ""
        var currentBlocks = mutableListOf<TextBlock>()

        fun flushChapter() {
            if (currentBlocks.isNotEmpty()) {
                val safeTitle = currentChapterTitle.trim().ifBlank { "Глава ${chapters.size + 1}" }
                chapters.add(
                    BookChapter(
                        index = chapters.size,
                        title = safeTitle,
                        blocks = currentBlocks.mapIndexed { idx, b -> b.copy(index = idx) }
                    )
                )
                currentBlocks = mutableListOf()
                currentChapterTitle = ""
            }
        }

        val tagStack = ArrayDeque<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase().substringAfter(':')
                    tagStack.addLast(name)
                    when (name) {
                        "title-info" -> inTitleInfo = true
                        "author" -> if (inTitleInfo) {
                            inAuthor = true; firstName = ""; lastName = ""
                        }
                        "annotation" -> if (inTitleInfo) inAnnotation = true
                        "body" -> {
                            bodyCount++
                            val bodyName = parser.getAttributeValue(null, "name").orEmpty().lowercase()
                            inNotesBody = bodyName == "notes" || bodyName == "comments"
                            inBody = !inNotesBody && bodyCount <= 2
                        }
                        "epigraph" -> inEpigraph = true
                        "poem" -> inPoem = true
                        "cite" -> inCite = true
                        "title" -> if (inBody) {
                            inTitle = true
                            textBuffer.clear()
                        }
                        "subtitle" -> if (inBody) {
                            inSubtitle = true
                            textBuffer.clear()
                        }
                        "p", "v" -> {
                            if (inBody || inAnnotation) textBuffer.clear()
                        }
                        "book-title" -> if (inTitleInfo) textBuffer.clear()
                        "first-name", "last-name", "lang" -> if (inTitleInfo) textBuffer.clear()
                        "image" -> if (inTitleInfo && coverId == null) {
                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i).lowercase()
                                if (attrName.endsWith("href")) {
                                    coverId = parser.getAttributeValue(i)?.removePrefix("#")
                                }
                            }
                        }
                        "binary" -> {
                            val id = parser.getAttributeValue(null, "id")
                            if (id != null && (coverId == null || id == coverId)) {
                                inBinary = true
                                currentBinaryId = id
                                binaryBuffer.clear()
                            }
                        }
                        "section" -> if (inBody && currentBlocks.size > 0 && currentBlocks.none { it.kind != BlockKind.HEADING }) {
                            // keep heading attached
                        } else if (inBody && currentBlocks.isNotEmpty()) {
                            flushChapter()
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text
                    if (!t.isNullOrEmpty()) {
                        if (inBinary) binaryBuffer.append(t)
                        else textBuffer.append(t)
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.lowercase().substringAfter(':')
                    if (tagStack.isNotEmpty()) tagStack.removeLast()
                    when (name) {
                        "book-title" -> if (inTitleInfo && title.isBlank()) {
                            title = textBuffer.toString().trim()
                        }
                        "first-name" -> if (inAuthor) firstName = textBuffer.toString().trim()
                        "last-name" -> if (inAuthor) lastName = textBuffer.toString().trim()
                        "author" -> if (inAuthor) {
                            val full = "$firstName $lastName".trim()
                            if (full.isNotEmpty()) authors.add(full)
                            inAuthor = false
                        }
                        "lang" -> if (inTitleInfo) {
                            val l = textBuffer.toString().trim()
                            if (l.isNotEmpty()) lang = l
                        }
                        "annotation" -> inAnnotation = false
                        "title-info" -> inTitleInfo = false
                        "p", "v" -> {
                            val content = textBuffer.toString().replace(Regex("\\s+"), " ").trim()
                            textBuffer.clear()
                            if (content.isNotEmpty()) {
                                if (inAnnotation) {
                                    if (description.isNotEmpty()) description.append('\n')
                                    description.append(content)
                                } else if (inBody && !inNotesBody) {
                                    when {
                                        inTitle -> {
                                            if (currentChapterTitle.isEmpty()) currentChapterTitle = content
                                            else currentChapterTitle += " — $content"
                                            currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.HEADING))
                                        }
                                        inSubtitle -> currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.SUBHEADING))
                                        inEpigraph -> currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.EPIGRAPH))
                                        inPoem -> currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.POEM))
                                        inCite -> currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.QUOTE))
                                        else -> currentBlocks.add(TextBlock(currentBlocks.size, content, BlockKind.PARAGRAPH))
                                    }
                                }
                            }
                        }
                        "title" -> inTitle = false
                        "subtitle" -> inSubtitle = false
                        "epigraph" -> inEpigraph = false
                        "poem" -> inPoem = false
                        "cite" -> inCite = false
                        "section" -> if (inBody && !inNotesBody) flushChapter()
                        "body" -> {
                            if (inBody) flushChapter()
                            inBody = false
                            inNotesBody = false
                        }
                        "binary" -> {
                            if (inBinary && currentBinaryId != null && (coverId == null || currentBinaryId == coverId)) {
                                runCatching {
                                    val cleanB64 = binaryBuffer.toString().replace(Regex("\\s+"), "")
                                    val decodedBytes = Base64.decode(cleanB64, Base64.DEFAULT)
                                    if (decodedBytes.size > 512 && decodedBytes.size < 4_000_000) {
                                        if (currentBinaryId == coverId || coverBytes == null) {
                                            coverBytes = decodedBytes
                                        }
                                    }
                                }
                            }
                            inBinary = false
                            currentBinaryId = null
                            binaryBuffer.clear()
                        }
                    }
                }
            }
            event = try {
                parser.next()
            } catch (_: Exception) {
                break
            }
        }
        flushChapter()

        val finalTitle = title.ifBlank { fallbackTitle.substringBeforeLast('.').ifBlank { "Книга FB2" } }
        val finalAuthor = authors.joinToString(", ").ifBlank { "Неизвестный автор" }
        if (chapters.isEmpty()) {
            chapters.add(
                BookChapter(0, finalTitle, listOf(TextBlock(0, "Не удалось извлечь текст из FB2.", BlockKind.PARAGRAPH)))
            )
        }
        return ParsedBook(
            title = finalTitle,
            author = finalAuthor,
            description = description.toString().trim().ifBlank { null },
            language = lang.ifBlank { "ru" },
            format = BookFormat.FB2,
            chapters = chapters,
            coverBytes = coverBytes
        )
    }

    private fun detectXmlEncoding(bytes: ByteArray): String {
        val header = String(bytes.take(256).toByteArray(), Charsets.ISO_8859_1)
        val match = Regex("""encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(header)
        return match?.groupValues?.getOrNull(1)?.ifBlank { "UTF-8" } ?: "UTF-8"
    }

    // --- EPUB ---

    private fun parseEpub(file: File, fallbackTitle: String): ParsedBook {
        ZipFile(file).use { zip ->
            val containerEntry = zip.getEntry("META-INF/container.xml")
            val opfPath = if (containerEntry != null) {
                val containerXml = zip.getInputStream(containerEntry).use { String(it.readBytes(), Charsets.UTF_8) }
                Regex("""full-path\s*=\s*["']([^"']+)["']""").find(containerXml)?.groupValues?.getOrNull(1)
            } else {
                zip.entries().asSequence().firstOrNull { it.name.endsWith(".opf", ignoreCase = true) }?.name
            }

            val opfDir = opfPath?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""
            var title = ""
            val authors = mutableListOf<String>()
            var description = ""
            var language = "ru"
            val manifest = mutableMapOf<String, String>() // id -> href
            val spineIds = mutableListOf<String>()
            var coverHref: String? = null
            var coverMetaId: String? = null

            if (opfPath != null) {
                val opfEntry = zip.getEntry(opfPath)
                if (opfEntry != null) {
                    val opfXml = zip.getInputStream(opfEntry).use { it.readBytes() }
                    val parser = Xml.newPullParser()
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                    parser.setInput(ByteArrayInputStream(opfXml), "UTF-8")
                    val buf = StringBuilder()
                    var currentTag = ""
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> {
                                currentTag = parser.name.lowercase().substringAfter(':')
                                buf.clear()
                                when (currentTag) {
                                    "meta" -> {
                                        if (parser.getAttributeValue(null, "name").equals("cover", ignoreCase = true)) {
                                            coverMetaId = parser.getAttributeValue(null, "content")
                                        }
                                    }
                                    "item" -> {
                                        val id = parser.getAttributeValue(null, "id").orEmpty()
                                        val href = parser.getAttributeValue(null, "href").orEmpty()
                                        val props = parser.getAttributeValue(null, "properties").orEmpty()
                                        if (id.isNotEmpty() && href.isNotEmpty()) {
                                            manifest[id] = href
                                            if (props.contains("cover-image", ignoreCase = true)) {
                                                coverHref = href
                                            }
                                        }
                                    }
                                    "itemref" -> {
                                        val idRef = parser.getAttributeValue(null, "idref").orEmpty()
                                        if (idRef.isNotEmpty()) spineIds.add(idRef)
                                    }
                                }
                            }
                            XmlPullParser.TEXT -> buf.append(parser.text.orEmpty())
                            XmlPullParser.END_TAG -> {
                                val tag = parser.name.lowercase().substringAfter(':')
                                val value = buf.toString().trim()
                                when (tag) {
                                    "title" -> if (title.isBlank() && value.isNotEmpty()) title = value
                                    "creator" -> if (value.isNotEmpty()) authors.add(value)
                                    "description" -> if (description.isBlank() && value.isNotEmpty()) description = stripHtmlTags(value)
                                    "language" -> if (value.isNotEmpty()) language = value
                                }
                                buf.clear()
                            }
                        }
                        event = try { parser.next() } catch (_: Exception) { break }
                    }
                }
            }

            if (coverHref == null && coverMetaId != null) {
                coverHref = manifest[coverMetaId]
            }
            val coverBytes = coverHref?.let { href ->
                val fullCoverPath = resolveZipPath(opfDir, href)
                zip.getEntry(fullCoverPath)?.let { entry ->
                    zip.getInputStream(entry).use { it.readBytes() }
                        .takeIf { it.size in 512..4_000_000 }
                }
            }

            val htmlPaths = if (spineIds.isNotEmpty()) {
                spineIds.mapNotNull { manifest[it] }.map { resolveZipPath(opfDir, it) }
            } else {
                zip.entries().asSequence()
                    .map { it.name }
                    .filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
                    .sorted()
                    .toList()
            }

            val chapters = mutableListOf<BookChapter>()
            for (path in htmlPaths) {
                val entry = zip.getEntry(path) ?: continue
                val html = zip.getInputStream(entry).use { decodeTextSmart(it.readBytes()) }
                val parsed = parseXhtmlChapter(html, chapters.size)
                if (parsed != null && parsed.blocks.isNotEmpty()) {
                    chapters.add(parsed)
                }
            }

            val finalTitle = title.ifBlank { fallbackTitle.substringBeforeLast('.').ifBlank { "Книга EPUB" } }
            val finalAuthor = authors.joinToString(", ").ifBlank { "Неизвестный автор" }
            if (chapters.isEmpty()) {
                chapters.add(BookChapter(0, finalTitle, listOf(TextBlock(0, "Не удалось извлечь главы из EPUB.", BlockKind.PARAGRAPH))))
            }
            return ParsedBook(
                title = finalTitle,
                author = finalAuthor,
                description = description.ifBlank { null },
                language = language.ifBlank { detectLanguage(chapters.first().blocks.joinToString(" ") { it.text }) },
                format = BookFormat.EPUB,
                chapters = chapters,
                coverBytes = coverBytes
            )
        }
    }

    private fun resolveZipPath(baseDir: String, href: String): String {
        val cleanHref = href.substringBefore('#').substringBefore('?')
        val combined = "$baseDir$cleanHref"
        val parts = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        return parts.joinToString("/")
    }

    private fun parseXhtmlChapter(html: String, chapterIndex: Int): BookChapter? {
        val bodyContent = Regex("""<body[^>]*>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1) ?: html
        val cleaned = bodyContent
            .replace(Regex("""<script[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("""<style[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")

        val blocks = mutableListOf<TextBlock>()
        var chapterTitle = ""
        val blockRegex = Regex(
            """<(h1|h2|h3|p|blockquote|li|div)[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (match in blockRegex.findAll(cleaned)) {
            val tag = match.groupValues[1].lowercase()
            val inner = match.groupValues[2]
            if (tag == "div" && inner.contains("<p", ignoreCase = true)) continue
            val text = stripHtmlTags(inner).replace(Regex("\\s+"), " ").trim()
            if (text.isBlank()) continue
            val kind = when (tag) {
                "h1" -> {
                    if (chapterTitle.isBlank()) chapterTitle = text
                    BlockKind.HEADING
                }
                "h2", "h3" -> {
                    if (chapterTitle.isBlank()) chapterTitle = text
                    BlockKind.SUBHEADING
                }
                "blockquote" -> BlockKind.QUOTE
                else -> BlockKind.PARAGRAPH
            }
            blocks.add(TextBlock(blocks.size, text, kind))
        }
        if (blocks.isEmpty()) {
            val fallback = stripHtmlTags(cleaned).replace(Regex("\\s+"), " ").trim()
            if (fallback.length > 5) {
                blocks.add(TextBlock(0, fallback, BlockKind.PARAGRAPH))
            }
        }
        if (blocks.isEmpty()) return null
        val fallbackHeading = chapterTitle.ifBlank {
            Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.getOrNull(1)?.let { stripHtmlTags(it).trim() }.orEmpty()
        }.ifBlank { "Глава ${chapterIndex + 1}" }
        return BookChapter(index = chapterIndex, title = fallbackHeading, blocks = blocks)
    }

    private fun stripHtmlTags(input: String): String =
        input
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), "")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&hellip;", "…")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace(Regex("""&#(\d+);""")) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }

    // --- Built-in interactive welcome guide ---

    fun createWelcomeGuideMarkdown(): String = """
        # Добро пожаловать в Фолиант

        > «Чтение — это беседа с самыми умными людьми прошлых веков.»

        «Фолиант» создан для спокойного, глубокого и по-настоящему удобного чтения на Android. Это короткое руководство сразу открывается в читалке, чтобы вы могли попробовать каждую функцию ещё до загрузки своих книг.

        ## Попробуйте темы и типографику

        Нажмите в центр экрана, чтобы открыть верхнюю и нижнюю панели, а затем нажмите **Aa**. Переключайтесь между уютной светлой **Бумагой**, тёплой **Сепией**, мягкой **Ночью** и чистым **OLED** для чтения в темноте. Подберите любимый книжный шрифт — **Literata**, **Lora**, **Merriweather** или **Inter** — настройте размер, межстрочный интервал и поля.

        ## Словарь, перевод и цитаты

        Нажмите на любой абзац или слово прямо здесь. Попробуйте выделить английское слово **serendipity** или редкий термин **палимпсест** — ИИ мгновенно покажет контекстный перевод, значение и синонимы, а вы сможете сохранить слово в личный словарь или выделить цитату маркером.

        ## ИИ-помощник без спойлеров

        Нажмите на иконку искр в верхней панели. Вы можете попросить ИИ кратко пересказать текущую главу, разобрать сложный термин или задать собственный вопрос прямо по тексту книги.

        ## Озвучка вслух (TTS)

        В нижней панели нажмите **Озвучка**, чтобы продолжить чтение вслух. Активный абзац мягко подсвечивается и автоматически прокручивается. Доступны скорости от 0.5× до 2.5×, выбор голоса и таймер сна.

        ## Импорт любых книг и архивов

        Вернитесь на **Полку** и нажмите **«+»**, чтобы добавить свои книги в форматах **EPUB**, **FB2**, **TXT**, **Markdown**, **PDF** или **ZIP** (включая `.fb2.zip`). Все книги, закладки, выделения, словарь и прогресс чтения хранятся локально на вашем устройстве, а для работы ИИ-помощника и словаря укажите ваш Gemini API ключ в **Профиле**.
    """.trimIndent()
}
