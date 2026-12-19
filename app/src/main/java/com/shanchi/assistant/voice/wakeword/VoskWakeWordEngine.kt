package com.shanchi.assistant.voice.wakeword

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

class VoskWakeWordEngine(
    context: Context? = null
) {

    private val audioManager: AudioManager? =
        context?.applicationContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engineMutex = Mutex()

    private var cachedModelPaths: List<String> = emptyList()
    private var cachedModels: List<Model> = emptyList()

    private var readJob: Job? = null

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var shouldRun: Boolean = false

    @Volatile
    private var cancelledExternally: Boolean = false

    @Volatile
    private var activeRunning: Boolean = false

    @Volatile
    private var activeModelPaths: List<String> = emptyList()

    @Volatile
    private var activePhrases: List<String> = emptyList()

    @Volatile
    private var lastWakeAtMs: Long = 0L

    @Volatile
    private var released: Boolean = false

    fun isRunningFor(modelDirs: List<File>, phrases: List<String>): Boolean =
        activeRunning &&
            activeModelPaths == modelDirs.map { it.absolutePath } &&
            activePhrases == phrases

    suspend fun start(
        modelDirs: List<File>,
        phrases: List<String>,
        onWakeDetected: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        engineMutex.withLock {
            stopInternalLocked()
            if (released) return

            if (modelDirs.isEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    onError("Không tìm thấy thư mục model wake word.")
                }
                return
            }
            if (phrases.isEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    onError("Chưa cấu hình từ khóa đánh thức.")
                }
                return
            }

            val targetPaths = modelDirs.map { it.absolutePath }
            val models = try {
                withContext(Dispatchers.IO) {
                    ensureModelsLoadedLocked(targetPaths)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load Vosk models", e)
                withContext(Dispatchers.Main.immediate) {
                    onError("Không thể nạp model wake word: ${e.message ?: "lỗi không xác định"}")
                }
                return
            }

            currentCoroutineContext().ensureActive()

            val recognizers = mutableListOf<RecognizerSlot>()
            val audioRecord: AudioRecord
            try {
                audioRecord = withContext(Dispatchers.IO) {
                    for (i in models.indices) {
                        recognizers.add(createRecognizerSlot(models[i], modelDirs[i]))
                    }
                    createAndStartAudioRecord()
                        ?: throw IllegalStateException("Không thể mở micro để nghe từ khóa đánh thức.")
                }
            } catch (e: CancellationException) {
                recognizers.forEach { runCatching { it.recognizer.close() } }
                throw e
            } catch (e: Exception) {
                recognizers.forEach { runCatching { it.recognizer.close() } }
                Log.e(TAG, "Failed to initialize Vosk recognizer or AudioRecord", e)
                withContext(Dispatchers.Main.immediate) {
                    onError(e.message ?: "Không thể khởi động bộ nghe wake word.")
                }
                return
            }

            cancelledExternally = false
            shouldRun = true
            activeAudioRecord = audioRecord
            activeModelPaths = targetPaths
            activePhrases = phrases.toList()
            activeRunning = true

            readJob = engineScope.launch(Dispatchers.IO) {
                runRecognitionLoop(
                    audioRecord = audioRecord,
                    recognizers = recognizers,
                    phrases = activePhrases,
                    onWakeDetected = onWakeDetected,
                    onError = onError
                )
            }
        }
    }

    suspend fun stopAndRelease() {
        engineMutex.withLock {
            stopInternalLocked()
        }
    }

    fun release() {
        released = true
        cancelledExternally = true
        shouldRun = false
        runCatching { activeAudioRecord?.stop() }
        readJob?.cancel()

        engineScope.launch {
            engineMutex.withLock {
                stopInternalLocked()
                closeCachedModelsLocked()
            }
            engineScope.cancel()
            callbackScope.cancel()
        }
    }

    private suspend fun stopInternalLocked() {
        val job = readJob
        cancelledExternally = true
        shouldRun = false
        runCatching { activeAudioRecord?.stop() }
        if (job != null) {
            job.cancel()
            job.join()
        }
        readJob = null
        activeAudioRecord = null
        activeRunning = false
        activeModelPaths = emptyList()
        activePhrases = emptyList()
    }

    private fun ensureModelsLoadedLocked(targetPaths: List<String>): List<Model> {
        if (targetPaths == cachedModelPaths && cachedModels.size == targetPaths.size) {
            return cachedModels
        }

        closeCachedModelsLocked()

        val loaded = mutableListOf<Model>()
        try {
            for (path in targetPaths) {
                loaded.add(Model(path))
            }
        } catch (e: Exception) {
            loaded.forEach { runCatching { it.close() } }
            throw e
        }

        cachedModelPaths = targetPaths
        cachedModels = loaded
        return loaded
    }

    private fun closeCachedModelsLocked() {
        cachedModels.forEach { model ->
            runCatching { model.close() }
        }
        cachedModels = emptyList()
        cachedModelPaths = emptyList()
    }

    @SuppressLint("MissingPermission")
    private fun createAndStartAudioRecord(): AudioRecord? {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ.toInt(),
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
            return null
        }

        val bufferSizeBytes = maxOf(minBufBytes, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 4)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )

        for (source in sources) {
            val record = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ.toInt(),
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeBytes
                )
            }.getOrNull() ?: continue

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record.release() }
                continue
            }

            val started = runCatching {
                record.startRecording()
                record.recordingState == AudioRecord.RECORDSTATE_RECORDING
            }.getOrDefault(false)

            if (started) {
                Log.i(TAG, "AudioRecord started with source=$source, sr=${SAMPLE_RATE_HZ.toInt()}")
                return record
            }

            runCatching { record.stop() }
            runCatching { record.release() }
        }

        return null
    }

    private fun runRecognitionLoop(
        audioRecord: AudioRecord,
        recognizers: List<RecognizerSlot>,
        phrases: List<String>,
        onWakeDetected: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val buffer = ShortArray(CHUNK_SAMPLES)
        var matchedPhrase: String? = null
        var loopError: String? = null
        var lastPartialLogged = ""
        var chunksSincePeakLog = 0
        var maxPeakSinceLog = 0

        try {
            while (shouldRun && !cancelledExternally) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read < 0) {
                    if (shouldRun && !cancelledExternally) {
                        loopError = "Lỗi đọc âm thanh từ micro (mã $read)."
                    }
                    break
                }
                if (read == 0) continue

                var chunkPeak = 0
                for (i in 0 until read) {
                    val sample = kotlin.math.abs(buffer[i].toInt())
                    if (sample > chunkPeak) chunkPeak = sample
                }
                if (chunkPeak > maxPeakSinceLog) maxPeakSinceLog = chunkPeak
                chunksSincePeakLog++
                if (chunksSincePeakLog >= 50) {
                    Log.d(TAG, "Wake audio peak (5s): $maxPeakSinceLog")
                    chunksSincePeakLog = 0
                    maxPeakSinceLog = 0
                }

                val mediaPlaying = runCatching { audioManager?.isMusicActive == true }.getOrDefault(false)
                val detected = processAudioChunk(
                    recognizers = recognizers,
                    buffer = buffer,
                    read = read,
                    phrases = phrases,
                    mediaPlaying = mediaPlaying,
                    onPartialChanged = { idx, text ->
                        val clean = text.trim()
                        val key = "$idx:$clean"
                        if (clean != "[unk]" && key != lastPartialLogged) {
                            lastPartialLogged = key
                            Log.i(TAG, "Vosk[$idx] partial: '$clean'")
                        }
                    }
                )
                if (detected != null) {
                    val nowMs = monotonicNowMs()
                    if (lastWakeAtMs == 0L || (nowMs - lastWakeAtMs) >= WAKE_COOLDOWN_MS) {
                        lastWakeAtMs = nowMs
                        matchedPhrase = detected
                        shouldRun = false
                        break
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal cancellation
        } catch (e: Exception) {
            if (shouldRun && !cancelledExternally) {
                Log.e(TAG, "Error in wake word recognition loop", e)
                loopError = e.message ?: "Lỗi nhận diện từ khóa đánh thức."
            }
        } finally {
            runCatching { audioRecord.stop() }
            runCatching { audioRecord.release() }
            recognizers.forEach { slot ->
                runCatching { slot.recognizer.close() }
            }
            if (activeAudioRecord === audioRecord) {
                activeAudioRecord = null
            }
            activeRunning = false
            activeModelPaths = emptyList()
            activePhrases = emptyList()
        }

        if (matchedPhrase != null && !cancelledExternally) {
            val phraseToEmit = matchedPhrase
            Log.i(TAG, "Wake phrase detected: $phraseToEmit")
            callbackScope.launch {
                onWakeDetected(phraseToEmit)
            }
        } else if (loopError != null && !cancelledExternally) {
            val errToEmit = loopError
            callbackScope.launch {
                onError(errToEmit)
            }
        }
    }

    private fun processAudioChunk(
        recognizers: List<RecognizerSlot>,
        buffer: ShortArray,
        read: Int,
        phrases: List<String>,
        mediaPlaying: Boolean,
        onPartialChanged: (Int, String) -> Unit
    ): String? {
        recognizers.forEachIndexed { index, slot ->
            val recognizer = slot.recognizer
            val isFinal = recognizer.acceptWaveForm(buffer, read)
            if (isFinal) {
                val finalJson = recognizer.result
                val finalText = WakePhraseMatcher.extractJsonText(finalJson, "text")
                if (finalText.isNotBlank() && finalText != "[unk]") {
                    Log.i(TAG, "Vosk[$index] final: '$finalText'")
                }
                if (slot.isEnglish) {
                    if (phrases.any { it.equals("hey assistant", ignoreCase = true) }) {
                        val check = WakePhraseMatcher.verifyHeyAssistant(
                            jsonStr = finalJson,
                            isFinal = true,
                            mediaPlaying = mediaPlaying
                        )
                        if (check.reason != "text_mismatch") {
                            Log.i(TAG, "Vosk[$index] EN final check: matched=${check.matched} (${check.reason})")
                        }
                        if (check.matched) return "hey assistant"
                    }
                } else {
                    if (phrases.any { it.equals("trợ lý đâu", ignoreCase = true) }) {
                        WakePhraseMatcher.matchVnTroLyDau(finalText)?.let { return it }
                    } else {
                        WakePhraseMatcher.matchHypothesis(finalText, phrases)?.let { return it }
                    }
                }
            }

            val partialJson = recognizer.partialResult
            val partialText = WakePhraseMatcher.extractJsonText(partialJson, "partial")
            if (partialText.isNotBlank()) {
                onPartialChanged(index, partialText)
            }
            if (slot.isEnglish) {
                if (phrases.any { it.equals("hey assistant", ignoreCase = true) }) {
                    val check = WakePhraseMatcher.verifyHeyAssistant(
                        jsonStr = partialJson,
                        isFinal = false,
                        mediaPlaying = mediaPlaying
                    )
                    if (check.matched) {
                        Log.i(TAG, "Vosk[$index] EN partial check: matched=true (${check.reason})")
                        return "hey assistant"
                    }
                }
            } else {
                if (phrases.any { it.equals("trợ lý đâu", ignoreCase = true) }) {
                    WakePhraseMatcher.matchVnTroLyDau(partialText)?.let { return it }
                } else {
                    WakePhraseMatcher.matchHypothesis(partialText, phrases)?.let { return it }
                }
            }
        }
        return null
    }

    private data class RecognizerSlot(
        val recognizer: Recognizer,
        val isEnglish: Boolean
    )

    private fun createRecognizerSlot(model: Model, modelDir: File): RecognizerSlot {
        val isEnglish = modelDir.name == WakeWordModelLang.EN.dirName
        val grammar = when (modelDir.name) {
            WakeWordModelLang.VN.dirName -> VN_WAKE_GRAMMAR
            WakeWordModelLang.EN.dirName -> EN_WAKE_GRAMMAR
            else -> null
        }
        val recognizer = if (grammar != null) {
            runCatching {
                Recognizer(model, SAMPLE_RATE_HZ, grammar).also {
                    Log.i(TAG, "Created grammar Recognizer for '${modelDir.name}': $grammar")
                }
            }.onFailure { err ->
                Log.w(TAG, "Grammar Recognizer failed for '${modelDir.name}', falling back to free-form", err)
            }.getOrNull() ?: Recognizer(model, SAMPLE_RATE_HZ)
        } else {
            Recognizer(model, SAMPLE_RATE_HZ)
        }

        runCatching { recognizer.setWords(true) }
        runCatching { recognizer.setPartialWords(true) }
        return RecognizerSlot(recognizer = recognizer, isEnglish = isEnglish)
    }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        private const val TAG = "ShanchiWakeEngine"
        private const val SAMPLE_RATE_HZ = 16_000.0f
        private const val CHUNK_SAMPLES = 1_600 // 100ms at 16kHz
        private const val BYTES_PER_SAMPLE = 2
        private const val WAKE_COOLDOWN_MS = 2_000L
        private const val VN_WAKE_GRAMMAR =
            """["trợ lý đâu", "chợ lý đâu", "chờ lý đâu", "trở lý đâu", "chở lý đâu", "trợ lý đầu", "chợ lý đầu", "chờ lý đầu", "trở lý đầu", "trợ lý đây", "chợ lý đây", "trợ lý đau", "chợ lý đau", "trợ ly đâu", "chợ ly đâu", "[unk]"]"""
        private const val EN_WAKE_GRAMMAR =
            """["hey assistant", "hey there", "hey you", "hello", "hi", "okay", "yes", "no", "thank you", "[unk]"]"""
    }
}
