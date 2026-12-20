package com.shanchi.assistant.core.model

import kotlinx.serialization.Serializable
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

enum class TtsMode(val label: String) {
    AUTO("Tự động (Ưu tiên Hệ thống, fallback Cloud TTS)"),
    SYSTEM("Hệ thống (Android TTS)"),
    CLOUD("Cloud TTS (Gemini / OpenAI)")
}

enum class WakeWordModelMode(val label: String) {
    AUTO("Tự động (dùng tất cả model đã tải)"),
    VIETNAMESE("Chỉ Tiếng Việt (~32 MB)"),
    ENGLISH("Chỉ English (~40 MB)"),
    BILINGUAL("Song ngữ Việt + Anh (~72 MB)")
}

enum class BubbleStyle(val label: String) {
    CORGI("Corgi sống động"),
    PENGUIN("Chim cánh cụt"),
    RABBIT("Thỏ bông"),
    IGUANA("Kỳ nhông hồng"),
    SIRI_ORB("Quả cầu ánh sáng")
}

enum class BubbleDisplayMode(val label: String, val description: String) {
    DEFAULT(
        "Mặc định",
        "Ẩn khi chờ, hiện giữa đáy màn hình kèm làm mờ nền khi được đánh thức"
    ),
    BUBBLE(
        "Bong bóng",
        "Nổi sát cạnh ngoài ứng dụng, kéo thả tự bám cạnh, tùy chỉnh kích thước"
    ),
    LIVELY(
        "Sống động",
        "Linh vật 3D đi lại ở đầu màn hình (ngang & dọc), tự dừng lại khi trò chuyện"
    )
}

enum class MemorySessionTimeout(val label: String, val durationMs: Long) {
    MINUTES_15("15 phút", 15 * 60_000L),
    HOUR_1("1 giờ", 60 * 60_000L),
    ALWAYS("Luôn nhớ", Long.MAX_VALUE)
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

@Serializable
data class ConversationEntry(
    val id: Long,
    val timestampMs: Long,
    val userText: String,
    val assistantReply: String,
    val source: PlanSource? = null,
    val toolNames: List<String> = emptyList(),
    val success: Boolean = true,
    val actionSummary: String? = null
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
    val ttsMode: TtsMode = TtsMode.AUTO,
    val cloudTtsVoice: String = DEFAULT_CLOUD_TTS_VOICE,
    val preferLocalRouter: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val wakeWordBackgroundEnabled: Boolean = true,
    val wakeWordModelMode: WakeWordModelMode = WakeWordModelMode.AUTO,
    val wakeWordBeepEnabled: Boolean = true,
    val commandSilenceTimeoutMs: Long = DEFAULT_COMMAND_SILENCE_MS,
    val commandMaxDurationMs: Long = DEFAULT_COMMAND_MAX_DURATION_MS,
    val commandNoSpeechTimeoutMs: Long = DEFAULT_COMMAND_NO_SPEECH_MS,
    val bubbleStyle: BubbleStyle = BubbleStyle.CORGI,
    val bubbleDisplayMode: BubbleDisplayMode = BubbleDisplayMode.DEFAULT,
    val bubbleSizeScale: Float = DEFAULT_BUBBLE_SIZE_SCALE,
    val conversationMemoryEnabled: Boolean = true,
    val memorySessionTimeout: MemorySessionTimeout = MemorySessionTimeout.MINUTES_15,
    val continuousFollowUpEnabled: Boolean = true,
    val customVnWakeVariants: List<String> = emptyList(),
    val customEnWakeVariants: List<String> = emptyList(),
    val wakeMinAudioPeak: Int = DEFAULT_WAKE_MIN_AUDIO_PEAK
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val DEFAULT_CLOUD_TTS_VOICE = "Kore"
        val CLOUD_TTS_VOICES = listOf("Kore", "Aoede", "Puck", "Charon", "Zephyr")
        const val WAKE_PHRASE_VI = "trợ lý đâu"
        const val WAKE_PHRASE_EN = "hey assistant"
        val FIXED_WAKE_PHRASES = listOf(WAKE_PHRASE_VI, WAKE_PHRASE_EN)
        const val DEFAULT_COMMAND_SILENCE_MS = 1_800L
        const val DEFAULT_COMMAND_MAX_DURATION_MS = 15_000L
        const val DEFAULT_COMMAND_NO_SPEECH_MS = 5_000L
        const val DEFAULT_WAKE_MIN_AUDIO_PEAK = 250
        const val MIN_BUBBLE_SIZE_SCALE = 0.30f
        const val MAX_BUBBLE_SIZE_SCALE = 1.00f
        const val DEFAULT_BUBBLE_SIZE_SCALE = 0.67f

        fun clampSilenceTimeoutMs(value: Long): Long = value.coerceIn(1_000L, 4_000L)
        fun clampMaxDurationMs(value: Long): Long = value.coerceIn(5_000L, 30_000L)
        fun clampNoSpeechTimeoutMs(value: Long): Long = value.coerceIn(3_000L, 10_000L)
        fun clampWakeMinAudioPeak(value: Int): Int = value.coerceIn(100, 3_000)
        fun clampBubbleSizeScale(value: Float): Float =
            value.coerceIn(MIN_BUBBLE_SIZE_SCALE, MAX_BUBBLE_SIZE_SCALE)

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
