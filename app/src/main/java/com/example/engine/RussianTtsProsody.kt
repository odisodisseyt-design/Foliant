package com.example.engine

import com.example.data.BlockKind
import com.example.data.TtsPausePreset

data class SpeechSegment(
    val text: String,
    val pauseAfterMs: Long,
    val pitchMultiplier: Float = 1.0f,
    val rateMultiplier: Float = 1.0f
)

/**
 * Normalizes Russian text for natural TextToSpeech pronunciation and splits long paragraphs
 * into punctuation-aware prosodic segments with controlled silence pauses and subtle pitch/rate
 * modulation for questions, exclamations, ellipses, dialogue lines, and headings.
 */
object RussianTtsProsody {

    private val ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        Regex("(?i)\\bт\\.\\s*д\\.") to "так далее.",
        Regex("(?i)\\bт\\.\\s*п\\.") to "тому подобное.",
        Regex("(?i)\\bт\\.\\s*е\\.") to "то есть",
        Regex("(?i)\\bт\\.\\s*к\\.") to "так как",
        Regex("(?i)\\bт\\.\\s*н\\.") to "так называемый",
        Regex("(?i)\\bт\\.\\s*о\\.") to "таким образом",
        Regex("(?i)\\bи\\s+др\\.") to "и другие.",
        Regex("(?i)\\bи\\s+пр\\.") to "и прочее.",
        Regex("(?i)\\bгг\\.") to "годы",
        Regex("(?i)(?<=\\d)\\s*г\\.") to " года",
        Regex("(?i)\\bвв\\.") to "века",
        Regex("(?i)(?<=\\d)\\s*в\\.") to " века",
        Regex("(?i)\\bсм\\.") to "смотри",
        Regex("(?i)\\bстр\\.") to "страница",
        Regex("(?i)\\bрис\\.") to "рисунок",
        Regex("(?i)\\bгл\\.") to "глава",
        Regex("(?i)\\bим\\.") to "имени",
        Regex("(?i)\\bул\\.") to "улица",
        Regex("(?i)\\bпр-т\\.") to "проспект",
        Regex("(?i)\\bтыс\\.") to "тысяч",
        Regex("(?i)\\bмлн\\.") to "миллионов",
        Regex("(?i)\\bмлрд\\.") to "миллиардов",
        Regex("(?i)\\bруб\\.") to "рублей",
        Regex("(?i)\\bкоп\\.") to "копеек",
        Regex("(?i)\\bмин\\.") to "минут",
        Regex("(?i)\\bсек\\.") to "секунд",
        Regex("(?i)\\bкг\\.") to "килограмм",
        Regex("(?i)\\bкм\\.") to "километров"
    )

    private val ROMAN_MAP = mapOf(
        "XXX" to "30", "XXIX" to "29", "XXVIII" to "28", "XXVII" to "27", "XXVI" to "26",
        "XXV" to "25", "XXIV" to "24", "XXIII" to "23", "XXII" to "22", "XXI" to "21",
        "XX" to "20", "XIX" to "19", "XVIII" to "18", "XVII" to "17", "XVI" to "16",
        "XV" to "15", "XIV" to "14", "XIII" to "13", "XII" to "12", "XI" to "11",
        "X" to "10", "IX" to "9", "VIII" to "8", "VII" to "7", "VI" to "6",
        "V" to "5", "IV" to "4", "III" to "3", "II" to "2"
    )

    private val ROMAN_CONTEXT_REGEX = Regex("(?<=глава\\s|часть\\s|том\\s|книга\\s|век\\s|акт\\s|сцена\\s)(X{1,3}(?:IX|IV|V?I{0,3})|IX|IV|V?I{1,3})(?=\\b)", RegexOption.IGNORE_CASE)
    private val ROMAN_BEFORE_VEK_REGEX = Regex("\\b(X{1,2}(?:IX|IV|V?I{0,3})|IX|IV|V?I{1,3})(?=\\s+(?:век|века|веку|веке|столетия)\\b)")
    private val NUMERIC_RANGE_REGEX = Regex("(\\d+)\\s*[–—-]\\s*(\\d+)")
    private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?…])\\s+")
    private val CLAUSE_SPLIT_REGEX = Regex("(?<=[;:—])\\s+|(?<=,)\\s+")

    fun normalizeForRussianSpeech(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""

        // Strip markdown emphasis/links noise that TTS would otherwise pronounce awkwardly
        text = text.replace(Regex("[*_`~]+"), "")
        text = text.replace("«", " ").replace("»", " ")
        text = text.replace("„", " ").replace("“", " ").replace("”", " ")
        text = text.replace("...", "…")
        text = text.replace(Regex("(\\d+)\\s*%"), "$1 процентов")
        text = text.replace("№", "номер ")
        text = text.replace("§", "параграф ")
        text = text.replace("°C", " градусов Цельсия")
        text = text.replace("°", " градусов")

        for ((pattern, replacement) in ABBREVIATIONS) {
            text = text.replace(pattern, replacement)
        }

        text = ROMAN_CONTEXT_REGEX.replace(text) { m ->
            ROMAN_MAP[m.value.uppercase()] ?: m.value
        }
        text = ROMAN_BEFORE_VEK_REGEX.replace(text) { m ->
            ROMAN_MAP[m.value.uppercase()] ?: m.value
        }
        text = NUMERIC_RANGE_REGEX.replace(text) { m ->
            "${m.groupValues[1]} — ${m.groupValues[2]}"
        }

        // Normalize leading dialogue dashes so engine pauses subtly rather than reading "тире"
        text = text.replace(Regex("(?m)^\\s*[—–-]\\s*"), "— ")
        text = text.replace(Regex("\\s{2,}"), " ").trim()
        return text
    }

    fun buildSegments(
        rawParagraph: String,
        kind: BlockKind = BlockKind.PARAGRAPH,
        preset: TtsPausePreset = TtsPausePreset.NATURAL,
        expressiveIntonation: Boolean = true
    ): List<SpeechSegment> {
        val normalized = normalizeForRussianSpeech(rawParagraph)
        if (normalized.isEmpty()) return emptyList()

        val isHeading = kind == BlockKind.HEADING || kind == BlockKind.SUBHEADING
        val sentences = SENTENCE_SPLIT_REGEX.split(normalized)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val segments = mutableListOf<SpeechSegment>()
        sentences.forEachIndexed { sIdx, sentence ->
            val isLastSentence = sIdx == sentences.lastIndex
            val isDialogue = sentence.startsWith("—")

            // Split very long sentences into breathing clauses on ; : — or commas
            val clauses = if (sentence.length > 90) {
                splitIntoBreathingClauses(sentence)
            } else {
                listOf(sentence)
            }

            clauses.forEachIndexed { cIdx, clause ->
                val isLastClause = cIdx == clauses.lastIndex
                val cleanClause = clause.removePrefix("—").trim()
                if (cleanClause.isEmpty()) return@forEachIndexed

                val endChar = cleanClause.lastOrNull()
                val basePause = when {
                    isHeading && isLastSentence && isLastClause -> preset.paragraphPauseMs + 220L
                    isLastSentence && isLastClause -> preset.paragraphPauseMs
                    isLastClause -> when (endChar) {
                        '…' -> preset.sentencePauseMs + 160L
                        '?', '!' -> preset.sentencePauseMs + 60L
                        else -> preset.sentencePauseMs
                    }
                    endChar == ';' || endChar == ':' || endChar == '—' || endChar == '–' -> preset.clausePauseMs
                    endChar == ',' -> preset.commaPauseMs
                    else -> preset.commaPauseMs
                }

                var pitch = 1.0f
                var rate = 1.0f
                if (expressiveIntonation) {
                    when {
                        isHeading -> {
                            pitch = 0.97f
                            rate = 0.93f
                        }
                        endChar == '?' -> {
                            pitch = 1.08f
                            rate = 0.96f
                        }
                        endChar == '!' -> {
                            pitch = 1.06f
                            rate = 1.03f
                        }
                        endChar == '…' -> {
                            pitch = 0.96f
                            rate = 0.91f
                        }
                        isDialogue -> {
                            pitch = 1.03f
                            rate = 1.0f
                        }
                    }
                }

                segments.add(
                    SpeechSegment(
                        text = cleanClause,
                        pauseAfterMs = basePause,
                        pitchMultiplier = pitch,
                        rateMultiplier = rate
                    )
                )
            }
        }
        return segments
    }

    private fun splitIntoBreathingClauses(sentence: String): List<String> {
        val rawParts = CLAUSE_SPLIT_REGEX.split(sentence)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (rawParts.size <= 1) return listOf(sentence)

        val merged = mutableListOf<String>()
        val current = StringBuilder()
        for (part in rawParts) {
            if (current.isEmpty()) {
                current.append(part)
            } else {
                val endsHardClause = current.lastOrNull() in setOf(';', ':', '—', '–')
                val shouldFlush = endsHardClause || (current.length >= 42 && part.length >= 16)
                if (shouldFlush) {
                    merged.add(current.toString())
                    current.clear()
                    current.append(part)
                } else {
                    current.append(' ').append(part)
                }
            }
        }
        if (current.isNotEmpty()) merged.add(current.toString())
        return merged
    }
}
