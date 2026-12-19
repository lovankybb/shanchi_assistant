package com.shanchi.assistant.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Base64
import android.util.Log
import com.shanchi.assistant.brain.llm.GeminiHttpHelper
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException

class CloudAudioSttEngine(
    private val context: Context,
    private val configProvider: suspend () -> AssistantConfig,
    private val client: OkHttpClient = GeminiHttpHelper.sharedClient
) : SpeechToTextEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<VoiceListeningState>(VoiceListeningState.Idle)
    override val state: StateFlow<VoiceListeningState> = _state.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    override val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startJob: Job? = null
    private var monitorJob: Job? = null
    private var transcribeJob: Job? = null
    private var activeLanguage: String = "vi-VN"

    @Volatile
    private var isRecording: Boolean = false

    override fun isAvailable(): Boolean = true

    override fun startListening(languageTag: String) {
        activeLanguage = languageTag
        cancel()

        startJob = scope.launch {
            val config = configProvider()
            val hasGeminiKey = config.geminiApiKey.isNotBlank()
            val hasOpenAiKey = config.openAiApiKey.isNotBlank()
            if (!hasGeminiKey && !hasOpenAiKey) {
                _state.value = VoiceListeningState.Error(
                    code = -10,
                    userMessage = "Máy không có Google STT khả dụng. Hãy nhập Gemini API Key hoặc OpenAI/Groq Key trong Cài đặt để bật thu âm giọng nói."
                )
                return@launch
            }

            beginRecording(config)
        }
    }

    override fun stopListening() {
        if (!isRecording) return
        finishRecordingAndTranscribe()
    }

    override fun cancel() {
        startJob?.cancel()
        startJob = null
        monitorJob?.cancel()
        monitorJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        stopAndReleaseRecorder()
        outputFile?.delete()
        outputFile = null
        isRecording = false
        _audioLevel.value = 0f
        _state.value = VoiceListeningState.Idle
    }

    override fun release() {
        cancel()
    }

    private fun beginRecording(config: AssistantConfig) {
        val file = File(context.cacheDir, "shanchi_voice_${System.currentTimeMillis()}.m4a")
        val mediaRecorder = createMediaRecorder().apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(64_000)
            setAudioSamplingRate(16_000)
            setOutputFile(file.absolutePath)
        }

        val started = runCatching {
            mediaRecorder.prepare()
            mediaRecorder.start()
        }.onFailure { err ->
            Log.e(TAG, "Failed to start MediaRecorder", err)
            runCatching { mediaRecorder.release() }
            file.delete()
        }.isSuccess

        if (!started) {
            _state.value = VoiceListeningState.Error(
                code = -11,
                userMessage = "Không thể mở micro để thu âm."
            )
            return
        }

        recorder = mediaRecorder
        outputFile = file
        isRecording = true
        _state.value = VoiceListeningState.PartialResult("Đang thu âm... (tự gửi khi ngừng nói)")
        Log.i(TAG, "CloudAudioSttEngine started recording -> ${file.name}")

        // Auto-stop on no-speech timeout, after silence once user has spoken, or after max duration.
        monitorJob = scope.launch {
            val startMs = System.currentTimeMillis()
            var hasDetectedSpeech = false
            var lastSpeechMs = startMs
            while (isActive && isRecording) {
                delay(POLL_INTERVAL_MS)
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                val normalized = (amp / 14_000f).coerceIn(0f, 1f)
                _audioLevel.value = normalized
                val now = System.currentTimeMillis()
                val elapsed = now - startMs

                if (amp >= SPEECH_AMPLITUDE_THRESHOLD) {
                    hasDetectedSpeech = true
                    lastSpeechMs = now
                    _state.value = VoiceListeningState.PartialResult("Đang nghe... (tự gửi khi ngừng nói)")
                } else if (!hasDetectedSpeech && elapsed >= config.commandNoSpeechTimeoutMs) {
                    Log.i(TAG, "Auto-stop on no-speech timeout (${elapsed}ms)")
                    isRecording = false
                    _audioLevel.value = 0f
                    stopAndReleaseRecorder()
                    outputFile?.delete()
                    outputFile = null
                    monitorJob = null
                    _state.value = VoiceListeningState.Error(
                        code = NO_SPEECH_TIMEOUT_CODE,
                        userMessage = "Không nghe thấy mệnh lệnh."
                    )
                    break
                } else if (hasDetectedSpeech && (now - lastSpeechMs) >= config.commandSilenceTimeoutMs && elapsed >= MIN_RECORD_MS) {
                    Log.i(TAG, "Auto-stop after silence (${elapsed}ms)")
                    finishRecordingAndTranscribe()
                    break
                } else if (elapsed >= config.commandMaxDurationMs) {
                    Log.i(TAG, "Auto-stop after max duration (${elapsed}ms)")
                    finishRecordingAndTranscribe()
                    break
                }
            }
        }
    }

    private fun finishRecordingAndTranscribe() {
        monitorJob?.cancel()
        monitorJob = null
        val file = outputFile
        isRecording = false
        _audioLevel.value = 0f
        stopAndReleaseRecorder()

        if (file == null || !file.exists() || file.length() < MIN_AUDIO_BYTES) {
            file?.delete()
            outputFile = null
            _state.value = VoiceListeningState.Error(
                code = -12,
                userMessage = "Đoạn ghi âm quá ngắn, bạn nói lại giúp nhé."
            )
            return
        }

        _state.value = VoiceListeningState.PartialResult("Đang nhận diện giọng nói...")
        transcribeJob = scope.launch {
            val config = configProvider()
            val result = try {
                transcribeAudioFile(file, config, activeLanguage)
            } finally {
                file.delete()
                if (outputFile == file) outputFile = null
            }

            result.onSuccess { text ->
                val clean = text.trim()
                Log.i(TAG, "CloudAudioSttEngine transcript: $clean")
                if (clean.isBlank()) {
                    _state.value = VoiceListeningState.Error(
                        code = -13,
                        userMessage = "Mình chưa nghe rõ lời nói, bạn thử lại nhé."
                    )
                } else {
                    _state.value = VoiceListeningState.FinalResult(clean)
                }
            }.onFailure { err ->
                Log.e(TAG, "CloudAudioSttEngine transcribe failed: ${err.message}", err)
                _state.value = VoiceListeningState.Error(
                    code = -14,
                    userMessage = err.message ?: "Không thể nhận diện âm thanh qua Cloud."
                )
            }
        }
    }

    private suspend fun transcribeAudioFile(
        file: File,
        config: AssistantConfig,
        languageTag: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val preferOpenAi = config.providerType == LlmProviderType.OPENAI_COMPATIBLE &&
            config.openAiApiKey.isNotBlank()

        if (preferOpenAi) {
            val openAiAttempt = transcribeWithOpenAi(file, config, languageTag)
            if (openAiAttempt.isSuccess || config.geminiApiKey.isBlank()) {
                return@withContext openAiAttempt
            }
            Log.w(TAG, "OpenAI STT failed, falling back to Gemini STT: ${openAiAttempt.exceptionOrNull()?.message}")
        }

        if (config.geminiApiKey.isNotBlank()) {
            return@withContext transcribeWithGemini(file, config, languageTag)
        }

        if (config.openAiApiKey.isNotBlank()) {
            return@withContext transcribeWithOpenAi(file, config, languageTag)
        }

        Result.failure(IllegalStateException("Chưa có API Key để nhận diện âm thanh."))
    }

    private fun transcribeWithGemini(
        file: File,
        config: AssistantConfig,
        languageTag: String
    ): Result<String> {
        val base64Audio = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val langLabel = if (languageTag.startsWith("vi")) "tiếng Việt" else languageTag
        val prompt = "Chép lại chính xác lời nói trong đoạn ghi âm này sang văn bản ($langLabel). Chỉ trả về đúng câu nói, không giải thích thêm. Nếu không có lời nói rõ ràng thì trả về chuỗi rỗng."

        val bodyJson = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "audio/mp4")
                                put("data", base64Audio)
                            })
                        })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.0)
            })
        }

        val url = GeminiHttpHelper.executeGenerateContent(
            apiKey = config.geminiApiKey,
            model = config.geminiModel,
            bodyJson = bodyJson,
            client = client
        )
        return url.fold(
            onSuccess = { raw -> parseGeminiTranscriptionResponse(raw) },
            onFailure = { err -> Result.failure(err) }
        )
    }

    private fun transcribeWithOpenAi(
        file: File,
        config: AssistantConfig,
        languageTag: String
    ): Result<String> {
        val base = config.openAiBaseUrl.trimEnd('/')
            .removeSuffix("/chat/completions")
        val url = "$base/audio/transcriptions"
        val whisperModel = if (base.contains("groq.com", ignoreCase = true)) {
            "whisper-large-v3-turbo"
        } else {
            "whisper-1"
        }
        val langShort = languageTag.substringBefore("-").ifBlank { "vi" }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", whisperModel)
            .addFormDataPart("language", langShort)
            .addFormDataPart(
                "file",
                file.name,
                file.asRequestBody("audio/mp4".toMediaType())
            )
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.openAiApiKey}")
            .post(body)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val hint = when (response.code) {
                        401, 403 -> "API Key không hợp lệ cho Whisper STT."
                        404 -> "Server LLM hiện tại không hỗ trợ endpoint /audio/transcriptions."
                        429 -> "Đã vượt giới hạn gọi API STT (429)."
                        else -> "Lỗi Cloud STT (HTTP ${response.code})."
                    }
                    return Result.failure(IOException(hint))
                }
                parseOpenAiTranscriptionResponse(raw)
            }
        } catch (_: IOException) {
            Result.failure(IOException("Không kết nối được tới server Whisper STT."))
        }
    }

    private fun createMediaRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

    private fun stopAndReleaseRecorder() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        runCatching { r.reset() }
        runCatching { r.release() }
    }

    companion object {
        const val NO_SPEECH_TIMEOUT_CODE = -15

        private const val TAG = "ShanchiSTT"
        private const val POLL_INTERVAL_MS = 65L
        private const val MIN_RECORD_MS = 600L
        private const val SPEECH_AMPLITUDE_THRESHOLD = 1_000
        private const val MIN_AUDIO_BYTES = 500L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun parseGeminiTranscriptionResponse(rawJson: String): Result<String> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return Result.failure(IllegalStateException("Phản hồi Gemini STT không hợp lệ."))
            val text = root["candidates"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
                ?.mapNotNull { runCatching { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull() }
                ?.joinToString(" ")
                ?.trim()
                .orEmpty()
            return Result.success(text)
        }

        fun parseOpenAiTranscriptionResponse(rawJson: String): Result<String> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return Result.failure(IllegalStateException("Phản hồi Whisper STT không hợp lệ."))
            val text = root["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return Result.success(text)
        }
    }
}
