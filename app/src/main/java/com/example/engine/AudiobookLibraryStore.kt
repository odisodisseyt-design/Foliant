package com.example.engine

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.AudioContainer
import com.example.data.BookVoiceCast
import com.example.data.ChapterCastScript
import com.example.data.ChapterVoiceSegment
import com.example.data.VoiceRoleProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private const val TAG = "AudiobookLibraryStore"
private const val AUDIOBOOKS_DIR = "audiobooks"

data class SavedChapterAudioManifest(
    val bookId: String,
    val chapterIndex: Int,
    val title: String,
    val fileName: String,
    val extension: String,
    val sizeBytes: Long,
    val isMultiVoice: Boolean,
    val providerName: String,
    val modelName: String,
    val segmentCount: Int,
    val createdAt: Long
)

/**
 * Persistent on-device audiobook library stored under filesDir/audiobooks/<bookId>/.
 * Each finished chapter is saved as a single playable and shareable WAV/MP3 file
 * alongside a compact JSON manifest and the book's editable voice cast map (cast.json).
 */
class AudiobookLibraryStore(context: Context) {

    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, AUDIOBOOKS_DIR).apply { mkdirs() }

    private fun safeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(100)

    fun bookDir(bookId: String): File = File(rootDir, safeId(bookId)).apply { mkdirs() }

    private fun chapterBaseName(chapterIndex: Int): String =
        String.format(Locale.ROOT, "ch_%03d", chapterIndex + 1)

    fun chapterManifestFile(bookId: String, chapterIndex: Int): File =
        File(bookDir(bookId), "${chapterBaseName(chapterIndex)}.json")

    fun chapterSegmentsDir(bookId: String, chapterIndex: Int): File =
        File(bookDir(bookId), "${chapterBaseName(chapterIndex)}_segs").apply { mkdirs() }

    fun chapterAudioFile(bookId: String, chapterIndex: Int, extension: String): File {
        val safeExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp3" }
        return File(bookDir(bookId), "${chapterBaseName(chapterIndex)}.$safeExt")
    }

    fun getSavedChapterAudioFile(bookId: String, chapterIndex: Int): File? {
        val manifest = loadChapterManifest(bookId, chapterIndex)
        if (manifest != null) {
            val f = File(bookDir(bookId), manifest.fileName)
            if (f.exists() && f.length() > 64L) return f
        }
        listOf("wav", "mp3", "ogg").forEach { ext ->
            val f = chapterAudioFile(bookId, chapterIndex, ext)
            if (f.exists() && f.length() > 64L) return f
        }
        return null
    }

    fun loadChapterManifest(bookId: String, chapterIndex: Int): SavedChapterAudioManifest? {
        val file = chapterManifestFile(bookId, chapterIndex)
        if (!file.exists()) return null
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            SavedChapterAudioManifest(
                bookId = obj.optString("bookId", bookId),
                chapterIndex = obj.optInt("chapterIndex", chapterIndex),
                title = obj.optString("title", "Глава ${chapterIndex + 1}"),
                fileName = obj.optString("fileName", ""),
                extension = obj.optString("extension", "mp3"),
                sizeBytes = obj.optLong("sizeBytes", 0L),
                isMultiVoice = obj.optBoolean("isMultiVoice", false),
                providerName = obj.optString("providerName", ""),
                modelName = obj.optString("modelName", ""),
                segmentCount = obj.optInt("segmentCount", 0),
                createdAt = obj.optLong("createdAt", 0L)
            )
        }.onFailure {
            Log.w(TAG, "Failed to read chapter manifest for $bookId ch=$chapterIndex", it)
        }.getOrNull()
    }

    fun saveMergedChapterAudio(
        bookId: String,
        chapterIndex: Int,
        title: String,
        container: AudioContainer,
        chunks: List<ByteArray>,
        isMultiVoice: Boolean,
        providerName: String,
        modelName: String,
        sampleRate: Int = 24000
    ): SavedChapterAudioManifest? {
        if (chunks.isEmpty()) return null
        val targetExt = if (container == AudioContainer.PCM_24K) "wav" else container.extension
        val targetFile = chapterAudioFile(bookId, chapterIndex, targetExt)
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

        // Remove older chapter files of a different extension so disk usage stays clean
        listOf("wav", "mp3", "ogg").forEach { ext ->
            if (ext != targetExt) {
                val other = chapterAudioFile(bookId, chapterIndex, ext)
                if (other.exists()) other.delete()
            }
        }

        return runCatching {
            when (container) {
                AudioContainer.PCM_24K -> writeWavFile(tmpFile, chunks, sampleRate)
                AudioContainer.MP3 -> writeMergedMp3File(tmpFile, chunks)
                AudioContainer.WAV -> writeMergedWavIfCompatible(tmpFile, chunks, sampleRate)
                AudioContainer.OGG -> writeConcatenatedBytes(tmpFile, chunks)
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            val manifest = SavedChapterAudioManifest(
                bookId = bookId,
                chapterIndex = chapterIndex,
                title = title,
                fileName = targetFile.name,
                extension = targetExt,
                sizeBytes = targetFile.length(),
                isMultiVoice = isMultiVoice,
                providerName = providerName,
                modelName = modelName,
                segmentCount = chunks.size,
                createdAt = System.currentTimeMillis()
            )
            saveChapterManifest(manifest)
            manifest
        }.onFailure {
            tmpFile.delete()
            Log.e(TAG, "Failed to save merged chapter audio for $bookId ch=$chapterIndex", it)
        }.getOrNull()
    }

    private fun saveChapterManifest(manifest: SavedChapterAudioManifest) {
        val json = JSONObject().apply {
            put("bookId", manifest.bookId)
            put("chapterIndex", manifest.chapterIndex)
            put("title", manifest.title)
            put("fileName", manifest.fileName)
            put("extension", manifest.extension)
            put("sizeBytes", manifest.sizeBytes)
            put("isMultiVoice", manifest.isMultiVoice)
            put("providerName", manifest.providerName)
            put("modelName", manifest.modelName)
            put("segmentCount", manifest.segmentCount)
            put("createdAt", manifest.createdAt)
        }
        val target = chapterManifestFile(manifest.bookId, manifest.chapterIndex)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(json.toString(), Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun deleteChapterAudio(bookId: String, chapterIndex: Int) {
        runCatching {
            chapterManifestFile(bookId, chapterIndex).delete()
            listOf("wav", "mp3", "ogg").forEach { ext ->
                chapterAudioFile(bookId, chapterIndex, ext).delete()
            }
            chapterSegmentsDir(bookId, chapterIndex).deleteRecursively()
        }
    }

    fun deleteBookAudio(bookId: String) {
        runCatching {
            File(rootDir, safeId(bookId)).deleteRecursively()
        }
    }

    fun clearAllAudiobooks() {
        runCatching {
            rootDir.deleteRecursively()
            rootDir.mkdirs()
        }
    }

    fun getBookAudioBytes(bookId: String): Long {
        val dir = File(rootDir, safeId(bookId))
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".json") }.sumOf { it.length() }
    }

    fun getTotalAudioBytes(): Long {
        if (!rootDir.exists()) return 0L
        return rootDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".json") }.sumOf { it.length() }
    }

    fun shareChapterAudio(
        context: Context,
        bookId: String,
        chapterIndex: Int,
        bookTitle: String,
        chapterTitle: String
    ): Boolean {
        val file = getSavedChapterAudioFile(bookId, chapterIndex) ?: return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val mime = when (file.extension.lowercase()) {
                "wav" -> "audio/wav"
                "ogg" -> "audio/ogg"
                else -> "audio/mpeg"
            }
            val label = "«$bookTitle» — гл. ${chapterIndex + 1}: $chapterTitle"
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, label)
                putExtra(Intent.EXTRA_TITLE, label)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Экспорт аудиоглавы").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.onFailure {
            Log.e(TAG, "Failed to share chapter audio", it)
        }.getOrDefault(false)
    }

    // --- Saved Voice Cast JSON (cast.json) ---

    private fun castFile(bookId: String): File = File(bookDir(bookId), "cast.json")

    suspend fun loadVoiceCast(bookId: String): BookVoiceCast? = withContext(Dispatchers.IO) {
        val file = castFile(bookId)
        if (!file.exists()) return@withContext null
        runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val rolesArr = obj.optJSONArray("roles") ?: JSONArray()
            val roles = buildList {
                for (i in 0 until rolesArr.length()) {
                    val r = rolesArr.optJSONObject(i) ?: continue
                    add(
                        VoiceRoleProfile(
                            id = r.optString("id"),
                            name = r.optString("name"),
                            genderAgeHint = r.optString("genderAgeHint"),
                            voiceId = r.optString("voiceId"),
                            styleInstruction = r.optString("styleInstruction"),
                            lineCount = r.optInt("lineCount", 0),
                            isNarrator = r.optBoolean("isNarrator", false)
                        )
                    )
                }
            }
            val scriptsObj = obj.optJSONObject("chapterScripts") ?: JSONObject()
            val scripts = mutableMapOf<Int, ChapterCastScript>()
            val keys = scriptsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val chIdx = key.toIntOrNull() ?: continue
                val sObj = scriptsObj.optJSONObject(key) ?: continue
                val segArr = sObj.optJSONArray("segments") ?: JSONArray()
                val segments = buildList {
                    for (j in 0 until segArr.length()) {
                        val seg = segArr.optJSONObject(j) ?: continue
                        add(
                            ChapterVoiceSegment(
                                paragraphIndex = seg.optInt("paragraphIndex", 0),
                                roleId = seg.optString("roleId", "narrator"),
                                roleName = seg.optString("roleName", "Рассказчик"),
                                text = seg.optString("text", "")
                            )
                        )
                    }
                }
                scripts[chIdx] = ChapterCastScript(
                    chapterIndex = chIdx,
                    segments = segments,
                    analyzedAt = sObj.optLong("analyzedAt", 0L)
                )
            }
            BookVoiceCast(
                bookId = bookId,
                roles = roles,
                chapterScripts = scripts,
                updatedAt = obj.optLong("updatedAt", 0L)
            )
        }.onFailure {
            Log.w(TAG, "Failed to read cast.json for $bookId", it)
        }.getOrNull()
    }

    suspend fun saveVoiceCast(cast: BookVoiceCast) = withContext(Dispatchers.IO) {
        runCatching {
            val root = JSONObject().apply {
                put("bookId", cast.bookId)
                put("updatedAt", cast.updatedAt)
                put("roles", JSONArray().apply {
                    cast.roles.forEach { r ->
                        put(JSONObject().apply {
                            put("id", r.id)
                            put("name", r.name)
                            put("genderAgeHint", r.genderAgeHint)
                            put("voiceId", r.voiceId)
                            put("styleInstruction", r.styleInstruction)
                            put("lineCount", r.lineCount)
                            put("isNarrator", r.isNarrator)
                        })
                    }
                })
                put("chapterScripts", JSONObject().apply {
                    cast.chapterScripts.forEach { (chIdx, script) ->
                        put(chIdx.toString(), JSONObject().apply {
                            put("analyzedAt", script.analyzedAt)
                            put("segments", JSONArray().apply {
                                script.segments.forEach { seg ->
                                    put(JSONObject().apply {
                                        put("paragraphIndex", seg.paragraphIndex)
                                        put("roleId", seg.roleId)
                                        put("roleName", seg.roleName)
                                        put("text", seg.text)
                                    })
                                }
                            })
                        })
                    }
                })
            }
            val target = castFile(cast.bookId)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }.onFailure {
            Log.e(TAG, "Failed to save cast.json for ${cast.bookId}", it)
        }
    }

    // --- Binary audio file writers ---

    private fun writeWavFile(
        outputFile: File,
        pcmChunks: List<ByteArray>,
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16
    ) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val gapBytes = ByteArray((sampleRate * blockAlign * 180L / 1000L).toInt())
        val totalGaps = if (pcmChunks.size > 1) (pcmChunks.size - 1).toLong() * gapBytes.size else 0L
        val totalPcmBytes = pcmChunks.sumOf { it.size.toLong() } + totalGaps
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + totalPcmBytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalPcmBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        FileOutputStream(outputFile).use { out ->
            out.write(header)
            pcmChunks.forEachIndexed { idx, chunk ->
                out.write(chunk)
                if (idx < pcmChunks.lastIndex && gapBytes.isNotEmpty()) {
                    out.write(gapBytes)
                }
            }
            out.flush()
        }
    }

    private fun writeMergedWavIfCompatible(
        outputFile: File,
        wavChunks: List<ByteArray>,
        defaultSampleRate: Int
    ) {
        val stripped = wavChunks.map { chunk ->
            if (chunk.size > 44 &&
                chunk[0] == 'R'.code.toByte() &&
                chunk[1] == 'I'.code.toByte() &&
                chunk[2] == 'F'.code.toByte() &&
                chunk[3] == 'F'.code.toByte()
            ) {
                chunk.copyOfRange(44, chunk.size)
            } else {
                chunk
            }
        }
        val detectedRate = wavChunks.firstOrNull()?.takeIf { it.size >= 28 }?.let { first ->
            ByteBuffer.wrap(first, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.takeIf { it in 8000..96000 }
        } ?: defaultSampleRate
        writeWavFile(outputFile, stripped, detectedRate)
    }

    private fun writeMergedMp3File(outputFile: File, mp3Chunks: List<ByteArray>) {
        FileOutputStream(outputFile).use { out ->
            mp3Chunks.forEachIndexed { idx, chunk ->
                val offset = if (idx > 0) id3v2TagSize(chunk) else 0
                if (offset < chunk.size) {
                    out.write(chunk, offset, chunk.size - offset)
                }
            }
            out.flush()
        }
    }

    private fun writeConcatenatedBytes(outputFile: File, chunks: List<ByteArray>) {
        FileOutputStream(outputFile).use { out ->
            chunks.forEach { out.write(it) }
            out.flush()
        }
    }

    private fun id3v2TagSize(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return 0
        }
        val size = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        return (10 + size).coerceAtMost(bytes.size)
    }
}
