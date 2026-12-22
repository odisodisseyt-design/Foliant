package com.example.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

private const val TAG = "BookCompanionStore"
private const val COMPANIONS_DIR = "companions"
private const val TTS_CACHE_DIR = "tts_audio"

/**
 * Private on-device JSON store for per-book AI translations, auto-glossary entries,
 * spoiler-free character/plot handbooks, and cached Gemini TTS PCM audio clips.
 */
class BookCompanionStore(context: Context) {

    private val appContext = context.applicationContext
    private val companionsDir = File(appContext.filesDir, COMPANIONS_DIR).apply { mkdirs() }
    private val ttsCacheDir = File(appContext.cacheDir, TTS_CACHE_DIR).apply { mkdirs() }
    private val mutex = Mutex()

    private fun companionFile(bookId: String): File {
        val safe = bookId.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120)
        return File(companionsDir, "$safe.json")
    }

    suspend fun load(bookId: String): BookCompanionData = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = companionFile(bookId)
            if (!file.exists()) return@withLock BookCompanionData()
            runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                parseCompanion(root)
            }.getOrElse { e ->
                Log.e(TAG, "Failed to read companion data for $bookId", e)
                BookCompanionData()
            }
        }
    }

    suspend fun save(bookId: String, data: BookCompanionData) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val target = companionFile(bookId)
                val tmp = File(companionsDir, "${target.name}.tmp")
                tmp.writeText(serializeCompanion(data).toString(), Charsets.UTF_8)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save companion data for $bookId", e)
            }
        }
    }

    suspend fun deleteCompanion(bookId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { companionFile(bookId).delete() }
            runCatching { File(ttsCacheDir, safeId(bookId)).deleteRecursively() }
        }
    }

    // --- Audio cache for Gemini Neural TTS ---

    private fun safeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80)

    fun audioCacheFile(
        bookId: String,
        model: String,
        voiceName: String,
        styleId: String,
        text: String,
        extension: String = "pcm"
    ): File {
        val dir = File(ttsCacheDir, safeId(bookId)).apply { mkdirs() }
        val hash = sha256("$model|$voiceName|$styleId|${text.trim()}").take(24)
        val safeExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "pcm" }
        return File(dir, "$hash.$safeExt")
    }

    fun findCachedAudio(
        bookId: String,
        model: String,
        voiceName: String,
        styleId: String,
        text: String
    ): Pair<File, AudioContainer>? {
        AudioContainer.entries.forEach { container ->
            val file = audioCacheFile(bookId, model, voiceName, styleId, text, container.extension)
            if (file.exists() && file.length() > 64L) return file to container
        }
        return null
    }

    fun readCachedAudio(file: File): ByteArray? =
        if (file.exists() && file.length() > 64L) {
            runCatching { file.readBytes() }.getOrNull()
        } else null

    fun saveCachedAudio(file: File, pcmBytes: ByteArray) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(pcmBytes)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeBytes(pcmBytes)
                tmp.delete()
            }
        }.onFailure {
            Log.w(TAG, "Could not cache TTS audio chunk", it)
        }
    }

    fun calculateTtsCacheBytes(): Long =
        ttsCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clearTtsCache() {
        runCatching {
            ttsCacheDir.deleteRecursively()
            ttsCacheDir.mkdirs()
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // --- JSON serialization ---

    private fun serializeCompanion(data: BookCompanionData): JSONObject = JSONObject().apply {
        put("version", 1)
        put("displayMode", data.displayMode.name)
        put("style", data.style.name)

        put("translations", JSONArray().apply {
            data.translations.values.sortedBy { it.chapterIndex }.forEach { ch ->
                put(JSONObject().apply {
                    put("chapterIndex", ch.chapterIndex)
                    put("translatedTitle", ch.translatedTitle)
                    put("status", ch.status.name)
                    put("errorMessage", ch.errorMessage ?: JSONObject.NULL)
                    put("updatedAt", ch.updatedAt)
                    put("blocks", JSONObject().apply {
                        ch.blocks.forEach { (idx, txt) -> put(idx.toString(), txt) }
                    })
                })
            }
        })

        put("glossary", JSONArray().apply {
            data.glossary.forEach { g ->
                put(JSONObject().apply {
                    put("id", g.id)
                    put("original", g.original)
                    put("translation", g.translation)
                    put("category", g.category)
                    put("note", g.note)
                    put("manualOverride", g.manualOverride)
                })
            }
        })

        data.handbook?.let { hb ->
            put("handbook", JSONObject().apply {
                put("coveredUpToChapter", hb.coveredUpToChapter)
                put("summary", hb.summary)
                put("updatedAt", hb.updatedAt)
                put("characters", JSONArray().apply {
                    hb.characters.forEach { c ->
                        put(JSONObject().apply {
                            put("name", c.name)
                            put("role", c.role)
                            put("description", c.description)
                            put("relations", c.relations)
                            put("firstAppearanceChapter", c.firstAppearanceChapter)
                        })
                    }
                })
                put("placesAndTerms", JSONArray().apply {
                    hb.placesAndTerms.forEach { item ->
                        put(JSONObject().apply {
                            put("title", item.title)
                            put("category", item.category)
                            put("description", item.description)
                            put("firstAppearanceChapter", item.firstAppearanceChapter)
                        })
                    }
                })
            })
        }
    }

    private fun parseCompanion(root: JSONObject): BookCompanionData {
        val mode = TextDisplayMode.fromRaw(root.optString("displayMode", TextDisplayMode.ORIGINAL.name))
        val style = TranslationStyle.fromRaw(root.optString("style", TranslationStyle.LITERARY.name))

        val translations = mutableMapOf<Int, TranslatedChapter>()
        root.optJSONArray("translations")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val chIdx = obj.optInt("chapterIndex", -1)
                if (chIdx < 0) continue
                val blocks = mutableMapOf<Int, String>()
                obj.optJSONObject("blocks")?.let { bObj ->
                    val keys = bObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val idx = k.toIntOrNull() ?: continue
                        val value = bObj.optString(k, "")
                        if (value.isNotEmpty()) blocks[idx] = value
                    }
                }
                val rawErr = if (obj.isNull("errorMessage")) null else obj.optString("errorMessage").takeIf { it.isNotEmpty() }
                translations[chIdx] = TranslatedChapter(
                    chapterIndex = chIdx,
                    translatedTitle = obj.optString("translatedTitle", ""),
                    blocks = blocks,
                    status = ChapterTranslationStatus.fromRaw(obj.optString("status", ChapterTranslationStatus.PENDING.name)),
                    errorMessage = rawErr,
                    updatedAt = obj.optLong("updatedAt", 0L)
                )
            }
        }

        val glossary = mutableListOf<GlossaryEntry>()
        root.optJSONArray("glossary")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val orig = obj.optString("original", "").trim()
                val trans = obj.optString("translation", "").trim()
                if (orig.isEmpty() || trans.isEmpty()) continue
                glossary.add(
                    GlossaryEntry(
                        id = obj.optString("id", "g_$i"),
                        original = orig,
                        translation = trans,
                        category = obj.optString("category", "Термин"),
                        note = obj.optString("note", ""),
                        manualOverride = obj.optBoolean("manualOverride", false)
                    )
                )
            }
        }

        val handbook = root.optJSONObject("handbook")?.let { hbObj ->
            val chars = mutableListOf<CharacterEntry>()
            hbObj.optJSONArray("characters")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    val name = c.optString("name", "").trim()
                    if (name.isEmpty()) continue
                    chars.add(
                        CharacterEntry(
                            name = name,
                            role = c.optString("role", ""),
                            description = c.optString("description", ""),
                            relations = c.optString("relations", ""),
                            firstAppearanceChapter = c.optInt("firstAppearanceChapter", 1).coerceAtLeast(1)
                        )
                    )
                }
            }
            val items = mutableListOf<HandbookItem>()
            hbObj.optJSONArray("placesAndTerms")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val itObj = arr.optJSONObject(i) ?: continue
                    val title = itObj.optString("title", "").trim()
                    if (title.isEmpty()) continue
                    items.add(
                        HandbookItem(
                            title = title,
                            category = itObj.optString("category", "Место"),
                            description = itObj.optString("description", ""),
                            firstAppearanceChapter = itObj.optInt("firstAppearanceChapter", 1).coerceAtLeast(1)
                        )
                    )
                }
            }
            BookHandbook(
                coveredUpToChapter = hbObj.optInt("coveredUpToChapter", -1),
                summary = hbObj.optString("summary", ""),
                characters = chars,
                placesAndTerms = items,
                updatedAt = hbObj.optLong("updatedAt", 0L)
            )
        }

        return BookCompanionData(
            displayMode = mode,
            style = style,
            translations = translations,
            glossary = glossary,
            handbook = handbook
        )
    }
}
