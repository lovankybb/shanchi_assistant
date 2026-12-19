package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.brain.memory.ConversationMemoryManager
import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.execution.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

class GeminiLlmProvider(
    private val apiKey: String,
    private val model: String,
    private val toolRegistry: ToolRegistry,
    private val baseUrl: String = GeminiHttpHelper.DEFAULT_BASE_URL,
    private val client: OkHttpClient = GeminiHttpHelper.sharedClient
) : LlmProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun plan(userText: String, context: LlmContext): LlmPlanResult {
        if (apiKey.isBlank()) {
            return LlmPlanResult.Failure("Bạn chưa nhập Gemini API Key trong phần Cài đặt.")
        }

        val requestBodyJson = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", SystemPromptBuilder.build(context)) })
                })
            })
            put("contents", buildJsonArray {
                context.recentTurns.forEach { turn ->
                    val uText = turn.userText.trim()
                    val mText = ConversationMemoryManager.formatAssistantTurnContent(turn)
                    if (uText.isNotBlank() && mText.isNotBlank()) {
                        add(buildJsonObject {
                            put("role", "user")
                            put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", uText) })
                            })
                        })
                        add(buildJsonObject {
                            put("role", "model")
                            put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", mText) })
                            })
                        })
                    }
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", userText) })
                    })
                })
            })
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildGeminiFunctionDeclarations())
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.2)
            })
        }

        return withContext(Dispatchers.IO) {
            GeminiHttpHelper.executeGenerateContent(
                apiKey = apiKey,
                model = model,
                bodyJson = requestBodyJson,
                baseUrl = baseUrl,
                client = client
            ).fold(
                onSuccess = { body -> parseResponse(body, json) },
                onFailure = { err -> LlmPlanResult.Failure(err.message ?: "Lỗi gọi Gemini API.") }
            )
        }
    }

    private fun buildGeminiFunctionDeclarations(): JsonArray = buildJsonArray {
        toolRegistry.allTools().forEach { tool ->
            add(buildJsonObject {
                put("name", tool.name)
                put("description", tool.description)
                put("parameters", toGeminiSchema(tool.parametersSchema))
            })
        }
    }

    companion object {
        fun toGeminiSchema(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> buildJsonObject {
                element.forEach { (key, value) ->
                    if (key == "type" && value is JsonPrimitive && value.isString) {
                        put(key, value.content.uppercase())
                    } else {
                        put(key, toGeminiSchema(value))
                    }
                }
            }
            is JsonArray -> buildJsonArray { element.forEach { add(toGeminiSchema(it)) } }
            else -> element
        }

        fun parseResponse(rawJson: String, json: Json = Json { ignoreUnknownKeys = true }): LlmPlanResult {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return LlmPlanResult.Failure("Phản hồi Gemini không phải JSON hợp lệ.")

            val candidates = root["candidates"]?.jsonArray
            val firstCandidate = candidates?.firstOrNull()?.jsonObject
                ?: return LlmPlanResult.Failure("Gemini không trả về kết quả nào.")

            val parts = firstCandidate["content"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()
            val toolCalls = mutableListOf<ToolCall>()
            val textParts = mutableListOf<String>()

            for (partElement in parts) {
                val part = runCatching { partElement.jsonObject }.getOrNull() ?: continue
                part["functionCall"]?.let { fcElem ->
                    val fc = runCatching { fcElem.jsonObject }.getOrNull()
                    val name = fc?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.isNotBlank()) {
                        val args = fc?.get("args")
                            ?.let { runCatching { it.jsonObject }.getOrNull() }
                            ?: buildJsonObject {}
                        toolCalls.add(
                            ToolCall(
                                toolName = name,
                                args = args,
                                source = PlanSource.CLOUD_LLM
                            )
                        )
                    }
                }
                part["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let {
                    textParts.add(it)
                }
            }

            val spokenReply = textParts.joinToString(" ").ifBlank { null }
            return if (toolCalls.isEmpty() && spokenReply == null) {
                LlmPlanResult.Failure("Gemini trả về nội dung trống.")
            } else {
                LlmPlanResult.Success(toolCalls = toolCalls, spokenReply = spokenReply)
            }
        }
    }
}
