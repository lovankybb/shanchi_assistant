package com.shanchi.assistant.voice

import android.content.Context
import android.media.AudioRecord
import android.util.Base64
import android.util.Log
import com.shanchi.assistant.brain.VietnameseTextNormalizer
import com.shanchi.assistant.brain.llm.GeminiHttpHelper
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import kotlinx.serialization.json.doubleOrNull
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
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.sqrt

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

    private var activeCapture: VoiceAudioCapture? = null
    private var outputFile: File? = null
    private var startJob: Job? = null
    private var recordJob: Job? = null
    private var transcribeJob: Job? = null
    private var activeLanguage: String = "vi-VN"

    @Volatile
    private var isRecording: Boolean = false

    @Volatile
    private var manualStopRequested: Boolean = false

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
        manualStopRequested = true
        runCatching { activeCapture?.audioRecord?.stop() }
    }

    override fun cancel() {
        startJob?.cancel()
        startJob = null
        manualStopRequested = false
        isRecording = false
        runCatching { activeCapture?.audioRecord?.stop() }
        recordJob?.cancel()
        recordJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        stopAndReleaseAudioRecord()
        outputFile?.delete()
        outputFile = null
        _audioLevel.value = 0f
        _state.value = VoiceListeningState.Idle
    }

    override fun release() {
        cancel()
    }

    private fun beginRecording(config: AssistantConfig) {
        val file = File(context.cacheDir, "shanchi_voice_${System.currentTimeMillis()}.wav")
        val capture = AudioInputHelper.createVoiceAudioRecord(
            sampleRateHz = SAMPLE_RATE_HZ,
            chunkSamples = CHUNK_SAMPLES,
            tag = TAG
        )
        if (capture == null) {
            file.delete()
            _state.value = VoiceListeningState.Error(
                code = -11,
                userMessage = "Không thể mở micro để thu âm."
            )
            return
        }

        activeCapture = capture
        outputFile = file
        manualStopRequested = false
        isRecording = true
        _state.value = VoiceListeningState.Listening
        Log.i(TAG, "CloudAudioSttEngine started WAV recording -> ${file.name}")

        recordJob = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                recordLoopToWav(capture.audioRecord, file, config)
            }

            isRecording = false
            _audioLevel.value = 0f
            stopAndReleaseAudioRecord()

            when (outcome) {
                RecordOutcome.Cancelled -> {
                    file.delete()
                    if (outputFile == file) outputFile = null
                }
                RecordOutcome.NoSpeechTimeout -> {
                    file.delete()
                    if (outputFile == file) outputFile = null
                    _state.value = VoiceListeningState.Error(
                        code = NO_SPEECH_TIMEOUT_CODE,
                        userMessage = "Không nghe thấy mệnh lệnh."
                    )
                }
                is RecordOutcome.ReadyToTranscribe -> {
                    transcribeRecordedFile(file)
                }
            }
        }
    }

    private fun recordLoopToWav(
        audioRecord: AudioRecord,
        file: File,
        config: AssistantConfig
    ): RecordOutcome {
        val buffer = ShortArray(CHUNK_SAMPLES)
        val byteBuffer = ByteArray(CHUNK_SAMPLES * 2)
        val vad = AdaptiveSpeechDetector(
            silenceTimeoutMs = config.commandSilenceTimeoutMs,
            maxDurationMs = config.commandMaxDurationMs,
            noSpeechTimeoutMs = config.commandNoSpeechTimeoutMs,
            minRecordMs = MIN_RECORD_MS
        )

        var totalDataBytes = 0
        var maxRmsSeen = 0.0
        val startMs = System.currentTimeMillis()
        var stopReason: RecordOutcome = RecordOutcome.ReadyToTranscribe

        try {
            FileOutputStream(file).use { fos ->
                fos.write(ByteArray(WAV_HEADER_SIZE))

                while (scope.isActive && isRecording && !manualStopRequested) {
                    val read = audioRecord.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        if (!manualStopRequested) {
                            Log.w(TAG, "AudioRecord.read returned $read")
                        }
                        break
                    }
                    if (read == 0) continue

                    for (i in 0 until read) {
                        val s = buffer[i].toInt()
                        byteBuffer[i * 2] = (s and 0xFF).toByte()
                        byteBuffer[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    fos.write(byteBuffer, 0, read * 2)
                    totalDataBytes += read * 2

                    val rms = computeRms(buffer, read)
                    if (rms > maxRmsSeen) maxRmsSeen = rms
                    _audioLevel.value = (rms / 3_500.0).toFloat().coerceIn(0f, 1f)

                    val nowMs = System.currentTimeMillis()
                    when (val decision = vad.onChunk(rms = rms, nowMs = nowMs, startMs = startMs)) {
                        VadDecision.Continue -> Unit
                        VadDecision.SpeechStarted -> {
                            _state.value = VoiceListeningState.PartialResult("Đang nghe... (tự gửi khi ngừng nói)")
                        }
                        is VadDecision.StopSilence -> {
                            Log.i(
                                TAG,
                                "Auto-stop after silence (${decision.elapsedMs}ms, maxRms=${maxRmsSeen.toInt()}, floor=${vad.noiseFloorRms.toInt()})"
                            )
                            stopReason = RecordOutcome.ReadyToTranscribe
                            break
                        }
                        is VadDecision.StopMaxDuration -> {
                            Log.i(
                                TAG,
                                "Auto-stop after max duration (${decision.elapsedMs}ms, maxRms=${maxRmsSeen.toInt()})"
                            )
                            stopReason = RecordOutcome.ReadyToTranscribe
                            break
                        }
                        is VadDecision.StopNoSpeech -> {
                            Log.i(
                                TAG,
                                "Auto-stop on no-speech timeout (${decision.elapsedMs}ms, maxRms=${maxRmsSeen.toInt()}, floor=${vad.noiseFloorRms.toInt()})"
                            )
                            stopReason = RecordOutcome.NoSpeechTimeout
                            break
                        }
                    }
                }
            }

            if (!isRecording && !manualStopRequested) {
                return RecordOutcome.Cancelled
            }

            if (stopReason == RecordOutcome.ReadyToTranscribe &&
                !manualStopRequested &&
                vad.voicedChunkCount < MIN_VOICED_CHUNKS
            ) {
                Log.i(
                    TAG,
                    "Ignoring recording with insufficient voiced chunks (${vad.voicedChunkCount}/$MIN_VOICED_CHUNKS, maxRms=${maxRmsSeen.toInt()})"
                )
                return RecordOutcome.NoSpeechTimeout
            }

            if (stopReason == RecordOutcome.ReadyToTranscribe && totalDataBytes > 0) {
                writeWavHeader(file, totalDataBytes, SAMPLE_RATE_HZ, CHANNELS, BITS_PER_SAMPLE)
            }
            return stopReason
        } catch (_: CancellationException) {
            return RecordOutcome.Cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error recording command WAV", e)
            return if (manualStopRequested && totalDataBytes > MIN_AUDIO_BYTES) {
                runCatching { writeWavHeader(file, totalDataBytes, SAMPLE_RATE_HZ, CHANNELS, BITS_PER_SAMPLE) }
                RecordOutcome.ReadyToTranscribe
            } else {
                RecordOutcome.Cancelled
            }
        }
    }

    private fun transcribeRecordedFile(file: File) {
        if (!file.exists() || file.length() < MIN_AUDIO_BYTES) {
            file.delete()
            if (outputFile == file) outputFile = null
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

    private fun stopAndReleaseAudioRecord() {
        val capture = activeCapture ?: return
        activeCapture = null
        AudioInputHelper.stopAndRelease(capture)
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
        val prompt = "Chép lại chính xác lời nói của con người trong đoạn ghi âm này sang văn bản ($langLabel). Chỉ trả về đúng câu nói, không giải thích thêm. Nếu đoạn ghi âm chỉ có tiếng ồn nền, tiếng gió, tiếng va chạm hoặc không có lời nói rõ ràng thì bắt buộc trả về chuỗi rỗng."

        val bodyJson = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "audio/wav")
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
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
            .addFormDataPart(
                "file",
                file.name,
                file.asRequestBody("audio/wav".toMediaType())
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

    private sealed interface RecordOutcome {
        data object Cancelled : RecordOutcome
        data object NoSpeechTimeout : RecordOutcome
        data object ReadyToTranscribe : RecordOutcome
    }

    internal sealed interface VadDecision {
        data object Continue : VadDecision
        data object SpeechStarted : VadDecision
        data class StopSilence(val elapsedMs: Long) : VadDecision
        data class StopMaxDuration(val elapsedMs: Long) : VadDecision
        data class StopNoSpeech(val elapsedMs: Long) : VadDecision
    }

    internal class AdaptiveSpeechDetector(
        private val silenceTimeoutMs: Long,
        private val maxDurationMs: Long,
        private val noSpeechTimeoutMs: Long,
        private val minRecordMs: Long = MIN_RECORD_MS,
        private val calibrationSkipChunks: Int = CALIBRATION_SKIP_CHUNKS,
        private val requiredSpeechHits: Int = REQUIRED_SPEECH_HITS
    ) {
        var noiseFloorRms: Double = -1.0
            private set
        var hasDetectedSpeech: Boolean = false
            private set
        var voicedChunkCount: Int = 0
            private set
        private var lastSpeechMs: Long = 0L
        private var consecutiveSpeechHits: Int = 0
        private var chunkCount: Int = 0

        fun onChunk(rms: Double, nowMs: Long, startMs: Long): VadDecision {
            val elapsed = nowMs - startMs
            chunkCount++
            // Ignore fading-out speaker tail in the first ~200ms right after acquiring AudioFocus
            if (chunkCount <= calibrationSkipChunks && noiseFloorRms < 0.0 && rms > INITIAL_TAIL_RMS_CAP) {
                if (elapsed >= noSpeechTimeoutMs) {
                    return VadDecision.StopNoSpeech(elapsed)
                }
                return VadDecision.Continue
            }
            if (noiseFloorRms < 0.0) {
                noiseFloorRms = rms.coerceIn(80.0, 450.0)
            }

            val startThreshold = maxOf(MIN_SPEECH_RMS, noiseFloorRms * 2.1)
            val continueThreshold = maxOf(MIN_CONTINUE_RMS, startThreshold * 0.72)

            if (!hasDetectedSpeech) {
                if (rms >= startThreshold) {
                    consecutiveSpeechHits++
                    if (consecutiveSpeechHits >= requiredSpeechHits) {
                        hasDetectedSpeech = true
                        voicedChunkCount = consecutiveSpeechHits
                        lastSpeechMs = nowMs
                        return VadDecision.SpeechStarted
                    }
                } else {
                    consecutiveSpeechHits = 0
                    noiseFloorRms = (noiseFloorRms * 0.85 + rms * 0.15).coerceIn(80.0, 450.0)
                }

                if (elapsed >= noSpeechTimeoutMs) {
                    return VadDecision.StopNoSpeech(elapsed)
                }
                return VadDecision.Continue
            }

            if (rms >= continueThreshold) {
                voicedChunkCount++
                lastSpeechMs = nowMs
            } else if ((nowMs - lastSpeechMs) >= silenceTimeoutMs && elapsed >= minRecordMs) {
                return VadDecision.StopSilence(elapsed)
            }

            if (elapsed >= maxDurationMs) {
                return VadDecision.StopMaxDuration(elapsed)
            }

            return VadDecision.Continue
        }
    }

    companion object {
        const val NO_SPEECH_TIMEOUT_CODE = -15

        private const val TAG = "ShanchiSTT"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
        private const val CHUNK_SAMPLES = 1_600 // 100ms at 16kHz
        private const val WAV_HEADER_SIZE = 44
        private const val MIN_RECORD_MS = 600L
        private const val MIN_AUDIO_BYTES = 1_600L
        private const val CALIBRATION_SKIP_CHUNKS = 2
        private const val INITIAL_TAIL_RMS_CAP = 260.0
        private const val MIN_SPEECH_RMS = 340.0
        private const val MIN_CONTINUE_RMS = 240.0
        private const val REQUIRED_SPEECH_HITS = 2
        private const val MIN_VOICED_CHUNKS = 2
        private const val WHISPER_NO_SPEECH_PROB_MAX = 0.65
        private const val WHISPER_AVG_LOGPROB_MIN = -1.2
        private const val WHISPER_COMPRESSION_RATIO_MAX = 2.4

        private val WHISPER_HALLUCINATION_EXACT = setOf(
            "you",
            "amara org",
            "mbc news",
            "subtitles by",
            "captions by",
            "transcribed by",
            "thank you for watching",
            "thanks for watching",
            "please subscribe",
            "like and subscribe"
        )

        private val WHISPER_HALLUCINATION_SUBSTRINGS = listOf(
            "hay dang ky kenh",
            "dang ky kenh",
            "cam on cac ban da theo doi",
            "cam on cac ban da xem",
            "cam on quy vi da theo doi",
            "hen gap lai cac ban trong video",
            "subtitles by amara",
            "phu de boi",
            "bien tap boi",
            "thanks for watching",
            "thank you for watching"
        )

        private val json = Json { ignoreUnknownKeys = true }

        /** Mean-subtracted (AC) RMS so microphone DC bias never registers as audio energy. */
        fun computeRms(samples: ShortArray, length: Int): Double {
            if (length <= 0) return 0.0
            var sum = 0.0
            for (i in 0 until length) {
                sum += samples[i].toDouble()
            }
            val mean = sum / length
            var sumSq = 0.0
            for (i in 0 until length) {
                val ac = samples[i].toDouble() - mean
                sumSq += ac * ac
            }
            return sqrt(sumSq / length)
        }

        fun writeWavHeader(
            file: File,
            pcmDataBytes: Int,
            sampleRate: Int,
            channels: Int,
            bitsPerSample: Int
        ) {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            val riffChunkSize = 36 + pcmDataBytes
            val header = ByteArray(WAV_HEADER_SIZE)

            // "RIFF"
            header[0] = 'R'.code.toByte()
            header[1] = 'I'.code.toByte()
            header[2] = 'F'.code.toByte()
            header[3] = 'F'.code.toByte()
            writeIntLe(header, 4, riffChunkSize)
            // "WAVE"
            header[8] = 'W'.code.toByte()
            header[9] = 'A'.code.toByte()
            header[10] = 'V'.code.toByte()
            header[11] = 'E'.code.toByte()
            // "fmt "
            header[12] = 'f'.code.toByte()
            header[13] = 'm'.code.toByte()
            header[14] = 't'.code.toByte()
            header[15] = ' '.code.toByte()
            writeIntLe(header, 16, 16) // PCM fmt chunk size
            writeShortLe(header, 20, 1) // AudioFormat = 1 (PCM)
            writeShortLe(header, 22, channels)
            writeIntLe(header, 24, sampleRate)
            writeIntLe(header, 28, byteRate)
            writeShortLe(header, 32, blockAlign)
            writeShortLe(header, 34, bitsPerSample)
            // "data"
            header[36] = 'd'.code.toByte()
            header[37] = 'a'.code.toByte()
            header[38] = 't'.code.toByte()
            header[39] = 'a'.code.toByte()
            writeIntLe(header, 40, pcmDataBytes)

            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(header)
            }
        }

        private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value shr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }

        private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }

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
            return Result.success(sanitizeTranscript(text))
        }

        fun parseOpenAiTranscriptionResponse(rawJson: String): Result<String> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return Result.failure(IllegalStateException("Phản hồi Whisper STT không hợp lệ."))

            val segments = root["segments"]?.jsonArray
            if (segments != null && segments.isNotEmpty()) {
                var anyValidSegment = false
                val keptTexts = mutableListOf<String>()
                for (segElem in segments) {
                    val seg = runCatching { segElem.jsonObject }.getOrNull() ?: continue
                    val noSpeechProb = seg["no_speech_prob"]?.jsonPrimitive?.doubleOrNull
                    val avgLogProb = seg["avg_logprob"]?.jsonPrimitive?.doubleOrNull
                    val compressionRatio = seg["compression_ratio"]?.jsonPrimitive?.doubleOrNull
                    val isLikelyNoiseSegment =
                        (noSpeechProb != null && noSpeechProb >= WHISPER_NO_SPEECH_PROB_MAX) ||
                            (avgLogProb != null && avgLogProb <= WHISPER_AVG_LOGPROB_MIN) ||
                            (compressionRatio != null && compressionRatio >= WHISPER_COMPRESSION_RATIO_MAX)
                    if (!isLikelyNoiseSegment) {
                        anyValidSegment = true
                        val segText = seg["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (segText.isNotBlank()) {
                            keptTexts.add(segText)
                        }
                    }
                }
                if (!anyValidSegment) {
                    return Result.success("")
                }
                val fallbackText = root["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val joined = keptTexts.joinToString(" ").trim().ifBlank { fallbackText }
                return Result.success(sanitizeTranscript(joined))
            }

            val text = root["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return Result.success(sanitizeTranscript(text))
        }

        internal fun sanitizeTranscript(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            val normalized = VietnameseTextNormalizer.stripDiacritics(trimmed)
                .replace(Regex("[!?.,:;\"'()\\[\\]…]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (normalized.isBlank()) return ""
            if (normalized in WHISPER_HALLUCINATION_EXACT) return ""
            if (WHISPER_HALLUCINATION_SUBSTRINGS.any { normalized.contains(it) }) return ""
            return trimmed
        }
    }
}
