package com.shanchi.assistant.voice.wakeword

import com.shanchi.assistant.brain.VietnameseTextNormalizer
import com.shanchi.assistant.core.model.AssistantConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

object WakePhraseMatcher {

    val FIXED_WAKE_PHRASES: List<String> = AssistantConfig.FIXED_WAKE_PHRASES

    private val PHRASE_SPLIT_REGEX = Regex("[,\\n]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val json = Json { ignoreUnknownKeys = true }

    fun parsePhrases(raw: String): List<String> =
        raw.split(PHRASE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

    fun matchFixedWakePhrase(hypothesisText: String): String? =
        matchHypothesis(hypothesisText, FIXED_WAKE_PHRASES)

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
