package com.example.engine

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.AudioContainer
import com.example.data.BookNarratorProfile
import com.example.data.BookVoiceCast
import com.example.data.ChapterCastScript
import com.example.data.ChapterVoiceSegment
import com.example.data.QWEN_MODEL_BASE_1_7B
import com.example.data.VoiceRoleProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private const val TAG = "AudiobookLibraryStore"
private const val AUDIOBOOKS_DIR = "audiobooks"

data class ChapterSegmentMeta(
    val segmentIndex: Int,
    val paragraphIndex: Int,
    val roleId: String,
    val roleName: String,
    val text: String,
    val pronunciationOverride: String = "",
    val fileName: String = "",
    val extension: String = "mp3"
)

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
    val createdAt: Long,
    val lastPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val narratorVoiceId: String = "",
    val sampleRate: Int = 24000,
    val segments: List<ChapterSegmentMeta> = emptyList()
)

/**
 * Persistent on-device audiobook library stored under filesDir/audiobooks/<bookId>/.
 * Each finished chapter is saved as a single playable and shareable WAV/MP3 file
 * alongside individual segment files (ch_XXX_segs/) for single-paragraph regeneration,
 * narrator.json (per-book single narrator profile), cast.json, and ch_XXX.json (manifest + bookmark).
 */
