package com.shanchi.assistant.voice

import kotlinx.coroutines.flow.StateFlow

interface TextToSpeechEngine {
    val isReady: StateFlow<Boolean>
    val isVietnameseAvailable: StateFlow<Boolean>
    val lastError: StateFlow<String?>
    suspend fun speak(text: String, languageTag: String = "vi-VN"): Boolean
    fun stop()
    fun release()
}

object SpeechTextFormatter {

    fun sanitizeForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            // Convert markdown links [text](url) -> text
            .replace(Regex("""\[([^\]\n]+)\]\(([^)\n]+)\)"""), "$1")
            // Strip fenced code markers
            .replace(Regex("""```[a-zA-Z0-9_-]*"""), "")
            // Strip markdown headings & list bullets at line start
            .replace(Regex("""(?m)^\s{0,3}(#{1,6}|[-*•])\s+"""), "")
            // Strip inline formatting symbols
            .replace("**", "")
            .replace("__", "")
            .replace("~~", "")
            .replace("`", "")
            .replace("*", "")
            // Turn line breaks into natural pauses
            .replace(Regex("""\s*\n+\s*"""), ". ")
            .replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""\.\s*\."""), ".")
            .trim()
    }

    fun chunkForTts(text: String, maxLength: Int = 3_500): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxLength) return listOf(clean)

        val chunks = mutableListOf<String>()
        var remaining = clean
        while (remaining.length > maxLength) {
            val window = remaining.substring(0, maxLength)
            val splitAt = maxOf(
                window.lastIndexOf(". "),
                window.lastIndexOf("! "),
                window.lastIndexOf("? "),
                window.lastIndexOf("; "),
                window.lastIndexOf(", ")
            ).let { punct ->
                if (punct >= maxLength / 3) punct + 1 else window.lastIndexOf(' ')
            }.let { idx ->
                if (idx > 0) idx else maxLength
            }
            chunks.add(remaining.substring(0, splitAt).trim())
            remaining = remaining.substring(splitAt).trim()
        }
        if (remaining.isNotEmpty()) {
            chunks.add(remaining)
        }
        return chunks.filter { it.isNotBlank() }
    }
}
