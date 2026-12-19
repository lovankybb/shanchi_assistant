package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.execution.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmResponseParserTest {

    @Test
    fun parsesGeminiFunctionCallAndText() {
        val raw = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "Mình tắt đèn pin và mở máy ảnh nhé." },
                      { "functionCall": { "name": "toggle_flashlight", "args": { "enabled": false } } },
                      { "functionCall": { "name": "open_app", "args": { "query": "camera" } } }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = GeminiLlmProvider.parseResponse(raw)
        assertTrue(result is LlmPlanResult.Success)
        val ok = result as LlmPlanResult.Success
        assertEquals(2, ok.toolCalls.size)
        assertEquals("toggle_flashlight", ok.toolCalls[0].toolName)
        assertEquals(false, ok.toolCalls[0].args["enabled"]?.jsonPrimitive?.boolean)
        assertEquals("open_app", ok.toolCalls[1].toolName)
        assertEquals("camera", ok.toolCalls[1].args["query"]?.jsonPrimitive?.content)
        assertEquals("Mình tắt đèn pin và mở máy ảnh nhé.", ok.spokenReply)
    }

    @Test
    fun parsesOpenAiToolCalls() {
        val raw = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": null,
                    "tool_calls": [
                      {
                        "id": "call_1",
                        "type": "function",
                        "function": {
                          "name": "web_search",
                          "arguments": "{\"query\":\"lập trình Kotlin\"}"
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = OpenAiCompatibleProvider.parseResponse(raw)
        assertTrue(result is LlmPlanResult.Success)
        val ok = result as LlmPlanResult.Success
        assertEquals(1, ok.toolCalls.size)
        assertEquals("web_search", ok.toolCalls[0].toolName)
        assertEquals("lập trình Kotlin", ok.toolCalls[0].args["query"]?.jsonPrimitive?.content)
    }

    @Test
    fun handlesMalformedJsonGracefully() {
        assertTrue(GeminiLlmProvider.parseResponse("{not-json") is LlmPlanResult.Failure)
        assertTrue(OpenAiCompatibleProvider.parseResponse("{}") is LlmPlanResult.Failure)
    }

    @Test
    fun uppercasesGeminiSchemaTypes() {
        val raw = """
            {
              "type": "object",
              "properties": {
                "query": { "type": "string" }
              }
            }
        """.trimIndent()
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(raw)
        val converted = GeminiLlmProvider.toGeminiSchema(parsed).toString()
        assertTrue(converted.contains("\"OBJECT\""))
        assertTrue(converted.contains("\"STRING\""))
    }

    @Test
    fun migratesLegacyGeminiModelsTo25Flash() {
        assertEquals("gemini-2.5-flash", AssistantConfig.normalizeGeminiModel("gemini-2.0-flash"))
        assertEquals("gemini-2.5-flash", AssistantConfig.normalizeGeminiModel("gemini-1.5-flash"))
        assertEquals("gemini-2.5-flash", AssistantConfig.normalizeGeminiModel(""))
        assertEquals("gemini-2.5-pro", AssistantConfig.normalizeGeminiModel("gemini-2.5-pro"))
    }

    @Test
    fun sendsApiKeyInHeaderAndRetriesOn404Model() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":404,"message":"models/custom-old is not found"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""")
        )
        server.start()
        try {
            val result = GeminiHttpHelper.executeGenerateContent(
                apiKey = "AQ.test-key-123",
                model = "custom-old",
                bodyJson = kotlinx.serialization.json.buildJsonObject {},
                baseUrl = server.url("/").toString().trimEnd('/')
            )
            assertTrue(result.isSuccess)
            val firstReq = server.takeRequest()
            assertEquals("AQ.test-key-123", firstReq.getHeader("x-goog-api-key"))
            assertTrue(firstReq.path!!.contains("models/custom-old:generateContent"))
            assertTrue(firstReq.requestUrl?.queryParameter("key") == null)

            val retryReq = server.takeRequest()
            assertTrue(retryReq.path!!.contains("models/gemini-2.5-flash:generateContent"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun geminiProviderIncludesMultiTurnConversationContext() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"candidates":[{"content":{"parts":[{"text":"Đã tắt đèn pin."}]}}]}""")
        )
        server.start()
        try {
            val provider = GeminiLlmProvider(
                apiKey = "test-key",
                model = "gemini-2.5-flash",
                toolRegistry = ToolRegistry(emptyList()),
                baseUrl = server.url("/").toString().trimEnd('/')
            )
            val context = LlmContext(
                currentTimeIso = "2026-12-20T03:15:00+07:00",
                installedAppNames = listOf("YouTube"),
                accessibilityConnected = true,
                writeSettingsGranted = true,
                callPhoneGranted = true,
                languageTag = "vi-VN",
                recentTurns = listOf(
                    ConversationTurn(
                        userText = "Bật đèn pin",
                        assistantReply = "Đã bật đèn pin.",
                        actionSummary = "toggle_flashlight(enabled=true)"
                    )
                ),
                sessionSummary = "Đã mở YouTube trước đó"
            )

            val res = provider.plan("Tắt nó đi", context)
            assertTrue(res is LlmPlanResult.Success)

            val reqBody = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val contents = reqBody["contents"]!!.jsonArray
            assertEquals(3, contents.size)
            assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("Bật đèn pin", contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
            assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)
            val modelText = contents[1].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertTrue(modelText.contains("toggle_flashlight(enabled=true)"))
            assertEquals("user", contents[2].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("Tắt nó đi", contents[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
            val sysText = reqBody["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertTrue(sysText.contains("Đã mở YouTube trước đó"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun openAiProviderIncludesMultiTurnConversationContext() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"role":"assistant","content":"Mình tăng thêm nhé."}}]}""")
        )
        server.start()
        try {
            val provider = OpenAiCompatibleProvider(
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-test",
                model = "gpt-4o-mini",
                toolRegistry = ToolRegistry(emptyList())
            )
            val context = LlmContext(
                currentTimeIso = "2026-12-20T03:15:00+07:00",
                installedAppNames = emptyList(),
                accessibilityConnected = false,
                writeSettingsGranted = false,
                callPhoneGranted = false,
                languageTag = "vi-VN",
                recentTurns = listOf(
                    ConversationTurn(
                        userText = "Tăng âm lượng",
                        assistantReply = "Đã tăng âm lượng.",
                        actionSummary = "adjust_volume(action=up)"
                    )
                )
            )

            val res = provider.plan("Tăng thêm nữa", context)
            assertTrue(res is LlmPlanResult.Success)

            val reqBody = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val messages = reqBody["messages"]!!.jsonArray
            assertEquals(4, messages.size)
            assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("Tăng âm lượng", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
            assertEquals("assistant", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
            assertTrue(messages[2].jsonObject["content"]!!.jsonPrimitive.content.contains("adjust_volume(action=up)"))
            assertEquals("user", messages[3].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("Tăng thêm nữa", messages[3].jsonObject["content"]!!.jsonPrimitive.content)
        } finally {
            server.shutdown()
        }
    }
}
