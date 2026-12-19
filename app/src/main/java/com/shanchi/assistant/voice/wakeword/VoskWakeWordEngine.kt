package com.shanchi.assistant.voice.wakeword

import android.annotation.SuppressLint
import android.media.AudioFormat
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

class VoskWakeWordEngine {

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

            val recognizers = mutableListOf<Recognizer>()
            val audioRecord: AudioRecord
            try {
                audioRecord = withContext(Dispatchers.IO) {
                    for (i in models.indices) {
                        recognizers.add(createRecognizerForModel(models[i], modelDirs[i]))
                    }
                    createAndStartAudioRecord()
                        ?: throw IllegalStateException("Không thể mở micro để nghe từ khóa đánh thức.")
                }
            } catch (e: CancellationException) {
                recognizers.forEach { runCatching { it.close() } }
                throw e
            } catch (e: Exception) {
                recognizers.forEach { runCatching { it.close() } }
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
        recognizers: List<Recognizer>,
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

                val detected = processAudioChunk(
                    recognizers = recognizers,
                    buffer = buffer,
                    read = read,
                    phrases = phrases,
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
            recognizers.forEach { recognizer ->
                runCatching { recognizer.close() }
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
        recognizers: List<Recognizer>,
        buffer: ShortArray,
        read: Int,
        phrases: List<String>,
        onPartialChanged: (Int, String) -> Unit
    ): String? {
        recognizers.forEachIndexed { index, recognizer ->
            val isFinal = recognizer.acceptWaveForm(buffer, read)
            if (isFinal) {
                val finalText = WakePhraseMatcher.extractJsonText(recognizer.result, "text")
                if (finalText.isNotBlank() && finalText != "[unk]") {
                    Log.i(TAG, "Vosk[$index] final: '$finalText'")
                }
                WakePhraseMatcher.matchHypothesis(finalText, phrases)?.let { return it }
            }
            val partialText = WakePhraseMatcher.extractJsonText(recognizer.partialResult, "partial")
            if (partialText.isNotBlank()) {
                onPartialChanged(index, partialText)
            }
            WakePhraseMatcher.matchHypothesis(partialText, phrases)?.let { return it }
        }
        return null
    }

    private fun createRecognizerForModel(model: Model, modelDir: File): Recognizer {
        val grammar = when (modelDir.name) {
            WakeWordModelLang.VN.dirName -> VN_WAKE_GRAMMAR
            WakeWordModelLang.EN.dirName -> EN_WAKE_GRAMMAR
            else -> null
        }
        if (grammar != null) {
            val grammarRec = runCatching {
                Recognizer(model, SAMPLE_RATE_HZ, grammar).also {
                    Log.i(TAG, "Created grammar Recognizer for '${modelDir.name}': $grammar")
                }
            }.onFailure { err ->
                Log.w(TAG, "Grammar Recognizer failed for '${modelDir.name}', falling back to free-form", err)
            }.getOrNull()
            if (grammarRec != null) return grammarRec
        }
        return Recognizer(model, SAMPLE_RATE_HZ)
    }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        private const val TAG = "ShanchiWakeEngine"
        private const val SAMPLE_RATE_HZ = 16_000.0f
        private const val CHUNK_SAMPLES = 1_600 // 100ms at 16kHz
        private const val BYTES_PER_SAMPLE = 2
        private const val WAKE_COOLDOWN_MS = 2_000L
        private const val VN_WAKE_GRAMMAR = """["trợ lý đâu", "[unk]"]"""
        private const val EN_WAKE_GRAMMAR = """["hey assistant", "[unk]"]"""
    }
}
