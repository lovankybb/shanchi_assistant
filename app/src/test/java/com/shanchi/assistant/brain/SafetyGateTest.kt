package com.shanchi.assistant.brain

import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.RiskLevel
import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.core.model.ToolResult
import com.shanchi.assistant.execution.AssistantTool
import com.shanchi.assistant.execution.ToolRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    private val registry = ToolRegistry(
        listOf(
            object : AssistantTool {
                override val name = "open_app"
                override val description = "Open app"
                override val parametersSchema = buildJsonObject {}
                override val defaultRiskLevel = RiskLevel.LOW
                override suspend fun execute(args: JsonObject) = ToolResult(name, true, "ok")
            },
            object : AssistantTool {
                override val name = "dial_phone"
                override val description = "Dial phone"
                override val parametersSchema = buildJsonObject {}
                override val defaultRiskLevel = RiskLevel.MEDIUM
                override fun resolveRiskLevel(args: JsonObject): RiskLevel =
                    if (args["directCall"]?.jsonPrimitive?.booleanOrNull == true) RiskLevel.HIGH else RiskLevel.MEDIUM
                override fun describeConfirmation(args: JsonObject) = "Xác nhận gọi?"
                override suspend fun execute(args: JsonObject) = ToolResult(name, true, "ok")
            }
        )
    )

    private val gate = SafetyGate(registry)

    @Test
    fun lowRiskToolIsAllowedImmediately() {
        val call = ToolCall("open_app", buildJsonObject { put("query", "YouTube") }, PlanSource.LOCAL_ROUTER)
        assertTrue(gate.evaluate(call) is SafetyDecision.Allow)
    }

    @Test
    fun dialWithoutDirectCallIsAllowed() {
        val call = ToolCall(
            "dial_phone",
            buildJsonObject {
                put("phoneNumber", "0901234567")
                put("directCall", false)
            },
            PlanSource.CLOUD_LLM
        )
        assertTrue(gate.evaluate(call) is SafetyDecision.Allow)
    }

    @Test
    fun directCallRequiresConfirmation() {
        val call = ToolCall(
            "dial_phone",
            buildJsonObject {
                put("phoneNumber", "0901234567")
                put("directCall", true)
            },
            PlanSource.CLOUD_LLM
        )
        assertTrue(gate.evaluate(call) is SafetyDecision.RequireConfirmation)
    }
}
