package com.shanchi.assistant.brain.llm

import android.util.Log
import com.shanchi.assistant.core.model.AssistantConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

object GeminiHttpHelper {

    private const val TAG = "ShanchiGemini"
    const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun executeGenerateContent(
        apiKey: String,
        model: String,
        bodyJson: JsonObject,
        baseUrl: String = DEFAULT_BASE_URL,
        client: OkHttpClient = sharedClient,
        fallbackToDefaultOn404: Boolean = true,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<String> {
        val primaryModel = AssistantConfig.normalizeGeminiModel(model)
        val firstAttempt = callModelOnce(apiKey, primaryModel, bodyJson, baseUrl, client, onCallCreated)
        if (firstAttempt.isSuccess || !fallbackToDefaultOn404) return firstAttempt

        val err = firstAttempt.exceptionOrNull()
        val isModelNotFound = err is GeminiHttpException && err.code == 404
        if (isModelNotFound && primaryModel != AssistantConfig.DEFAULT_GEMINI_MODEL) {
            Log.w(TAG, "Model $primaryModel returned 404, retrying with ${AssistantConfig.DEFAULT_GEMINI_MODEL}")
            return callModelOnce(
                apiKey,
                AssistantConfig.DEFAULT_GEMINI_MODEL,
                bodyJson,
                baseUrl,
                client,
                onCallCreated
            )
        }
        return firstAttempt
    }

    private fun callModelOnce(
        apiKey: String,
        model: String,
        bodyJson: JsonObject,
        baseUrl: String,
        client: OkHttpClient,
        onCallCreated: ((Call) -> Unit)?
    ): Result<String> {
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/${model}:generateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey.trim())
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            val call = client.newCall(request)
            onCallCreated?.invoke(call)
            call.execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiMsg = parseErrorMessage(raw)
                    Log.e(TAG, "HTTP ${response.code} for model=$model: ${apiMsg ?: raw.take(300)}")
                    val userHint = formatUserError(response.code, model, apiMsg)
                    return Result.failure(GeminiHttpException(response.code, userHint))
                }
                Result.success(raw)
            }
        } catch (_: IOException) {
            Result.failure(IOException("Không kết nối được tới Gemini API. Kiểm tra mạng giúp mình nhé."))
        }
    }

    suspend fun testConnection(apiKey: String, model: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Bạn chưa nhập Gemini API Key."))
        }
        val effectiveModel = AssistantConfig.normalizeGeminiModel(model)
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", "Trả lời đúng 1 từ: OK") })
                    })
                })
            })
            put("generationConfig", buildJsonObject { put("maxOutputTokens", 8) })
        }
        executeGenerateContent(cleanKey, effectiveModel, body).map {
            "Kết nối thành công tới $effectiveModel!"
        }
    }

    fun parseErrorMessage(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        return root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
    }

    fun formatUserError(code: Int, model: String, apiMsg: String?): String {
        val detail = apiMsg?.take(140)?.let { " ($it)" }.orEmpty()
        return when (code) {
            400 -> "Yêu cầu tới Gemini ($model) không hợp lệ$detail."
            401, 403 -> "Gemini API Key không hợp lệ hoặc chưa được bật quyền$detail."
            404 -> "Model '$model' không tồn tại hoặc đã ngừng hỗ trợ$detail."
            429 -> "Đã vượt giới hạn gọi Gemini API (429)$detail."
            else -> "Lỗi Gemini API (HTTP $code)$detail."
        }
    }

    class GeminiHttpException(val code: Int, message: String) : IOException(message)
}
