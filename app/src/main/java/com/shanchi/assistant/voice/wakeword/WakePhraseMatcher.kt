package com.shanchi.assistant.voice.wakeword

import com.shanchi.assistant.brain.VietnameseTextNormalizer
import com.shanchi.assistant.core.model.AssistantConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class VoskWordToken(
    val word: String,
    val conf: Float,
    val startSec: Float,
    val endSec: Float
) {
    val durationSec: Float get() = (endSec - startSec).coerceAtLeast(0f)
}

data class EnWakeCheckResult(
    val matched: Boolean,
    val reason: String
)

object WakePhraseMatcher {

    val FIXED_WAKE_PHRASES: List<String> = AssistantConfig.FIXED_WAKE_PHRASES
    private val VN_WAKE_CANDIDATES: List<String> = listOf(
        AssistantConfig.WAKE_PHRASE_VI,
        "chợ lý đâu",
        "trợ lý đây",
        "chợ lý đây",
        "trợ lí đâu",
        "chợ lí đâu"
    )

    private val PHRASE_SPLIT_REGEX = Regex("[,\\n]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val json = Json { ignoreUnknownKeys = true }

    private const val FINAL_MIN_ASSISTANT_CONF = 0.55f
    private const val FINAL_MIN_ASSISTANT_DUR_SEC = 0.20f
    private const val FINAL_MAX_WORD_GAP_SEC = 0.90f

    private const val PARTIAL_MIN_ASSISTANT_CONF = 0.62f
    private const val PARTIAL_MIN_ASSISTANT_DUR_SEC = 0.24f
    private const val PARTIAL_MAX_WORD_GAP_SEC = 0.80f

    private const val FINAL_MIN_ASSISTANT_CONF_MEDIA = 0.48f
    private const val FINAL_MIN_ASSISTANT_DUR_MEDIA_SEC = 0.18f
    private const val PARTIAL_MIN_ASSISTANT_CONF_MEDIA = 0.54f
    private const val PARTIAL_MIN_ASSISTANT_DUR_MEDIA_SEC = 0.22f

    private const val FINAL_MIN_VN_AVG_CONF = 0.62f
    private const val FINAL_MIN_VN_WORD_CONF = 0.45f
    private const val PARTIAL_MIN_VN_AVG_CONF = 0.70f
    private const val PARTIAL_MIN_VN_WORD_CONF = 0.52f
    private const val FINAL_MIN_VN_AVG_CONF_MEDIA = 0.55f
    private const val FINAL_MIN_VN_WORD_CONF_MEDIA = 0.38f
    private const val PARTIAL_MIN_VN_AVG_CONF_MEDIA = 0.62f
    private const val PARTIAL_MIN_VN_WORD_CONF_MEDIA = 0.45f
    private const val MIN_VN_PHRASE_DUR_SEC = 0.30f
    private const val MIN_VN_PHRASE_DUR_MEDIA_SEC = 0.26f
    private const val VN_MAX_WORD_GAP_SEC = 0.65f

    fun parsePhrases(raw: String): List<String> =
        raw.split(PHRASE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

    fun matchFixedWakePhrase(hypothesisText: String): String? =
        matchHypothesis(hypothesisText, FIXED_WAKE_PHRASES)

    fun matchVnTroLyDau(
        hypothesisText: String,
        extraCandidates: List<String> = emptyList()
    ): String? {
        val candidates = if (extraCandidates.isEmpty()) {
            VN_WAKE_CANDIDATES
        } else {
            (VN_WAKE_CANDIDATES + extraCandidates).distinct()
        }
        val matched = matchHypothesis(hypothesisText, candidates)
        return if (matched != null) AssistantConfig.WAKE_PHRASE_VI else null
    }

    fun parseWordTokens(jsonStr: String, arrayKey: String): List<VoskWordToken> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching {
            val obj = json.parseToJsonElement(jsonStr).jsonObject
            val arr = obj[arrayKey]?.jsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { elem ->
                val item = elem.jsonObject
                val word = item["word"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (word.isBlank()) return@mapNotNull null
                val conf = item["conf"]?.jsonPrimitive?.floatOrNull ?: 1.0f
                val start = item["start"]?.jsonPrimitive?.floatOrNull ?: 0.0f
                val end = item["end"]?.jsonPrimitive?.floatOrNull ?: start
                VoskWordToken(word = word, conf = conf, startSec = start, endSec = end)
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Strict verification for "hey assistant" so bare "hey" or short noise never triggers,
     * requiring a well-pronounced "assistant" token closely following "hey".
     * When [mediaPlaying] is true, thresholds relax slightly to compensate for lower SNR.
     */
    fun verifyHeyAssistant(
        jsonStr: String,
        isFinal: Boolean,
        mediaPlaying: Boolean = false,
        extraCandidates: List<String> = emptyList()
    ): EnWakeCheckResult {
        val textKey = if (isFinal) "text" else "partial"
        val wordsKey = if (isFinal) "result" else "partial_result"
        val text = extractJsonText(jsonStr, textKey)
        val allCandidates = if (extraCandidates.isEmpty()) {
            listOf(AssistantConfig.WAKE_PHRASE_EN)
        } else {
            (listOf(AssistantConfig.WAKE_PHRASE_EN) + extraCandidates).distinct()
        }
        if (matchHypothesis(text, allCandidates) == null) {
            return EnWakeCheckResult(false, "text_mismatch")
        }

        val tokens = parseWordTokens(jsonStr, wordsKey)
        if (tokens.isEmpty()) {
            return if (isFinal) {
                EnWakeCheckResult(true, "final_no_word_metadata")
            } else {
                EnWakeCheckResult(false, "partial_missing_word_metadata")
            }
        }

        val minConf = when {
            isFinal && mediaPlaying -> FINAL_MIN_ASSISTANT_CONF_MEDIA
            isFinal -> FINAL_MIN_ASSISTANT_CONF
            mediaPlaying -> PARTIAL_MIN_ASSISTANT_CONF_MEDIA
            else -> PARTIAL_MIN_ASSISTANT_CONF
        }
        val minDur = when {
            isFinal && mediaPlaying -> FINAL_MIN_ASSISTANT_DUR_MEDIA_SEC
            isFinal -> FINAL_MIN_ASSISTANT_DUR_SEC
            mediaPlaying -> PARTIAL_MIN_ASSISTANT_DUR_MEDIA_SEC
            else -> PARTIAL_MIN_ASSISTANT_DUR_SEC
        }
        val maxGap = if (isFinal) FINAL_MAX_WORD_GAP_SEC else PARTIAL_MAX_WORD_GAP_SEC

        var bestRejection = "pair_not_found"
        for (i in 0 until tokens.size - 1) {
            val first = tokens[i]
            val second = tokens[i + 1]
            if (!first.word.equals("hey", ignoreCase = true) ||
                !second.word.equals("assistant", ignoreCase = true)
            ) {
                continue
            }

            val gap = second.startSec - first.endSec
            val dur = second.durationSec
            if (gap > maxGap) {
                bestRejection = "gap_too_large(gap=$gap)"
                continue
            }
            if (dur < minDur) {
                bestRejection = "assistant_too_short(dur=$dur)"
                continue
            }
            if (second.conf < minConf) {
                bestRejection = "assistant_low_conf(conf=${second.conf})"
                continue
            }
            return EnWakeCheckResult(
                matched = true,
                reason = "ok(isFinal=$isFinal,conf=${second.conf},dur=$dur,gap=$gap)"
            )
        }

        if (extraCandidates.isNotEmpty()) {
            val extraCheck = verifyPhraseWindows(
                tokens = tokens,
                candidates = extraCandidates,
                isFinal = isFinal,
                minAvgConf = minConf,
                minWordConf = if (mediaPlaying) 0.40f else 0.48f,
                minTotalDur = if (mediaPlaying) 0.24f else 0.28f,
                maxGap = maxGap
            )
            if (extraCheck.matched) return extraCheck
            if (bestRejection == "pair_not_found") {
                bestRejection = extraCheck.reason
            }
        }

        return EnWakeCheckResult(false, bestRejection)
    }

    /**
     * Verifies Vietnamese wake phrase ("trợ lý đâu") using per-word confidence,
     * phrase duration, and inter-word gap so ambient noise cannot trigger via closed grammar.
     */
    fun verifyTroLyDau(
        jsonStr: String,
        isFinal: Boolean,
        mediaPlaying: Boolean = false,
        extraCandidates: List<String> = emptyList()
    ): EnWakeCheckResult {
        val textKey = if (isFinal) "text" else "partial"
        val wordsKey = if (isFinal) "result" else "partial_result"
        val text = extractJsonText(jsonStr, textKey)
        if (matchVnTroLyDau(text, extraCandidates) == null) {
            return EnWakeCheckResult(false, "text_mismatch")
        }

        val tokens = parseWordTokens(jsonStr, wordsKey)
        if (tokens.isEmpty()) {
            return if (isFinal) {
                EnWakeCheckResult(true, "final_no_word_metadata")
            } else {
                EnWakeCheckResult(false, "partial_missing_word_metadata")
            }
        }

        val minAvgConf = when {
            isFinal && mediaPlaying -> FINAL_MIN_VN_AVG_CONF_MEDIA
            isFinal -> FINAL_MIN_VN_AVG_CONF
            mediaPlaying -> PARTIAL_MIN_VN_AVG_CONF_MEDIA
            else -> PARTIAL_MIN_VN_AVG_CONF
        }
        val minWordConf = when {
            isFinal && mediaPlaying -> FINAL_MIN_VN_WORD_CONF_MEDIA
            isFinal -> FINAL_MIN_VN_WORD_CONF
            mediaPlaying -> PARTIAL_MIN_VN_WORD_CONF_MEDIA
            else -> PARTIAL_MIN_VN_WORD_CONF
        }
        val minDur = if (mediaPlaying) MIN_VN_PHRASE_DUR_MEDIA_SEC else MIN_VN_PHRASE_DUR_SEC
        val allCandidates = if (extraCandidates.isEmpty()) {
            VN_WAKE_CANDIDATES
        } else {
            (VN_WAKE_CANDIDATES + extraCandidates).distinct()
        }

        return verifyPhraseWindows(
            tokens = tokens,
            candidates = allCandidates,
            isFinal = isFinal,
            minAvgConf = minAvgConf,
            minWordConf = minWordConf,
            minTotalDur = minDur,
            maxGap = VN_MAX_WORD_GAP_SEC
        )
    }

    private fun verifyPhraseWindows(
        tokens: List<VoskWordToken>,
        candidates: List<String>,
        isFinal: Boolean,
        minAvgConf: Float,
        minWordConf: Float,
        minTotalDur: Float,
        maxGap: Float
    ): EnWakeCheckResult {
        var bestRejection = "phrase_tokens_not_found"
        val windowSizes = candidates
            .map { tokenizeNormalized(it).size }
            .filter { it >= 2 }
            .distinct()
            .sortedDescending()

        for (windowSize in windowSizes) {
            if (tokens.size < windowSize) continue
            for (i in 0..tokens.size - windowSize) {
                val window = tokens.subList(i, i + windowSize)
                val windowText = window.joinToString(" ") { it.word }
                if (matchHypothesis(windowText, candidates) == null) {
                    continue
                }

                var maxWindowGap = 0f
                for (j in 0 until window.size - 1) {
                    val gap = window[j + 1].startSec - window[j].endSec
                    if (gap > maxWindowGap) maxWindowGap = gap
                }
                if (maxWindowGap > maxGap) {
                    bestRejection = "gap_too_large(gap=$maxWindowGap)"
                    continue
                }

                val totalDur = (window.last().endSec - window.first().startSec).coerceAtLeast(0f)
                if (totalDur < minTotalDur) {
                    bestRejection = "phrase_too_short(dur=$totalDur)"
                    continue
                }

                val minTokenConf = window.minOf { it.conf }
                if (minTokenConf < minWordConf) {
                    bestRejection = "word_low_conf(minConf=$minTokenConf)"
                    continue
                }

                val avgConf = window.map { it.conf }.average().toFloat()
                if (avgConf < minAvgConf) {
                    bestRejection = "avg_low_conf(avgConf=$avgConf)"
                    continue
                }

                return EnWakeCheckResult(
                    matched = true,
                    reason = "ok(isFinal=$isFinal,avgConf=$avgConf,minConf=$minTokenConf,dur=$totalDur)"
                )
            }
        }
        return EnWakeCheckResult(false, bestRejection)
    }

    /**
     * Filters free-form Vosk hypotheses collected during calibration down to safe,
     * multi-word phonetic variants that won't collide with bare single-word noise.
     */
    fun sanitizeLearnedVariants(
        isEnglish: Boolean,
        rawSamples: List<String>,
        maxCount: Int = 12
    ): List<String> {
        val minTokens = if (isEnglish) 2 else 2
        val minNormalizedLen = 7
        val counts = LinkedHashMap<String, Int>()
        val displayForm = LinkedHashMap<String, String>()

        for (raw in rawSamples) {
            val cleaned = raw
                .replace("[unk]", " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
            if (cleaned.isBlank()) continue
            val tokens = tokenizeNormalized(cleaned)
            if (tokens.size < minTokens || tokens.size > 5) continue
            val normalizedJoined = tokens.joinToString(" ")
            if (normalizedJoined.length < minNormalizedLen) continue

            if (isEnglish) {
                if (matchHypothesis(normalizedJoined, listOf(AssistantConfig.WAKE_PHRASE_EN)) != null) {
                    continue
                }
            } else {
                if (matchVnTroLyDau(normalizedJoined) != null) {
                    continue
                }
            }

            counts[normalizedJoined] = (counts[normalizedJoined] ?: 0) + 1
            displayForm.putIfAbsent(normalizedJoined, cleaned.lowercase())
        }

        return counts.entries
            .sortedByDescending { it.value }
            .take(maxCount)
            .mapNotNull { displayForm[it.key] }
    }

    fun buildGrammarJson(baseEntries: List<String>, extraVariants: List<String>): String {
        val merged = (baseEntries.filter { it != "[unk]" } + extraVariants.map { it.trim().lowercase() } + "[unk]")
            .filter { it.isNotBlank() }
            .distinct()
        return Json.encodeToString(merged)
    }

    fun extractJsonText(jsonStr: String, key: String): String {
        if (jsonStr.isBlank()) return ""
        return runCatching {
            val obj = json.parseToJsonElement(jsonStr).jsonObject
            val primitive = obj[key] as? JsonPrimitive ?: return@runCatching ""
            if (primitive.isString) primitive.content.trim() else ""
        }.getOrDefault("")
    }

    fun matchHypothesis(hypothesisText: String, phrases: List<String>): String? {
        if (hypothesisText.isBlank() || phrases.isEmpty()) return null
        val hypTokens = tokenizeNormalized(hypothesisText)
        if (hypTokens.isEmpty()) return null

        for (phrase in phrases) {
            val phraseTokens = tokenizeNormalized(phrase)
            if (phraseTokens.isEmpty()) continue
            if (containsTokenSublist(hypTokens, phraseTokens)) {
                return phrase
            }
        }
        return null
    }

    private fun tokenizeNormalized(text: String): List<String> {
        val normalized = VietnameseTextNormalizer.stripDiacritics(text)
        if (normalized.isBlank()) return emptyList()
        return normalized.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
    }

    private fun containsTokenSublist(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.size > haystack.size) return false
        val joinedNeedle = needle.joinToString(" ")
        val allowFuzzy = needle.size >= 2 && joinedNeedle.length >= 8
        val maxStart = haystack.size - needle.size
        for (start in 0..maxStart) {
            var exact = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    exact = false
                    break
                }
            }
            if (exact) return true

            if (allowFuzzy) {
                val window = haystack.subList(start, start + needle.size)
                val joinedWindow = window.joinToString(" ")
                if (levenshtein(joinedWindow, joinedNeedle) <= 1) {
                    return true
                }
            }
        }
        return false
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        if (kotlin.math.abs(a.length - b.length) > 1) return 2

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