class AudiobookLibraryStore(context: Context) {

    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, AUDIOBOOKS_DIR).apply { mkdirs() }

    private fun safeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(100)

    fun bookDir(bookId: String): File = File(rootDir, safeId(bookId)).apply { mkdirs() }

    private fun chapterBaseName(chapterIndex: Int): String =
        String.format(Locale.ROOT, "ch_%03d", chapterIndex + 1)

    private fun segmentFileName(segmentIndex: Int, extension: String): String {
        val safeExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp3" }
        return String.format(Locale.ROOT, "seg_%04d.%s", segmentIndex + 1, safeExt)
    }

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
        if (manifest != null && manifest.fileName.isNotBlank()) {
            val f = File(bookDir(bookId), manifest.fileName)
            if (f.exists() && f.length() > 64L) return f
        }
        listOf("wav", "mp3", "ogg").forEach { ext ->
            val f = chapterAudioFile(bookId, chapterIndex, ext)
            if (f.exists() && f.length() > 64L) return f
        }
        return null
    }

    fun listSavedChapterIndices(bookId: String): List<Int> {
        val dir = File(rootDir, safeId(bookId))
        if (!dir.exists()) return emptyList()
        val indices = mutableSetOf<Int>()
        dir.listFiles().orEmpty().forEach { f ->
            val match = Regex("^ch_(\\d{3})\\.(wav|mp3|ogg)$").matchEntire(f.name)
            if (match != null && f.length() > 64L) {
                match.groupValues[1].toIntOrNull()?.let { indices.add(it - 1) }
            }
        }
        return indices.sorted()
    }

    fun getSegmentAudioFile(bookId: String, chapterIndex: Int, segmentIndex: Int): File? {
        val manifest = loadChapterManifest(bookId, chapterIndex) ?: return null
        val meta = manifest.segments.firstOrNull { it.segmentIndex == segmentIndex } ?: return null
        if (meta.fileName.isBlank()) return null
        val f = File(chapterSegmentsDir(bookId, chapterIndex), meta.fileName)
        return f.takeIf { it.exists() && it.length() > 32L }
    }

    fun loadChapterManifest(bookId: String, chapterIndex: Int): SavedChapterAudioManifest? {
        val file = chapterManifestFile(bookId, chapterIndex)
        if (!file.exists()) return null
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val segArr = obj.optJSONArray("segments") ?: JSONArray()
            val segments = buildList {
                for (i in 0 until segArr.length()) {
                    val s = segArr.optJSONObject(i) ?: continue
                    add(
                        ChapterSegmentMeta(
                            segmentIndex = s.optInt("segmentIndex", i),
                            paragraphIndex = s.optInt("paragraphIndex", i),
                            roleId = s.optString("roleId", "narrator"),
                            roleName = s.optString("roleName", "Диктор"),
                            text = s.optString("text", ""),
                            pronunciationOverride = s.optString("pronunciationOverride", ""),
                            fileName = s.optString("fileName", ""),
                            extension = s.optString("extension", "mp3")
                        )
                    )
                }
            }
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
                segmentCount = obj.optInt("segmentCount", segments.size),
                createdAt = obj.optLong("createdAt", 0L),
                lastPositionMs = obj.optLong("lastPositionMs", 0L),
                durationMs = obj.optLong("durationMs", 0L),
                narratorVoiceId = obj.optString("narratorVoiceId", ""),
                sampleRate = obj.optInt("sampleRate", 24000).coerceIn(8000, 96000),
                segments = segments
            )
        }.onFailure {
            Log.w(TAG, "Failed to read chapter manifest for $bookId ch=$chapterIndex", it)
        }.getOrNull()
    }

    fun saveChapterWithSegments(
        bookId: String,
        chapterIndex: Int,
        title: String,
        container: AudioContainer,
        chunks: List<ByteArray>,
        segmentMetas: List<ChapterSegmentMeta>,
        isMultiVoice: Boolean,
        providerName: String,
        modelName: String,
        narratorVoiceId: String = "",
        sampleRate: Int = 24000
    ): SavedChapterAudioManifest? {
        if (chunks.isEmpty()) return null
        val targetExt = if (container == AudioContainer.PCM_24K) "wav" else container.extension
        val segExt = if (container == AudioContainer.PCM_24K) "pcm" else container.extension
        val segDir = chapterSegmentsDir(bookId, chapterIndex)
        segDir.listFiles()?.forEach { it.delete() }

        val savedMetas = mutableListOf<ChapterSegmentMeta>()
        chunks.forEachIndexed { idx, bytes ->
            val fName = segmentFileName(idx, segExt)
            val segFile = File(segDir, fName)
            runCatching { segFile.writeBytes(bytes) }
                .onFailure { Log.w(TAG, "Failed to save segment $fName", it) }
            val meta = segmentMetas.getOrNull(idx) ?: ChapterSegmentMeta(
                segmentIndex = idx,
                paragraphIndex = idx,
                roleId = "narrator",
                roleName = "Диктор",
                text = ""
            )
            savedMetas.add(meta.copy(segmentIndex = idx, fileName = fName, extension = segExt))
        }

        val previousPos = loadChapterManifest(bookId, chapterIndex)?.lastPositionMs ?: 0L
        val targetFile = writeMergedChapterFile(
            bookId = bookId,
            chapterIndex = chapterIndex,
            container = container,
            targetExt = targetExt,
            chunks = chunks,
            sampleRate = sampleRate
        ) ?: return null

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
            createdAt = System.currentTimeMillis(),
            lastPositionMs = previousPos,
            durationMs = 0L,
            narratorVoiceId = narratorVoiceId,
            sampleRate = sampleRate,
            segments = savedMetas
        )
        saveChapterManifest(manifest)
        return manifest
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
    ): SavedChapterAudioManifest? = saveChapterWithSegments(
        bookId = bookId,
        chapterIndex = chapterIndex,
        title = title,
        container = container,
        chunks = chunks,
        segmentMetas = chunks.indices.map { i ->
            ChapterSegmentMeta(
                segmentIndex = i,
                paragraphIndex = i,
                roleId = "narrator",
                roleName = "Диктор",
                text = ""
            )
        },
        isMultiVoice = isMultiVoice,
        providerName = providerName,
        modelName = modelName,
        sampleRate = sampleRate
    )

    fun replaceSegmentAndRebuildChapter(
        bookId: String,
        chapterIndex: Int,
        segmentIndex: Int,
        newBytes: ByteArray,
        newContainer: AudioContainer,
        pronunciationOverride: String,
        sampleRate: Int = 24000
    ): SavedChapterAudioManifest? {
        val manifest = loadChapterManifest(bookId, chapterIndex) ?: return null
        if (segmentIndex !in manifest.segments.indices) return null

        val segDir = chapterSegmentsDir(bookId, chapterIndex)
        val segExt = if (newContainer == AudioContainer.PCM_24K) "pcm" else newContainer.extension
        val oldMeta = manifest.segments[segmentIndex]
        val newFileName = segmentFileName(segmentIndex, segExt)

        // Delete old segment file if extension changed
        if (oldMeta.fileName.isNotBlank() && oldMeta.fileName != newFileName) {
            File(segDir, oldMeta.fileName).delete()
        }
        val targetSegFile = File(segDir, newFileName)
        runCatching { targetSegFile.writeBytes(newBytes) }
            .onFailure {
                Log.e(TAG, "Failed to write updated segment $newFileName", it)
                return null
            }

        val updatedSegments = manifest.segments.mapIndexed { idx, m ->
            if (idx == segmentIndex) {
                m.copy(
                    pronunciationOverride = pronunciationOverride.trim(),
                    fileName = newFileName,
                    extension = segExt
                )
            } else m
        }

        val allChunks = mutableListOf<ByteArray>()
        for (meta in updatedSegments) {
            val f = File(segDir, meta.fileName)
            if (f.exists() && f.length() > 0L) {
                allChunks.add(f.readBytes())
            }
        }
        if (allChunks.isEmpty()) return null

        val mergeContainer = when {
            updatedSegments.all { it.extension == "pcm" } -> AudioContainer.PCM_24K
            updatedSegments.all { it.extension == "wav" || it.extension == "pcm" } -> AudioContainer.WAV
            updatedSegments.all { it.extension == "ogg" } -> AudioContainer.OGG
            else -> AudioContainer.MP3
        }
        val targetExt = if (mergeContainer == AudioContainer.PCM_24K) "wav" else mergeContainer.extension
        val effRate = sampleRate.takeIf { it in 8000..96000 } ?: manifest.sampleRate
        val targetFile = writeMergedChapterFile(
            bookId = bookId,
            chapterIndex = chapterIndex,
            container = mergeContainer,
            targetExt = targetExt,
            chunks = allChunks,
            sampleRate = effRate
        ) ?: return null

        val updatedManifest = manifest.copy(
            fileName = targetFile.name,
            extension = targetExt,
            sizeBytes = targetFile.length(),
            sampleRate = effRate,
            segments = updatedSegments,
            createdAt = System.currentTimeMillis()
        )
        saveChapterManifest(updatedManifest)
        return updatedManifest
    }

    private fun writeMergedChapterFile(
        bookId: String,
        chapterIndex: Int,
        container: AudioContainer,
        targetExt: String,
        chunks: List<ByteArray>,
        sampleRate: Int
    ): File? {
        val targetFile = chapterAudioFile(bookId, chapterIndex, targetExt)
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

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
            targetFile
        }.onFailure {
            tmpFile.delete()
            Log.e(TAG, "Failed to write merged chapter audio for $bookId ch=$chapterIndex", it)
        }.getOrNull()
    }

    fun saveChapterPlaybackPosition(
        bookId: String,
        chapterIndex: Int,
        positionMs: Long,
        durationMs: Long = 0L
    ) {
        val manifest = loadChapterManifest(bookId, chapterIndex) ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        val safeDur = if (durationMs > 0L) durationMs else manifest.durationMs
        saveChapterManifest(
            manifest.copy(
                lastPositionMs = clamped,
                durationMs = safeDur
            )
        )
    }

    fun getChapterPlaybackPosition(bookId: String, chapterIndex: Int): Long =
        loadChapterManifest(bookId, chapterIndex)?.lastPositionMs ?: 0L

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
            put("lastPositionMs", manifest.lastPositionMs)
            put("durationMs", manifest.durationMs)
            put("narratorVoiceId", manifest.narratorVoiceId)
            put("sampleRate", manifest.sampleRate)
            put("segments", JSONArray().apply {
                manifest.segments.forEach { s ->
                    put(JSONObject().apply {
                        put("segmentIndex", s.segmentIndex)
                        put("paragraphIndex", s.paragraphIndex)
                        put("roleId", s.roleId)
                        put("roleName", s.roleName)
                        put("text", s.text)
                        put("pronunciationOverride", s.pronunciationOverride)
                        put("fileName", s.fileName)
                        put("extension", s.extension)
                    })
                }
            })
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

    // --- Per-book single narrator profile (narrator.json) ---

    private fun narratorFile(bookId: String): File = File(bookDir(bookId), "narrator.json")

    fun loadNarratorProfile(bookId: String): BookNarratorProfile? {
        val file = narratorFile(bookId)
        if (!file.exists()) return null
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            BookNarratorProfile(
                voiceId = obj.optString("voiceId", "").trim(),
                displayName = obj.optString("displayName", "").trim(),
                styleInstruction = obj.optString("styleInstruction", "").trim(),
                preferredBaseModel = obj.optString("preferredBaseModel", QWEN_MODEL_BASE_1_7B)
                    .trim()
                    .ifBlank { QWEN_MODEL_BASE_1_7B }
            )
        }.onFailure {
            Log.w(TAG, "Failed to read narrator.json for $bookId", it)
        }.getOrNull()
    }

    fun saveNarratorProfile(bookId: String, profile: BookNarratorProfile) {
        runCatching {
            val json = JSONObject().apply {
                put("voiceId", profile.voiceId.trim())
                put("displayName", profile.displayName.trim())
                put("styleInstruction", profile.styleInstruction.trim())
                put("preferredBaseModel", profile.preferredBaseModel.trim().ifBlank { QWEN_MODEL_BASE_1_7B })
            }
            val target = narratorFile(bookId)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(json.toString(), Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }.onFailure {
            Log.e(TAG, "Failed to save narrator.json for $bookId", it)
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
