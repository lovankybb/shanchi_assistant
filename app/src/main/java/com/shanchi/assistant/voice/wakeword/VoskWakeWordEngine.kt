package com.shanchi.assistant.voice.wakeword

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecord
import android.util.Log
import com.shanchi.assistant.voice.AudioInputHelper
import com.shanchi.assistant.voice.VoiceAudioCapture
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
    private var activeCapture: VoiceAudioCapture? = null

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
    private var activeExtraVnVariants: List<String> = emptyList()

    @Volatile
    private var activeExtraEnVariants: List<String> = emptyList()

    @Volatile
    private var activeMinAudioPeak: Double = DEFAULT_MIN_WAKE_AUDIO_PEAK

    @Volatile
    private var lastWakeAtMs: Long = 0L

    @Volatile
    private var released: Boolean = false

    fun isRunningFor(
        modelDirs: List<File>,
        phrases: List<String>,
        extraVnVariants: List<String> = emptyList(),
        extraEnVariants: List<String> = emptyList(),
        minAudioPeak: Double = DEFAULT_MIN_WAKE_AUDIO_PEAK
    ): Boolean =
        activeRunning &&
            activeModelPaths == modelDirs.map { it.absolutePath } &&
            activePhrases == phrases &&
            activeExtraVnVariants == extraVnVariants &&
            activeExtraEnVariants == extraEnVariants &&
            activeMinAudioPeak == minAudioPeak

    suspend fun prepareModels(modelDirs: List<File>): Map<String, Model> =
        engineMutex.withLock {
            stopInternalLocked()
            if (released || modelDirs.isEmpty()) return@withLock emptyMap()
            val targetPaths = modelDirs.map { it.absolutePath }
            val models = withContext(Dispatchers.IO) {
                ensureModelsLoadedLocked(targetPaths)
            }
            modelDirs.mapIndexed { idx, dir -> dir.name to models[idx] }.toMap()
        }

    suspend fun start(
        modelDirs: List<File>,
        phrases: List<String>,
        extraVnVariants: List<String> = emptyList(),
        extraEnVariants: List<String> = emptyList(),
        minAudioPeak: Double = DEFAULT_MIN_WAKE_AUDIO_PEAK,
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
            val capture: VoiceAudioCapture
            try {
                capture = withContext(Dispatchers.IO) {
                    for (i in models.indices) {
                        recognizers.add(
                            createRecognizerSlot(
                                model = models[i],
                                modelDir = modelDirs[i],
                                extraVnVariants = extraVnVariants,
                                extraEnVariants = extraEnVariants
                            )
                        )
                    }
                    AudioInputHelper.createVoiceAudioRecord(
                        sampleRateHz = SAMPLE_RATE_HZ.toInt(),
                        chunkSamples = CHUNK_SAMPLES,
                        tag = TAG
                    ) ?: throw IllegalStateException("Không thể mở micro để nghe từ khóa đánh thức.")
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
            activeCapture = capture
            activeModelPaths = targetPaths
            activePhrases = phrases.toList()
            activeExtraVnVariants = extraVnVariants.toList()
            activeExtraEnVariants = extraEnVariants.toList()
            activeMinAudioPeak = minAudioPeak
            activeRunning = true

            readJob = engineScope.launch(Dispatchers.IO) {
                runRecognitionLoop(
                    capture = capture,
                    recognizers = recognizers,
                    phrases = activePhrases,
                    extraVnVariants = activeExtraVnVariants,
                    extraEnVariants = activeExtraEnVariants,
                    minAudioPeak = activeMinAudioPeak,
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
        runCatching { activeCapture?.audioRecord?.stop() }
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
        runCatching { activeCapture?.audioRecord?.stop() }
        if (job != null) {
            job.cancel()
            job.join()
        }
        readJob = null
        activeCapture = null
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

    private fun runRecognitionLoop(
        capture: VoiceAudioCapture,
        recognizers: List<RecognizerSlot>,
        phrases: List<String>,
        extraVnVariants: List<String>,
        extraEnVariants: List<String>,
        minAudioPeak: Double,
        onWakeDetected: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val audioRecord = capture.audioRecord
        val buffer = ShortArray(CHUNK_SAMPLES)
        var matchedPhrase: String? = null
        var loopError: String? = null
        var lastPartialLogged = ""
        var chunksSincePeakLog = 0
        var maxPeakSinceLog = 0
        var recentAudioPeak = 0.0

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
                recentAudioPeak = maxOf(chunkPeak.toDouble(), recentAudioPeak * PEAK_DECAY_PER_CHUNK)
                if (chunkPeak > maxPeakSinceLog) maxPeakSinceLog = chunkPeak
                chunksSincePeakLog++
                if (chunksSincePeakLog >= 50) {
                    Log.d(TAG, "Wake audio peak (5s): $maxPeakSinceLog")
                    chunksSincePeakLog = 0
                    maxPeakSinceLog = 0
                }

                val mediaPlaying = runCatching { audioManager?.isMusicActive == true }.getOrDefault(false)
                val audioSufficient = recentAudioPeak >= minAudioPeak
                val detected = processAudioChunk(
                    recognizers = recognizers,
                    buffer = buffer,
                    read = read,
                    phrases = phrases,
                    extraVnVariants = extraVnVariants,
                    extraEnVariants = extraEnVariants,
                    mediaPlaying = mediaPlaying,
                    audioSufficient = audioSufficient,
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
            AudioInputHelper.stopAndRelease(capture)
            recognizers.forEach { slot ->
                runCatching { slot.recognizer.close() }
            }
            if (activeCapture === capture) {
                activeCapture = null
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
        extraVnVariants: List<String>,
        extraEnVariants: List<String>,
        mediaPlaying: Boolean,
        audioSufficient: Boolean,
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
                            mediaPlaying = mediaPlaying,
                            extraCandidates = extraEnVariants
                        )
                        if (check.reason != "text_mismatch") {
                            Log.i(TAG, "Vosk[$index] EN final check: matched=${check.matched} (${check.reason})")
                        }
                        if (check.matched && audioSufficient) return "hey assistant"
                    }
                } else {
                    if (phrases.any { it.equals("trợ lý đâu", ignoreCase = true) }) {
                        val check = WakePhraseMatcher.verifyTroLyDau(
                            jsonStr = finalJson,
                            isFinal = true,
                            mediaPlaying = mediaPlaying,
                            extraCandidates = extraVnVariants
                        )
                        if (check.reason != "text_mismatch") {
                            Log.i(TAG, "Vosk[$index] VN final check: matched=${check.matched} (${check.reason})")
                        }
                        if (check.matched && audioSufficient) return "trợ lý đâu"
                    } else if (audioSufficient) {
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
                        mediaPlaying = mediaPlaying,
                        extraCandidates = extraEnVariants
                    )
                    if (check.matched && audioSufficient) {
                        Log.i(TAG, "Vosk[$index] EN partial check: matched=true (${check.reason})")
                        return "hey assistant"
                    }
                }
            } else {
                if (phrases.any { it.equals("trợ lý đâu", ignoreCase = true) }) {
                    val check = WakePhraseMatcher.verifyTroLyDau(
                        jsonStr = partialJson,
                        isFinal = false,
                        mediaPlaying = mediaPlaying,
                        extraCandidates = extraVnVariants
                    )
                    if (check.matched && audioSufficient) {
                        Log.i(TAG, "Vosk[$index] VN partial check: matched=true (${check.reason})")
                        return "trợ lý đâu"
                    }
                } else if (audioSufficient) {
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

    private fun createRecognizerSlot(
        model: Model,
        modelDir: File,
        extraVnVariants: List<String>,
        extraEnVariants: List<String>
    ): RecognizerSlot {
        val isEnglish = modelDir.name == WakeWordModelLang.EN.dirName
        val grammar = when (modelDir.name) {
            WakeWordModelLang.VN.dirName -> buildVnGrammar(extraVnVariants)
            WakeWordModelLang.EN.dirName -> buildEnGrammar(extraEnVariants)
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
        private const val WAKE_COOLDOWN_MS = 2_000L
        const val DEFAULT_MIN_WAKE_AUDIO_PEAK = 250.0
        private const val PEAK_DECAY_PER_CHUNK = 0.94

        val BASE_VN_GRAMMAR_ENTRIES = listOf(
            "trợ lý đâu", "chợ lý đâu", "chờ lý đâu", "trở lý đâu", "chở lý đâu",
            "trợ lý đầu", "chợ lý đầu", "chờ lý đầu", "trở lý đầu",
            "trợ lý đây", "chợ lý đây", "trợ lý đau", "chợ lý đau",
            "trợ ly đâu", "chợ ly đâu"
        )

        val BASE_EN_GRAMMAR_ENTRIES = listOf(
            "hey assistant", "hey there", "hey you", "hello", "hi", "okay", "yes", "no", "thank you"
        )

        fun buildVnGrammar(extraVariants: List<String> = emptyList()): String =
            WakePhraseMatcher.buildGrammarJson(BASE_VN_GRAMMAR_ENTRIES, extraVariants)

        fun buildEnGrammar(extraVariants: List<String> = emptyList()): String =
            WakePhraseMatcher.buildGrammarJson(BASE_EN_GRAMMAR_ENTRIES, extraVariants)
    }
}
