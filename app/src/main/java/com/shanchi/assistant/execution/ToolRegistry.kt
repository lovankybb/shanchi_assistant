package com.shanchi.assistant.execution

import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.core.model.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ToolRegistry(tools: List<AssistantTool>) {
    private val toolMap: Map<String, AssistantTool> = tools.associateBy { it.name }

    fun allTools(): List<AssistantTool> = toolMap.values.toList()

    fun get(name: String): AssistantTool? = toolMap[name]

    suspend fun execute(call: ToolCall): ToolResult {
        val tool = toolMap[call.toolName]
            ?: return ToolResult(
                toolName = call.toolName,
                success = false,
                spokenMessage = "Mình chưa hỗ trợ tác vụ ${call.toolName}."
            )

        return try {
            tool.execute(call.args)
        } catch (t: Throwable) {
            ToolResult(
                toolName = call.toolName,
                success = false,
                spokenMessage = "Không thể thực hiện ${call.toolName}: ${t.message ?: "lỗi không xác định"}."
            )
        }
    }

    /** OpenAI function-calling schema format */
    fun toOpenAiToolsJson(): JsonArray = buildJsonArray {
        toolMap.values.forEach { tool ->
            add(
                buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.parametersSchema)
                    })
                }
            )
        }
    }

    /** Gemini functionDeclarations schema format */
    fun toGeminiFunctionDeclarationsJson(): JsonArray = buildJsonArray {
        toolMap.values.forEach { tool ->
            add(
                buildJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("parameters", tool.parametersSchema)
                }
            )
        }
    }
}
