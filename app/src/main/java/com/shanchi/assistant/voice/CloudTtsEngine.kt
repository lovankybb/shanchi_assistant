package com.shanchi.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import com.shanchi.assistant.brain.llm.GeminiHttpHelper
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.LlmProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class CloudTtsEngine(
    private val context: Context,
    private val configProvider: suspend () -> AssistantConfig,
    private val client: OkHttpClient = GeminiHttpHelper.sharedClient
) : TextToSpeechEngine {

    private val appContext = context.applicationContext
    private val _isReady = MutableStateFlow(true)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isVietnameseAvailable = MutableStateFlow(true)
    override val isVietnameseAvailable: StateFlow<Boolean> = _isVietnameseAvailable.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var stopRequested = false

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null

    @Volatile
    private var activePlaybackDeferred: CompletableDeferred<Boolean>? = null

    override suspend fun speak(text: String, languageTag: String): Boolean {
        return speakWithConfig(text, languageTag, configProvider())
    }

    suspend fun speakWithConfig(
        text: String,
        languageTag: String,
        config: AssistantConfig
    ): Boolean {
        val clean = SpeechTextFormatter.sanitizeForSpeech(text)
        if (clean.isBlank()) return false

        if (!hasAnyApiKey(config)) {
            val msg = "Chưa nhập Gemini API Key hoặc OpenAI API Key để dùng Cloud TTS."
            _lastError.value = msg
            Log.w(TAG, "CloudTtsEngine skipped: no Gemini or OpenAI API key configured")
            return false
        }

        stop()
        stopRequested = false
        _lastError.value = null

        val chunks = SpeechTextFormatter.chunkForTts(clean, MAX_CLOUD_CHUNK_CHARS)
        return try {
            for (chunk in chunks) {
                if (stopRequested || !currentCoroutineContext().isActive) return false
                val payload = getOrSynthesizeChunk(chunk, config).getOrElse { err ->
                    val errMsg = err.message?.takeIf { it.isNotBlank() } ?: "Lỗi tổng hợp giọng nói Cloud TTS."
                    _lastError.value = errMsg
                    Log.w(TAG, "Cloud TTS synthesis failed: $errMsg")
                    return false
                }
                if (stopRequested || !currentCoroutineContext().isActive) return false
                val played = playPayload(payload)
                if (!played) {
                    if (!stopRequested) {
                        _lastError.value = "Không thể phát âm thanh qua loa thiết bị."
                    }
                    return false
                }
            }
            true
        } catch (ce: CancellationException) {
            stop()
            throw ce
        }
    }

    override fun stop() {
        stopRequested = true
        runCatching { activeCall?.cancel() }
        activeCall = null
        activePlaybackDeferred?.complete(false)
        activePlaybackDeferred = null

        val track = activeAudioTrack
        activeAudioTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                track.stop()
                track.release()
            }
        }

        val player = activeMediaPlayer
        activeMediaPlayer = null
        if (player != null) {
            runCatching {
                if (player.isPlaying) {
                    player.stop()
                }
                player.release()
            }
        }
    }

    override fun release() {
        stop()
    }

    private suspend fun getOrSynthesizeChunk(
        text: String,
        config: AssistantConfig
    ): Result<CloudAudioPayload> {
        val cacheKey = buildCacheKey(text, config)
        readFromCache(cacheKey)?.let { cached ->
            Log.i(TAG, "Cloud TTS cache hit (key=${cacheKey.take(10)})")
            return Result.success(cached)
        }
        val result = synthesizeChunk(text, config)
        result.getOrNull()?.let { payload ->
            writeToCache(cacheKey, payload)
        }
        return result
    }

    private suspend fun synthesizeChunk(
        text: String,
        config: AssistantConfig
    ): Result<CloudAudioPayload> = withContext(Dispatchers.IO) {
        val preferOpenAi = config.providerType == LlmProviderType.OPENAI_COMPATIBLE &&
            config.openAiApiKey.isNotBlank()

        if (preferOpenAi) {
            val openAiAttempt = synthesizeWithOpenAi(text, config)
            if (openAiAttempt.isSuccess || config.geminiApiKey.isBlank()) {
                return@withContext openAiAttempt
            }
            Log.w(
                TAG,
                "OpenAI TTS failed, falling back to Gemini TTS: ${openAiAttempt.exceptionOrNull()?.message}"
            )
        }

        if (config.geminiApiKey.isNotBlank()) {
            val geminiAttempt = synthesizeWithGemini(text, config)
            if (geminiAttempt.isSuccess || config.openAiApiKey.isBlank()) {
                return@withContext geminiAttempt
            }
            Log.w(
                TAG,
                "Gemini TTS failed, falling back to OpenAI TTS: ${geminiAttempt.exceptionOrNull()?.message}"
            )
        }

        if (config.openAiApiKey.isNotBlank()) {
            return@withContext synthesizeWithOpenAi(text, config)
        }

        Result.failure(IllegalStateException("Chưa có API Key để dùng Cloud TTS."))
    }

    private fun synthesizeWithGemini(
        text: String,
        config: AssistantConfig
    ): Result<CloudAudioPayload> {
        val voice = config.cloudTtsVoice.ifBlank { AssistantConfig.DEFAULT_CLOUD_TTS_VOICE }
        val bodyJson = buildGeminiTtsRequestBody(text, voice)

        return GeminiHttpHelper.executeGenerateContent(
            apiKey = config.geminiApiKey,
            model = GEMINI_TTS_MODEL,
            bodyJson = bodyJson,
            client = client,
            fallbackToDefaultOn404 = false,
            onCallCreated = { call -> activeCall = call }
        ).fold(
            onSuccess = { raw ->
                activeCall = null
                parseGeminiAudioResponse(raw)
            },
            onFailure = { err ->
                activeCall = null
                val mapped = if (err is GeminiHttpHelper.GeminiHttpException && err.code == 429) {
                    IOException(
                        "Đã hết lượt Gemini TTS miễn phí hôm nay (tối đa 10 lượt/ngày). Hãy cài 'Speech Recognition & Synthesis from Google' để đọc offline không giới hạn, hoặc nâng cấp API Key / dùng OpenAI TTS.",
                        err
                    )
                } else {
                    err
                }
                Result.failure(mapped)
            }
        )
    }

    private fun synthesizeWithOpenAi(
        text: String,
        config: AssistantConfig
    ): Result<CloudAudioPayload> {
        val url = resolveOpenAiSpeechUrl(config.openAiBaseUrl)
        val voice = mapOpenAiVoice(config.cloudTtsVoice)
        val bodyJson = buildOpenAiTtsRequestBody(
            text = text,
            model = OPENAI_TTS_MODEL,
            voice = voice,
            format = "wav"
        )
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.openAiApiKey.trim()}")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            val call = client.newCall(request)
            activeCall = call
            call.execute().use { response ->
                activeCall = null
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (!response.isSuccessful) {
                    val hint = when (response.code) {
                        401, 403 -> "API Key không hợp lệ cho OpenAI TTS."
                        404 -> "Server hiện tại không hỗ trợ endpoint /audio/speech."
                        429 -> "Đã vượt giới hạn gọi Cloud TTS (429)."
                        else -> "Lỗi OpenAI TTS (HTTP ${response.code})."
                    }
                    return Result.failure(IOException(hint))
                }
                if (bytes.isEmpty()) {
                    return Result.failure(IOException("OpenAI TTS trả về dữ liệu âm thanh trống."))
                }
                val contentType = response.header("Content-Type").orEmpty().ifBlank { "audio/wav" }
                Result.success(CloudAudioPayload(bytes = bytes, mimeType = contentType))
            }
        } catch (e: IOException) {
            activeCall = null
            Result.failure(IOException("Không kết nối được tới server Cloud TTS.", e))
        }
    }

    private suspend fun playPayload(payload: CloudAudioPayload): Boolean {
        val wav = parseWavAudio(payload.bytes)
        if (wav != null) {
            return playPcm(
                bytes = payload.bytes,
                offset = wav.pcmOffset,
                length = wav.pcmLength,
                sampleRate = wav.sampleRate,
                channels = wav.channels,
                bitsPerSample = wav.bitsPerSample
            )
        }

        val mime = payload.mimeType.lowercase()
        if (mime.contains("pcm") || mime.contains("l16")) {
            val sampleRate = parsePcmSampleRate(payload.mimeType)
            return playPcm(
                bytes = payload.bytes,
                offset = 0,
                length = payload.bytes.size,
                sampleRate = sampleRate,
                channels = 1,
                bitsPerSample = 16
            )
        }

        val ext = when {
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("ogg") || mime.contains("opus") -> "ogg"
            mime.contains("aac") -> "aac"
            else -> "audio"
        }
        return playWithMediaPlayer(payload.bytes, ext)
    }

    private suspend fun playPcm(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ): Boolean = withContext(Dispatchers.IO) {
        if (length <= 0 || offset < 0 || offset + length > bytes.size) return@withContext false

        val encoding = when (bitsPerSample) {
            8 -> AudioFormat.ENCODING_PCM_8BIT
            16 -> AudioFormat.ENCODING_PCM_16BIT
            else -> {
                Log.w(TAG, "Unsupported PCM bit depth: $bitsPerSample")
                return@withContext false
            }
        }
        val channelMask = if (channels == 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val frameBytes = channels * (bitsPerSample / 8)
        if (frameBytes <= 0) return@withContext false

        val minBufSize = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
        if (minBufSize <= 0) {
            Log.w(TAG, "Invalid AudioTrack buffer size ($minBufSize) for rate=$sampleRate")
            return@withContext false
        }
        val bufferSize = maxOf(minBufSize, (sampleRate * frameBytes) / 4)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return@withContext false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return@withContext false
        }

        activeAudioTrack = track
        return@withContext try {
            track.play()
            var cursor = offset
            val end = offset + length
            while (cursor < end && !stopRequested && isActive) {
                val chunk = minOf(PCM_WRITE_CHUNK_BYTES, end - cursor)
                val written = track.write(bytes, cursor, chunk)
                if (written < 0) {
                    Log.w(TAG, "AudioTrack.write failed with code=$written")
                    return@withContext false
                }
                cursor += written
            }

            if (stopRequested || !isActive) return@withContext false

            val totalFrames = (length / frameBytes).toLong()
            val expectedDurationMs = (totalFrames * 1000L) / sampleRate.coerceAtLeast(8_000)
            val deadlineMs = System.currentTimeMillis() + expectedDurationMs + 2_500L
            while (!stopRequested && isActive) {
                val playedFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if (playedFrames >= totalFrames) break
                if (System.currentTimeMillis() >= deadlineMs) break
                delay(30L)
            }
            !stopRequested && isActive
        } finally {
            if (activeAudioTrack === track) {
                activeAudioTrack = null
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                track.stop()
                track.release()
            }
        }
    }

    private suspend fun playWithMediaPlayer(bytes: ByteArray, ext: String): Boolean {
        val tempFile = File(appContext.cacheDir, "shanchi_tts_${System.currentTimeMillis()}.$ext")
        return try {
            withContext(Dispatchers.IO) {
                tempFile.writeBytes(bytes)
            }
            if (stopRequested || !currentCoroutineContext().isActive) return false

            val deferred = CompletableDeferred<Boolean>()
            activePlaybackDeferred = deferred

            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setOnCompletionListener {
                    deferred.complete(true)
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "MediaPlayer playback error what=$what extra=$extra")
                    deferred.complete(false)
                    true
                }
                setDataSource(tempFile.absolutePath)
                prepare()
                start()
            }
            activeMediaPlayer = player

            val timeoutMs = maxOf(15_000L, (bytes.size / 16L) + 5_000L)
            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            } ?: false
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "MediaPlayer playback failed", t)
            false
        } finally {
            activePlaybackDeferred = null
            val player = activeMediaPlayer
            activeMediaPlayer = null
            if (player != null) {
                runCatching {
                    if (player.isPlaying) player.stop()
                    player.release()
                }
            }
            runCatching { tempFile.delete() }
        }
    }

    private fun buildCacheKey(text: String, config: AssistantConfig): String {
        val raw = "${config.providerType.name}|${config.cloudTtsVoice.lowercase()}|$text"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private suspend fun readFromCache(key: String): CloudAudioPayload? = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, TTS_CACHE_DIR)
        if (!dir.exists()) return@withContext null
        val audioFile = File(dir, "$key.bin")
        val metaFile = File(dir, "$key.mime")
        if (!audioFile.isFile || audioFile.length() <= 0L || !metaFile.isFile) return@withContext null
        runCatching {
            audioFile.setLastModified(System.currentTimeMillis())
            CloudAudioPayload(
                bytes = audioFile.readBytes(),
                mimeType = metaFile.readText().trim().ifBlank { "audio/L16;codec=pcm;rate=24000" }
            )
        }.getOrNull()
    }

    private suspend fun writeToCache(key: String, payload: CloudAudioPayload) = withContext(Dispatchers.IO) {
        if (payload.bytes.isEmpty() || payload.bytes.size > MAX_SINGLE_CACHE_BYTES) return@withContext
        runCatching {
            val dir = File(appContext.cacheDir, TTS_CACHE_DIR).apply { mkdirs() }
            File(dir, "$key.mime").writeText(payload.mimeType)
            File(dir, "$key.bin").writeBytes(payload.bytes)
            pruneCacheIfNeeded(dir)
        }
    }

    private fun pruneCacheIfNeeded(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".bin") } ?: return
        var totalSize = files.sumOf { it.length() }
        if (totalSize <= MAX_TOTAL_CACHE_BYTES) return
        val sortedOldest = files.sortedBy { it.lastModified() }
        for (bin in sortedOldest) {
            if (totalSize <= MAX_TOTAL_CACHE_BYTES) break
            val size = bin.length()
            val key = bin.name.removeSuffix(".bin")
            bin.delete()
            File(dir, "$key.mime").delete()
            totalSize -= size
        }
    }

    data class CloudAudioPayload(
        val bytes: ByteArray,
        val mimeType: String
    )

    data class WavAudioData(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val pcmOffset: Int,
        val pcmLength: Int
    )

    companion object {
        private const val TAG = "ShanchiCloudTTS"
        const val GEMINI_TTS_MODEL = "gemini-2.5-flash-preview-tts"
        const val OPENAI_TTS_MODEL = "tts-1"
        private const val TTS_CACHE_DIR = "tts_cache"
        private const val MAX_SINGLE_CACHE_BYTES = 2 * 1024 * 1024
        private const val MAX_TOTAL_CACHE_BYTES = 20L * 1024 * 1024
        private const val MAX_CLOUD_CHUNK_CHARS = 1_200
        private const val PCM_WRITE_CHUNK_BYTES = 4_096
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        private val OPENAI_NATIVE_VOICES = setOf(
            "alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse"
        )

        fun hasAnyApiKey(config: AssistantConfig): Boolean =
            config.geminiApiKey.isNotBlank() || config.openAiApiKey.isNotBlank()

        fun buildGeminiTtsRequestBody(text: String, voiceName: String): JsonObject = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", text) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("AUDIO"))
                })
                put("speechConfig", buildJsonObject {
                    put("voiceConfig", buildJsonObject {
                        put("prebuiltVoiceConfig", buildJsonObject {
                            put("voiceName", voiceName.ifBlank { AssistantConfig.DEFAULT_CLOUD_TTS_VOICE })
                        })
                    })
                })
            })
        }

        fun buildOpenAiTtsRequestBody(
            text: String,
            model: String,
            voice: String,
            format: String
        ): JsonObject = buildJsonObject {
            put("model", model)
            put("input", text)
            put("voice", voice)
            put("response_format", format)
        }

        fun resolveOpenAiSpeechUrl(baseUrl: String): String {
            val base = baseUrl.trimEnd('/').removeSuffix("/chat/completions")
            return "$base/audio/speech"
        }

        fun mapOpenAiVoice(preferredVoice: String): String {
            val lower = preferredVoice.trim().lowercase()
            if (lower in OPENAI_NATIVE_VOICES) return lower
            return when (lower) {
                "kore" -> "nova"
                "aoede" -> "shimmer"
                "puck" -> "echo"
                "charon" -> "onyx"
                "zephyr" -> "alloy"
                else -> "nova"
            }
        }

        fun parseGeminiAudioResponse(rawJson: String): Result<CloudAudioPayload> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return Result.failure(IllegalStateException("Phản hồi Gemini TTS không phải JSON hợp lệ."))

            val parts = root["candidates"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
                .orEmpty()

            for (partElem in parts) {
                val part = runCatching { partElem.jsonObject }.getOrNull() ?: continue
                val inlineData = part["inlineData"]?.jsonObject ?: continue
                val b64 = inlineData["data"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (b64.isBlank()) continue
                val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull
                    ?.trim()
                    .orEmpty()
                    .ifBlank { "audio/L16;codec=pcm;rate=24000" }
                val decoded = runCatching { java.util.Base64.getMimeDecoder().decode(b64) }.getOrNull()
                if (decoded != null && decoded.isNotEmpty()) {
                    return Result.success(CloudAudioPayload(bytes = decoded, mimeType = mimeType))
                }
            }
            return Result.failure(IllegalStateException("Gemini TTS không trả về dữ liệu âm thanh."))
        }

        fun parsePcmSampleRate(mimeType: String?, defaultRate: Int = 24_000): Int {
            if (mimeType.isNullOrBlank()) return defaultRate
            val match = Regex("""rate\s*=\s*(\d+)""", RegexOption.IGNORE_CASE).find(mimeType)
            return match?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 8_000..96_000 } ?: defaultRate
        }

        fun parseWavAudio(bytes: ByteArray): WavAudioData? {
            if (bytes.size < 44) return null
            if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
                bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
            ) {
                return null
            }
            if (bytes[8] != 'W'.code.toByte() || bytes[9] != 'A'.code.toByte() ||
                bytes[10] != 'V'.code.toByte() || bytes[11] != 'E'.code.toByte()
            ) {
                return null
            }

            var audioFormat = -1
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var dataOffset = -1
            var dataSize = 0

            var pos = 12
            while (pos + 8 <= bytes.size) {
                val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = readIntLe(bytes, pos + 4)
                if (chunkSize < 0) return null
                val bodyStart = pos + 8
                val safeChunkSize = minOf(chunkSize, bytes.size - bodyStart)

                when (chunkId) {
                    "fmt " -> {
                        if (safeChunkSize >= 16) {
                            audioFormat = readShortLe(bytes, bodyStart)
                            channels = readShortLe(bytes, bodyStart + 2)
                            sampleRate = readIntLe(bytes, bodyStart + 4)
                            bitsPerSample = readShortLe(bytes, bodyStart + 14)
                        }
                    }
                    "data" -> {
                        dataOffset = bodyStart
                        dataSize = safeChunkSize
                        break
                    }
                }
                val padded = chunkSize + (chunkSize and 1)
                pos = bodyStart + padded
                if (pos <= bodyStart) break
            }

            if (audioFormat != 1 || channels !in 1..2 || sampleRate !in 8_000..96_000 ||
                (bitsPerSample != 8 && bitsPerSample != 16) || dataOffset < 0 || dataSize <= 0
            ) {
                return null
            }

            return WavAudioData(
                sampleRate = sampleRate,
                channels = channels,
                bitsPerSample = bitsPerSample,
                pcmOffset = dataOffset,
                pcmLength = dataSize
            )
        }

        private fun readIntLe(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        private fun readShortLe(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}
