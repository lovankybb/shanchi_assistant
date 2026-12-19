package com.shanchi.assistant.brain.memory

import com.shanchi.assistant.brain.llm.ConversationTurn
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.ConversationEntry
import com.shanchi.assistant.core.model.MemorySessionTimeout
import com.shanchi.assistant.core.model.ToolCall
import kotlinx.serialization.json.JsonPrimitive

data class ConversationContextSnapshot(
    val recentTurns: List<ConversationTurn> = emptyList(),
    val sessionSummary: String? = null
)

/**
 * Selects active-session conversation turns within token/character budgets and summarizes
 * earlier turns in the same session so the LLM understands follow-up references cleanly.
 */
class ConversationMemoryManager(
    private val maxRecentTurns: Int = DEFAULT_MAX_RECENT_TURNS,
    private val maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    private val maxSummaryChars: Int = DEFAULT_MAX_SUMMARY_CHARS
) {

    fun buildContext(
        historyNewestFirst: List<ConversationEntry>,
        nowMs: Long,
        config: AssistantConfig
    ): ConversationContextSnapshot {
        if (!config.conversationMemoryEnabled || historyNewestFirst.isEmpty()) {
            return ConversationContextSnapshot()
        }

        val timeoutMs = config.memorySessionTimeout.durationMs
        val isAlways = config.memorySessionTimeout == MemorySessionTimeout.ALWAYS

        val activeNewestFirst = mutableListOf<ConversationEntry>()
        var referenceTimeMs = nowMs

        for (entry in historyNewestFirst) {
            if (!entry.success) continue
            if (entry.userText.isBlank() || entry.assistantReply.isBlank()) continue

            if (!isAlways) {
                val gap = referenceTimeMs - entry.timestampMs
                if (gap > timeoutMs) {
                    break
                }
            }
            activeNewestFirst.add(entry)
            referenceTimeMs = entry.timestampMs
        }

        if (activeNewestFirst.isEmpty()) {
            return ConversationContextSnapshot()
        }

        val selectedNewestFirst = mutableListOf<ConversationEntry>()
        var usedChars = 0

        for (entry in activeNewestFirst) {
            if (selectedNewestFirst.size >= maxRecentTurns) break
            val turnChars = entry.userText.length +
                entry.assistantReply.length +
                (entry.actionSummary?.length ?: 0) + 24
            if (selectedNewestFirst.isNotEmpty() && usedChars + turnChars > maxContextChars) {
                break
            }
            selectedNewestFirst.add(entry)
            usedChars += turnChars
        }

        val olderSameSession = activeNewestFirst.drop(selectedNewestFirst.size)
        val sessionSummary = buildRollingSummary(olderSameSession.asReversed())

        val recentTurns = selectedNewestFirst
            .asReversed()
            .map { entry ->
                ConversationTurn(
                    userText = entry.userText.trim(),
                    assistantReply = entry.assistantReply.trim(),
                    actionSummary = entry.actionSummary?.takeIf { it.isNotBlank() },
                    timestampMs = entry.timestampMs
                )
            }

        return ConversationContextSnapshot(
            recentTurns = recentTurns,
            sessionSummary = sessionSummary
        )
    }

    private fun buildRollingSummary(olderTurnsChronological: List<ConversationEntry>): String? {
        if (olderTurnsChronological.isEmpty()) return null
        val builder = StringBuilder()
        for (entry in olderTurnsChronological) {
            val userShort = entry.userText.trim().take(60)
            val actionPart = entry.actionSummary?.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
            val replyShort = entry.assistantReply.trim().take(70)
            val line = "• \"$userShort\" ->$actionPart $replyShort"
            if (builder.isNotEmpty() && builder.length + line.length + 1 > maxSummaryChars) {
                break
            }
            if (builder.isNotEmpty()) builder.append(" | ")
            builder.append(line)
        }
        return builder.toString().ifBlank { null }
    }

    fun summarizeToolCalls(toolCalls: List<ToolCall>): String? {
        if (toolCalls.isEmpty()) return null
        return toolCalls.joinToString("; ") { call ->
            val argsPreview = call.args.entries.joinToString(", ") { (key, value) ->
                val rawVal = if (value is JsonPrimitive) value.content else value.toString()
                val shortVal = if (rawVal.length > 36) "${rawVal.take(33)}..." else rawVal
                "$key=$shortVal"
            }
            if (argsPreview.isBlank()) {
                call.toolName
            } else {
                "${call.toolName}($argsPreview)"
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_RECENT_TURNS = 8
        const val DEFAULT_MAX_CONTEXT_CHARS = 2_400
        const val DEFAULT_MAX_SUMMARY_CHARS = 520

        fun formatAssistantTurnContent(turn: ConversationTurn): String {
            val actionPrefix = turn.actionSummary?.takeIf { it.isNotBlank() }
                ?.let { "[Đã thực hiện: $it] " }
                .orEmpty()
            return "$actionPrefix${turn.assistantReply}".trim()
        }
    }
}
