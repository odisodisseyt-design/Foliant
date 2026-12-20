package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.BookFormat
import com.example.data.ParsedBook
import com.example.data.ZipBookCandidate
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

class BookStorage(context: Context) {

    private val appContext = context.applicationContext
    private val booksDir: File = File(appContext.filesDir, "foliant_books").apply { mkdirs() }
    private val coversDir: File = File(appContext.filesDir, "foliant_covers").apply { mkdirs() }
    private val tempDir: File = File(appContext.cacheDir, "foliant_tmp").apply { mkdirs() }

    data class StoredBookFile(
        val file: File,
        val fileName: String,
        val format: BookFormat,
        val checksum: String,
        val sizeBytes: Long,
        val parsed: ParsedBook
    )

    sealed interface ImportUriResult {
        data class Imported(val stored: StoredBookFile) : ImportUriResult
        data class NeedsZipSelection(
            val tempZipFile: File,
            val candidates: List<ZipBookCandidate>
        ) : ImportUriResult
    }

    fun getBookFile(localFileName: String?): File? {
        if (localFileName.isNullOrBlank()) return null
        val f = File(booksDir, localFileName)
        return f.takeIf { it.exists() && it.isFile }
    }

    fun getCoverFile(bookId: String): File? {
        val f = File(coversDir, "$bookId.img")
        return f.takeIf { it.exists() && it.isFile }
    }

    fun saveCover(bookId: String, bytes: ByteArray?) {
        if (bytes == null || bytes.isEmpty()) return
        runCatching {
            File(coversDir, "$bookId.img").writeBytes(bytes)
        }
    }

    fun deleteLocalBook(localFileName: String?, bookId: String) {
        if (!localFileName.isNullOrBlank()) {
            runCatching { File(booksDir, localFileName).delete() }
        }
        runCatching { File(coversDir, "$bookId.img").delete() }
    }

    fun resolveDisplayName(uri: Uri): String {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "book.txt"
    }

    fun importFromUri(uri: Uri): ImportUriResult {
        val displayName = resolveDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val tempFile = File(tempDir, "import_${UUID.randomUUID()}.$ext")
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Не удалось прочитать выбранный файл.")

        return if (ext == "zip") {
            val candidates = inspectZip(tempFile)
            when {
                candidates.isEmpty() -> {
                    tempFile.delete()
                    throw IllegalArgumentException("В архиве не найдено книг (поддерживаются EPUB, FB2, TXT, MD, PDF).")
                }
                candidates.size == 1 -> {
                    val stored = extractZipCandidate(tempFile, candidates.first())
                    tempFile.delete()
                    ImportUriResult.Imported(stored)
                }
                else -> {
                    ImportUriResult.NeedsZipSelection(tempFile, candidates)
                }
            }
        } else {
            val format = detectFormat(ext, displayName, tempFile)
            val stored = persistAndParse(tempFile, format, displayName)
            tempFile.delete()
            ImportUriResult.Imported(stored)
        }
    }

    fun inspectZip(zipFile: File): List<ZipBookCandidate> {
        val supported = setOf("epub", "fb2", "txt", "md", "markdown", "pdf")
        return ZipFile(zipFile).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory }
                .mapNotNull { entry ->
                    val name = entry.name.substringAfterLast('/')
                    if (name.startsWith("._") || name.startsWith("__MACOSX")) return@mapNotNull null
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext !in supported) return@mapNotNull null
                    val fmt = when (ext) {
                        "epub" -> BookFormat.EPUB
                        "fb2" -> BookFormat.FB2
                        "md", "markdown" -> BookFormat.MD
                        "pdf" -> BookFormat.PDF
                        else -> BookFormat.TXT
                    }
                    ZipBookCandidate(
                        entryName = entry.name,
                        displayName = name,
                        format = fmt,
                        sizeBytes = entry.size.coerceAtLeast(0L)
                    )
                }
                .toList()
        }
    }

    fun extractZipCandidate(zipFile: File, candidate: ZipBookCandidate): StoredBookFile {
        val tempOut = File(tempDir, "zip_${UUID.randomUUID()}.${candidate.format.name.lowercase()}")
        ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry(candidate.entryName)
                ?: throw IllegalStateException("Файл не найден внутри архива: ${candidate.displayName}")
            zip.getInputStream(entry).use { input ->
                FileOutputStream(tempOut).use { output -> input.copyTo(output) }
            }
        }
        val stored = persistAndParse(tempOut, candidate.format, candidate.displayName)
        tempOut.delete()
        return stored
    }

    fun createWelcomeGuideFile(): StoredBookFile {
        val mdBytes = BookParsers.createWelcomeGuideMarkdown().toByteArray(Charsets.UTF_8)
        val tempFile = File(tempDir, "welcome_guide_${UUID.randomUUID()}.md")
        tempFile.writeBytes(mdBytes)
        val stored = persistAndParse(tempFile, BookFormat.MD, "Добро пожаловать в Фолиант.md")
        tempFile.delete()
        return stored
    }

    private fun detectFormat(ext: String, displayName: String, file: File): BookFormat {
        return when {
            ext == "epub" -> BookFormat.EPUB
            ext == "fb2" || displayName.lowercase().endsWith(".fb2") -> BookFormat.FB2
            ext == "md" || ext == "markdown" -> BookFormat.MD
            ext == "pdf" -> BookFormat.PDF
            ext == "txt" -> BookFormat.TXT
            else -> {
                // Magic bytes check for PDF / ZIP(EPUB)
                val header = ByteArray(8)
                val read = file.inputStream().use { it.read(header) }
                if (read >= 4 && String(header, 0, 4, Charsets.ISO_8859_1) == "%PDF") BookFormat.PDF
                else if (read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) BookFormat.EPUB
                else BookFormat.TXT
            }
        }
    }

    private fun persistAndParse(source: File, format: BookFormat, displayName: String): StoredBookFile {
        val checksum = sha256Prefix(source)
        val targetName = "foliant_${checksum.take(12)}_${UUID.randomUUID().toString().take(6)}.${format.name.lowercase()}"
        val dest = File(booksDir, targetName)
        source.copyTo(dest, overwrite = true)
        val parsed = BookParsers.parseFile(dest, format, displayName)
        return StoredBookFile(
            file = dest,
            fileName = targetName,
            format = format,
            checksum = checksum,
            sizeBytes = dest.length(),
            parsed = parsed
        )
    }

    private fun sha256Prefix(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (total < 1_048_576) { // hash first 1 MB for speed
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
                total += n
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun calculateLocalSizeBytes(): Long {
        val books = booksDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val covers = coversDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return books + covers
    }

    fun clearTempCache() {
        runCatching { tempDir.deleteRecursively(); tempDir.mkdirs() }
    }
}
