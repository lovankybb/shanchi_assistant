package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.brain.memory.ConversationMemoryManager
import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.ToolCall
import com.shanchi.assistant.execution.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class OpenAiCompatibleProvider(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val toolRegistry: ToolRegistry,
    private val client: OkHttpClient = defaultHttpClient()
) : LlmProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun plan(userText: String, context: LlmContext): LlmPlanResult {
        if (apiKey.isBlank()) {
            return LlmPlanResult.Failure("Bạn chưa nhập API Key cho provider OpenAI-compatible trong phần Cài đặt.")
        }

        val requestBodyJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", SystemPromptBuilder.build(context))
                })
                context.recentTurns.forEach { turn ->
                    val uText = turn.userText.trim()
                    val aText = ConversationMemoryManager.formatAssistantTurnContent(turn)
                    if (uText.isNotBlank() && aText.isNotBlank()) {
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", uText)
                        })
                        add(buildJsonObject {
                            put("role", "assistant")
                            put("content", aText)
                        })
                    }
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userText)
                })
            })
            put("tools", toolRegistry.toOpenAiToolsJson())
            put("tool_choice", "auto")
        }

        val url = resolveChatCompletionsUrl(baseUrl)

        return withContext(Dispatchers.IO) {
            executeChatCompletions(
                baseUrl = url,
                apiKey = apiKey,
                bodyJson = requestBodyJson,
                client = client
            ).fold(
                onSuccess = { body -> parseResponse(body, json) },
                onFailure = { err -> LlmPlanResult.Failure(err.message ?: "Lỗi gọi LLM API.") }
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

        fun resolveChatCompletionsUrl(baseUrl: String): String {
            val normalizedBase = baseUrl.trimEnd('/')
            return if (normalizedBase.endsWith("/chat/completions")) {
                normalizedBase
            } else {
                "$normalizedBase/chat/completions"
            }
        }

        fun executeChatCompletions(
            baseUrl: String,
            apiKey: String,
            bodyJson: kotlinx.serialization.json.JsonObject,
            client: OkHttpClient = defaultHttpClient()
        ): Result<String> {
            val url = resolveChatCompletionsUrl(baseUrl)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            return try {
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val hint = when (response.code) {
                            401, 403 -> "API Key không hợp lệ hoặc bị từ chối."
                            429 -> "Đã vượt giới hạn gọi API (429)."
                            else -> "Lỗi LLM API (HTTP ${response.code})."
                        }
                        return Result.failure(IllegalStateException(hint))
                    }
                    Result.success(body)
                }
            } catch (_: IOException) {
                Result.failure(IOException("Không kết nối được tới server LLM. Kiểm tra mạng hoặc Base URL nhé."))
            } catch (t: Throwable) {
                Result.failure(IllegalStateException("Lỗi xử lý phản hồi LLM: ${t.message ?: "không xác định"}."))
            }
        }

        fun parseResponse(rawJson: String, json: Json = Json { ignoreUnknownKeys = true }): LlmPlanResult {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return LlmPlanResult.Failure("Phản hồi LLM không phải JSON hợp lệ.")

            val message = root["choices"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject
                ?: return LlmPlanResult.Failure("Server LLM không trả về message.")

            val content = message["content"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }
            val toolCalls = mutableListOf<ToolCall>()

            message["tool_calls"]?.jsonArray?.forEach { tcElem ->
                val tc = runCatching { tcElem.jsonObject }.getOrNull() ?: return@forEach
                val fn = tc["function"]?.jsonObject ?: return@forEach
                val name = fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (name.isBlank()) return@forEach

                val rawArgs = fn["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val argsObj = runCatching {
                    if (rawArgs.isBlank()) buildJsonObject {} else json.parseToJsonElement(rawArgs).jsonObject
                }.getOrElse { buildJsonObject {} }

                toolCalls.add(
                    ToolCall(
                        toolName = name,
                        args = argsObj,
                        source = PlanSource.CLOUD_LLM
                    )
                )
            }

            return if (toolCalls.isEmpty() && content == null) {
                LlmPlanResult.Failure("Server LLM trả về nội dung trống.")
            } else {
                LlmPlanResult.Success(toolCalls = toolCalls, spokenReply = content)
            }
        }
    }
}
