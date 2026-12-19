package com.shanchi.assistant.brain

import java.text.Normalizer
import java.util.Locale

object VietnameseTextNormalizer {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val PUNCTUATION_REGEX = Regex("[,.!?;:\"'`~()\\[\\]{}]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val WORD_NUMBERS = mapOf(
        "khong" to 0,
        "mot" to 1,
        "hai" to 2,
        "ba" to 3,
        "bon" to 4,
        "tu" to 4,
        "nam" to 5,
        "lam" to 5,
        "sau" to 6,
        "bay" to 7,
        "tam" to 8,
        "chin" to 9,
        "muoi" to 10
    )

    fun normalize(raw: String): String =
        raw.lowercase(Locale.forLanguageTag("vi-VN"))
            .replace(PUNCTUATION_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    fun stripDiacritics(raw: String): String {
        val normalized = normalize(raw)
            .replace('đ', 'd')
            .replace('Đ', 'd')
        val decomposed = Normalizer.normalize(normalized, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Parses a number from a Vietnamese phrase (supports digits and simple Vietnamese words 0..100).
     */
    fun parseNumber(fragment: String): Int? {
        val ascii = stripDiacritics(fragment)
        Regex("\\d+").find(ascii)?.value?.toIntOrNull()?.let { return it }

        val tokens = ascii.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null

        // Pattern: "hai muoi lam", "ba muoi", "muoi lam"
        val muoiIndex = tokens.indexOf("muoi")
        if (muoiIndex >= 0) {
            val tens = if (muoiIndex == 0) {
                1
            } else {
                WORD_NUMBERS[tokens[muoiIndex - 1]]?.takeIf { it in 1..9 } ?: 1
            }
            val ones = tokens.getOrNull(muoiIndex + 1)?.let { WORD_NUMBERS[it] } ?: 0
            return tens * 10 + ones
        }

        val tramIndex = tokens.indexOf("tram")
        if (tramIndex >= 0 && tokens.getOrNull(tramIndex - 1) != "phan") {
            val hundreds = if (tramIndex == 0) 1 else (WORD_NUMBERS[tokens[tramIndex - 1]] ?: 1)
            return hundreds * 100
        }

        // Avoid misinterpreting Vietnamese negation "không" ("not") inside arbitrary sentences as 0.
        if (tokens == listOf("khong") || tokens == listOf("khong", "phan", "tram") || tokens == listOf("muc", "khong")) {
            return 0
        }

        for (token in tokens) {
            if (token == "khong") continue
            WORD_NUMBERS[token]?.let { return it }
        }
        return null
    }

    /**
     * Parses duration phrases in seconds:
     * e.g. "5 phút" -> 300, "1 tiếng rưỡi" -> 5400, "30 giây" -> 30, "nửa tiếng" -> 1800
     */
    fun parseDurationSeconds(phrase: String): Int? {
        val ascii = stripDiacritics(phrase)

        if (ascii.contains("nua tieng") || ascii.contains("nua gio")) {
            return 1800
        }

        var totalSeconds = 0
        var matched = false

        val hourMatch = Regex("(\\d+|mot|hai|ba|bon|nam|sau|bay|tam|chin|muoi)\\s*(tieng|gio)").find(ascii)
        if (hourMatch != null) {
            val value = parseNumber(hourMatch.groupValues[1]) ?: 0
            totalSeconds += value * 3600
            matched = true
            if (ascii.contains("ruoi")) {
                totalSeconds += 1800
            }
        }

        val minMatch = Regex("(\\d+|mot|hai|ba|bon|nam|sau|bay|tam|chin|muoi|hai muoi|ba muoi|bon muoi|nam muoi)\\s*(phut|p)\\b").find(ascii)
        if (minMatch != null) {
            val value = parseNumber(minMatch.groupValues[1]) ?: 0
            totalSeconds += value * 60
            matched = true
        }

        val secMatch = Regex("(\\d+|mot|hai|ba|bon|nam|sau|bay|tam|chin|muoi|hai muoi|ba muoi)\\s*(giay|s)\\b").find(ascii)
        if (secMatch != null) {
            val value = parseNumber(secMatch.groupValues[1]) ?: 0
            totalSeconds += value
            matched = true
        }

        return if (matched && totalSeconds > 0) totalSeconds else null
    }
}
