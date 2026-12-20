package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import com.shanchi.assistant.core.model.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Answers information/search queries directly through the configured AI model
 * (using Gemini Google Search grounding when supported, with plain-model fallback)
 * instead of launching an external browser.
 */
class ModelSearchService(
    private val configProvider: suspend () -> AssistantConfig,
    private val geminiBaseUrl: String = GeminiHttpHelper.DEFAULT_BASE_URL,
    private val client: OkHttpClient = GeminiHttpHelper.sharedClient
) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(query: String, toolName: String = "web_search"): ToolResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return ToolResult(toolName, false, "Thiếu nội dung cần tra cứu ạ, Sếp.")
        }

        val config = configProvider()
        val nowIso = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val systemPrompt = buildSearchSystemPrompt(config.speechLanguage, nowIso)

        return when (config.providerType) {
            LlmProviderType.GEMINI -> searchWithGemini(config, cleanQuery, systemPrompt, toolName)
            LlmProviderType.OPENAI_COMPATIBLE -> searchWithOpenAi(config, cleanQuery, systemPrompt, toolName)
            LlmProviderType.LOCAL_ONLY -> ToolResult(
                toolName,
                false,
                "Chế độ Local không kết nối AI để tra cứu thông tin trực tiếp. Sếp bật Gemini hoặc OpenAI trong Cài đặt giúp em nhé."
            )
        }
    }

    private suspend fun searchWithGemini(
        config: AssistantConfig,
        query: String,
        systemPrompt: String,
        toolName: String
    ): ToolResult {
        val apiKey = config.geminiApiKey.trim()
        if (apiKey.isBlank()) {
            return ToolResult(toolName, false, "Sếp chưa nhập Gemini API Key để em tra cứu thông tin trực tiếp ạ.")
        }

        val groundedResult = withContext(Dispatchers.IO) {
            GeminiHttpHelper.executeGenerateContent(
                apiKey = apiKey,
                model = config.geminiModel,
                bodyJson = buildGeminiBody(systemPrompt, query, includeGoogleSearch = true),
                baseUrl = geminiBaseUrl,
                client = client
            )
        }

        val finalResult = if (groundedResult.isFailure && shouldRetryWithoutGrounding(groundedResult.exceptionOrNull())) {
            withContext(Dispatchers.IO) {
                GeminiHttpHelper.executeGenerateContent(
                    apiKey = apiKey,
                    model = config.geminiModel,
                    bodyJson = buildGeminiBody(systemPrompt, query, includeGoogleSearch = false),
                    baseUrl = geminiBaseUrl,
                    client = client
                )
            }
        } else {
            groundedResult
        }

        return finalResult.fold(
            onSuccess = { raw ->
                when (val parsed = GeminiLlmProvider.parseResponse(raw, json)) {
                    is LlmPlanResult.Success -> {
                        val reply = parsed.spokenReply?.trim().orEmpty()
                        if (reply.isNotBlank()) {
                            ToolResult(toolName, true, reply)
                        } else {
                            ToolResult(toolName, false, "Em chưa tìm được thông tin phù hợp cho '$query' ạ, Sếp.")
                        }
                    }
                    is LlmPlanResult.Failure -> ToolResult(toolName, false, parsed.userMessage)
                }
            },
            onFailure = { err ->
                ToolResult(toolName, false, err.message ?: "Không tra cứu được thông tin từ Gemini.")
            }
        )
    }

    private suspend fun searchWithOpenAi(
        config: AssistantConfig,
        query: String,
        systemPrompt: String,
        toolName: String
    ): ToolResult {
        val apiKey = config.openAiApiKey.trim()
        if (apiKey.isBlank()) {
            return ToolResult(toolName, false, "Sếp chưa nhập API Key cho OpenAI-compatible để em tra cứu thông tin ạ.")
        }

        val body = buildJsonObject {
            put("model", config.openAiModel.ifBlank { "gpt-4o-mini" })
            put("temperature", 0.3)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", query)
                })
            })
        }

        val res = withContext(Dispatchers.IO) {
            OpenAiCompatibleProvider.executeChatCompletions(
                baseUrl = config.openAiBaseUrl,
                apiKey = apiKey,
                bodyJson = body,
                client = client
            )
        }

        return res.fold(
            onSuccess = { raw ->
                when (val parsed = OpenAiCompatibleProvider.parseResponse(raw, json)) {
                    is LlmPlanResult.Success -> {
                        val reply = parsed.spokenReply?.trim().orEmpty()
                        if (reply.isNotBlank()) {
                            ToolResult(toolName, true, reply)
                        } else {
                            ToolResult(toolName, false, "Em chưa tìm được thông tin phù hợp cho '$query' ạ, Sếp.")
                        }
                    }
                    is LlmPlanResult.Failure -> ToolResult(toolName, false, parsed.userMessage)
                }
            },
            onFailure = { err ->
                ToolResult(toolName, false, err.message ?: "Không tra cứu được thông tin từ LLM.")
            }
        )
    }

    private fun shouldRetryWithoutGrounding(err: Throwable?): Boolean =
        err is GeminiHttpHelper.GeminiHttpException && err.code == 400

    private fun buildGeminiBody(
        systemPrompt: String,
        query: String,
        includeGoogleSearch: Boolean
    ): JsonObject = buildJsonObject {
        put("systemInstruction", buildJsonObject {
            put("parts", buildJsonArray {
                add(buildJsonObject { put("text", systemPrompt) })
            })
        })
        put("contents", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", query) })
                })
            })
        })
        if (includeGoogleSearch) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("googleSearch", buildJsonObject {})
                })
            })
        }
        put("generationConfig", buildJsonObject {
            put("temperature", 0.3)
        })
    }

    private fun buildSearchSystemPrompt(languageTag: String, nowIso: String): String {
        val isEnglish = languageTag.startsWith("en", ignoreCase = true)
        return if (isEnglish) {
            """
                You are Shanchi, a concise voice assistant.
                Address the user as "Boss" and refer to yourself as "Shanchi" or "I".
                Current time: $nowIso.
                Answer the search/information query directly in 2-4 clear spoken sentences using plain text (no markdown, no URLs).
                If you cannot verify real-time facts, state that briefly and honestly instead of telling the user to open a browser.
            """.trimIndent()
        } else {
            """
                Bạn là Shanchi, trợ lý giọng nói trả lời trực tiếp cho người dùng.
                Luôn xưng "em" và gọi người dùng là "Sếp".
                Thời điểm hiện tại: $nowIso.
                Hãy tổng hợp thông tin và trả lời ngắn gọn, tự nhiên trong 2-4 câu văn xuôi rõ ràng (không dùng markdown, không chèn link dài) để đọc thành tiếng mượt mà.
                Nếu thông tin cần dữ liệu thời gian thực mà không tra cứu được, hãy nói rõ ngắn gọn cho Sếp thay vì bảo Sếp tự mở trình duyệt.
            """.trimIndent()
        }
    }
}
