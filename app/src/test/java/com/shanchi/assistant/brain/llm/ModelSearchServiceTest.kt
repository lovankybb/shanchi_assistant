package com.shanchi.assistant.brain.llm

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSearchServiceTest {

    @Test
    fun geminiSearch_usesGoogleSearchGroundingAndReturnsModelAnswer() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              { "text": "Dạ Hà Nội hôm nay trời mát, khoảng 22 độ C ạ, Sếp." }
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val service = ModelSearchService(
                configProvider = {
                    AssistantConfig(
                        providerType = LlmProviderType.GEMINI,
                        geminiApiKey = "test-gemini-key",
                        geminiModel = "gemini-2.5-flash"
                    )
                },
                geminiBaseUrl = server.url("/").toString().trimEnd('/')
            )

            val result = service.search("thời tiết Hà Nội hôm nay")
            assertTrue(result.success)
            assertEquals("web_search", result.toolName)
            assertEquals("Dạ Hà Nội hôm nay trời mát, khoảng 22 độ C ạ, Sếp.", result.spokenMessage)

            val req = server.takeRequest()
            assertEquals("test-gemini-key", req.getHeader("x-goog-api-key"))
            val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
            val tools = body["tools"]!!.jsonArray
            assertEquals(1, tools.size)
            assertTrue(tools[0].jsonObject.containsKey("googleSearch"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun geminiSearch_retriesWithoutGroundingWhenEndpointReturns400() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"Search grounding is not supported"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              { "text": "Dạ Kotlin là ngôn ngữ lập trình hiện đại chạy trên JVM ạ, Sếp." }
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val service = ModelSearchService(
                configProvider = {
                    AssistantConfig(
                        providerType = LlmProviderType.GEMINI,
                        geminiApiKey = "test-gemini-key",
                        geminiModel = "gemini-2.5-flash"
                    )
                },
                geminiBaseUrl = server.url("/").toString().trimEnd('/')
            )

            val result = service.search("Kotlin là gì")
            assertTrue(result.success)
            assertTrue(result.spokenMessage.contains("Kotlin"))

            val firstReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertTrue(firstReq.containsKey("tools"))

            val retryReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertNull(retryReq["tools"])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun openAiSearch_queriesChatCompletionsDirectly() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "Dạ thủ đô của Nhật Bản là Tokyo ạ, Sếp."
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val service = ModelSearchService(
                configProvider = {
                    AssistantConfig(
                        providerType = LlmProviderType.OPENAI_COMPATIBLE,
                        openAiBaseUrl = server.url("/v1").toString(),
                        openAiApiKey = "sk-test",
                        openAiModel = "gpt-4o-mini"
                    )
                }
            )

            val result = service.search("thủ đô Nhật Bản")
            assertTrue(result.success)
            assertEquals("Dạ thủ đô của Nhật Bản là Tokyo ạ, Sếp.", result.spokenMessage)

            val req = server.takeRequest()
            assertEquals("Bearer sk-test", req.getHeader("Authorization"))
            val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
            assertEquals("gpt-4o-mini", body["model"]!!.jsonPrimitive.content)
            assertNull(body["tools"])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun localOnlyOrMissingKey_returnsHelpfulErrorWithoutBrowser() = runBlocking {
        val localService = ModelSearchService(
            configProvider = { AssistantConfig(providerType = LlmProviderType.LOCAL_ONLY) }
        )
        val localRes = localService.search("giá vàng hôm nay")
        assertFalse(localRes.success)
        assertTrue(localRes.spokenMessage.contains("Local"))

        val missingKeyService = ModelSearchService(
            configProvider = { AssistantConfig(providerType = LlmProviderType.GEMINI, geminiApiKey = "") }
        )
        val keyRes = missingKeyService.search("giá vàng hôm nay")
        assertFalse(keyRes.success)
        assertTrue(keyRes.spokenMessage.contains("API Key"))
    }
}
