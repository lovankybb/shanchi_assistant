package com.shanchi.assistant.brain

import com.shanchi.assistant.core.model.PendingConfirmation
import com.shanchi.assistant.core.model.RiskLevel
import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.execution.ToolRegistry

sealed interface SafetyDecision {
    data object Allow : SafetyDecision
    data class RequireConfirmation(val confirmation: PendingConfirmation) : SafetyDecision
}

class SafetyGate(
    private val toolRegistry: ToolRegistry
) {
    fun evaluate(call: ToolCall): SafetyDecision {
        val tool = toolRegistry.get(call.toolName) ?: return SafetyDecision.Allow
        val risk = tool.resolveRiskLevel(call.args)
        if (risk == RiskLevel.HIGH) {
            val prompt = tool.describeConfirmation(call.args)
                ?: call.humanSummary
                ?: "Bạn có chắc muốn thực hiện ${call.toolName} không?"
            return SafetyDecision.RequireConfirmation(
                PendingConfirmation(toolCall = call, prompt = prompt)
            )
        }
        return SafetyDecision.Allow
    }
}
