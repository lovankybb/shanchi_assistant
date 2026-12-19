package com.shanchi.assistant.execution

import com.shanchi.assistant.core.model.RiskLevel
import com.shanchi.assistant.core.model.ToolResult
import kotlinx.serialization.json.JsonObject

interface AssistantTool {
    val name: String
    val description: String
    val parametersSchema: JsonObject
    val defaultRiskLevel: RiskLevel

    fun resolveRiskLevel(args: JsonObject): RiskLevel = defaultRiskLevel

    fun describeConfirmation(args: JsonObject): String? = null

    suspend fun execute(args: JsonObject): ToolResult
}
