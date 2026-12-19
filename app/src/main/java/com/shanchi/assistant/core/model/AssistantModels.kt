package com.shanchi.assistant.core.model

import kotlinx.serialization.json.JsonObject

enum class RiskLevel {
    LOW,
    MEDIUM,
    HIGH
}

enum class PlanSource {
    LOCAL_ROUTER,
    CLOUD_LLM
}

enum class LlmProviderType(val label: String) {
    GEMINI("Gemini API"),
    OPENAI_COMPATIBLE("OpenAI-compatible (OpenAI / Groq / Ollama)"),
    LOCAL_ONLY("Chỉ chạy Local (Offline)")
}

enum class SttMode(val label: String) {
    AUTO("Tự động (Ưu tiên Google STT, fallback Cloud Audio)"),
    SYSTEM("Hệ thống (Android SpeechRecognizer)"),
    CLOUD_AUDIO("Thu âm trực tiếp → Cloud STT (Gemini / Whisper)")
}

data class ToolCall(
    val toolName: String,
    val args: JsonObject,
    val source: PlanSource,
    val humanSummary: String? = null
)

data class ToolResult(
    val toolName: String,
    val success: Boolean,
    val spokenMessage: String,
    val data: JsonObject? = null
)

data class PendingConfirmation(
    val toolCall: ToolCall,
    val prompt: String
)

sealed interface AssistantState {
    data object Idle : AssistantState
    data class Listening(val partialText: String = "") : AssistantState
    data class Thinking(val transcript: String) : AssistantState
    data class AwaitingConfirmation(
        val transcript: String,
        val confirmation: PendingConfirmation
    ) : AssistantState
    data class Executing(val transcript: String, val toolName: String) : AssistantState
    data class Speaking(val text: String) : AssistantState
    data class Error(val message: String) : AssistantState
}

data class ConversationEntry(
    val id: Long,
    val timestampMs: Long,
    val userText: String,
    val assistantReply: String,
    val source: PlanSource? = null,
    val toolNames: List<String> = emptyList(),
    val success: Boolean = true
)

data class AssistantConfig(
    val providerType: LlmProviderType = LlmProviderType.GEMINI,
    val geminiApiKey: String = "",
    val geminiModel: String = DEFAULT_GEMINI_MODEL,
    val openAiBaseUrl: String = "https://api.openai.com/v1",
    val openAiApiKey: String = "",
    val openAiModel: String = "gpt-4o-mini",
    val speechLanguage: String = "vi-VN",
    val sttMode: SttMode = SttMode.AUTO,
    val ttsEnabled: Boolean = true,
    val preferLocalRouter: Boolean = true
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"

        fun normalizeGeminiModel(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return DEFAULT_GEMINI_MODEL
            val legacyPrefixes = listOf("gemini-2.0-flash", "gemini-1.5-")
            return if (legacyPrefixes.any { trimmed.startsWith(it, ignoreCase = true) }) {
                DEFAULT_GEMINI_MODEL
            } else {
                trimmed
            }
        }
    }
}
