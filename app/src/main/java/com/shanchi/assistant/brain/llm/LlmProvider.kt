package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.core.model.ToolCall

data class LlmContext(
    val currentTimeIso: String,
    val installedAppNames: List<String>,
    val accessibilityConnected: Boolean,
    val writeSettingsGranted: Boolean,
    val callPhoneGranted: Boolean,
    val languageTag: String
)

sealed interface LlmPlanResult {
    data class Success(
        val toolCalls: List<ToolCall>,
        val spokenReply: String? = null
    ) : LlmPlanResult

    data class Failure(val userMessage: String) : LlmPlanResult
}

interface LlmProvider {
    suspend fun plan(
        userText: String,
        context: LlmContext
    ): LlmPlanResult
}
