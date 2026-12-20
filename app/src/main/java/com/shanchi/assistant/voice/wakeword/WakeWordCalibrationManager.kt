package com.shanchi.assistant.voice.wakeword

import android.util.Log
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.settings.SettingsRepository
import com.shanchi.assistant.voice.AssistantAudioFocusManager
import com.shanchi.assistant.voice.AudioInputHelper
import com.shanchi.assistant.voice.CloudAudioSttEngine
import com.shanchi.assistant.voice.VoiceAudioCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.vosk.Recognizer
import java.util.Locale
import kotlin.math.abs

data class WakeCalibrationSample(
    val lang: WakeWordModelLang,
    val targetPhrase: String,
    val attemptIndex: Int,
    val audioPeak: Int,
    val audioRms: Double,
    val freeformText: String,
    val freeformTokens: List<VoskWordToken>,
    val grammarText: String,
    val grammarMatched: Boolean,
    val grammarRejectReason: String,
    val matchedViaPartial: Boolean
) {
    val avgFreeformConf: Float?
        get() = if (freeformTokens.isEmpty()) null else freeformTokens.map { it.conf }.average().toFloat()
}

data class WakeNoiseBaseline(
    val maxPeak: Int,
    val avgRms: Double,
    val maxRms: Double
)

data class WakeCalibrationSummary(
    val baseline: WakeNoiseBaseline?,
    val vnSamples: List<WakeCalibrationSample>,
    val enSamples: List<WakeCalibrationSample>,
    val vnHitCount: Int,
    val enHitCount: Int,
    val suggestedVnVariants: List<String>,
    val suggestedEnVariants: List<String>,
    val topVnRejectReasons: List<Pair<String, Int>>,
    val topEnRejectReasons: List<Pair<String, Int>>,
    val recommendedMinPeak: Int
) {
    fun formatReportText(): String = buildString {
        appendLine("=== BÁO CÁO HIỆU CHỈNH WAKE WORD (SHANCHI) ===")
        baseline?.let {
            appendLine(
                "Nền im lặng (2s): maxPeak=${it.maxPeak}, avgRms=${it.avgRms.toInt()}, maxRms=${it.maxRms.toInt()}"
            )
        }
        appendLine("Ngưỡng minAudioPeak đề xuất: $recommendedMinPeak")
        appendLine()

        appendSection(
            title = "1. \"Trợ lý đâu\"",
            samples = vnSamples,
            hitCount = vnHitCount,
            topReasons = topVnRejectReasons,
            suggestedVariants = suggestedVnVariants
        )
        appendLine()
        appendSection(
            title = "2. \"Hey assistant\"",
            samples = enSamples,
            hitCount = enHitCount,
            topReasons = topEnRejectReasons,
            suggestedVariants = suggestedEnVariants
        )
    }.trimEnd()

    private fun StringBuilder.appendSection(
        title: String,
        samples: List<WakeCalibrationSample>,
        hitCount: Int,
        topReasons: List<Pair<String, Int>>,
        suggestedVariants: List<String>
    ) {
        appendLine("$title — Đạt: $hitCount/${samples.size}")
        if (topReasons.isNotEmpty()) {
            val reasonsText = topReasons.joinToString(", ") { "${it.first} (${it.second})" }
            appendLine("Lý do trượt phổ biến: $reasonsText")
        }
        if (suggestedVariants.isNotEmpty()) {
            appendLine("Biến thể đề xuất thêm: ${suggestedVariants.joinToString(" | ")}")
        }
        for (sample in samples) {
            val status = if (sample.grammarMatched) {
                if (sample.matchedViaPartial) "PASS(partial)" else "PASS(final)"
            } else {
                "MISS(${sample.grammarRejectReason})"
            }
            val confLabel = sample.avgFreeformConf?.let {
                String.format(Locale.US, "%.2f", it)
            } ?: "-"
            appendLine(
                "  #${sample.attemptIndex} [$status] peak=${sample.audioPeak} rms=${sample.audioRms.toInt()} " +
                    "conf=$confLabel | free='${sample.freeformText}' | gram='${sample.grammarText}'"
            )
        }
    }
}

object WakeCalibrationAnalyzer {

    fun summarize(
        baseline: WakeNoiseBaseline?,
        vnSamples: List<WakeCalibrationSample>,
        enSamples: List<WakeCalibrationSample>,
        currentMinPeak: Int = AssistantConfig.DEFAULT_WAKE_MIN_AUDIO_PEAK
    ): WakeCalibrationSummary {
        val vnHits = vnSamples.count { it.grammarMatched }
        val enHits = enSamples.count { it.grammarMatched }

        val missedVnFreeform = vnSamples
            .filter { !it.grammarMatched }
            .map { it.freeformText }
        val missedEnFreeform = enSamples
            .filter { !it.grammarMatched }
            .map { it.freeformText }

        val suggestedVn = WakePhraseMatcher.sanitizeLearnedVariants(
            isEnglish = false,
            rawSamples = missedVnFreeform
        )
        val suggestedEn = WakePhraseMatcher.sanitizeLearnedVariants(
            isEnglish = true,
            rawSamples = missedEnFreeform
        )

        val recommendedPeak = computeRecommendedMinPeak(
            baseline = baseline,
            samples = vnSamples + enSamples,
            fallback = currentMinPeak
        )

        return WakeCalibrationSummary(
            baseline = baseline,
            vnSamples = vnSamples,
            enSamples = enSamples,
            vnHitCount = vnHits,
            enHitCount = enHits,
            suggestedVnVariants = suggestedVn,
            suggestedEnVariants = suggestedEn,
            topVnRejectReasons = countRejectReasons(vnSamples),
            topEnRejectReasons = countRejectReasons(enSamples),
            recommendedMinPeak = recommendedPeak
        )
    }

    private fun countRejectReasons(samples: List<WakeCalibrationSample>): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        for (sample in samples) {
            if (sample.grammarMatched) continue
            val normalized = sample.grammarRejectReason.substringBefore("(").ifBlank { "unknown" }
            counts[normalized] = (counts[normalized] ?: 0) + 1
        }
        return counts.entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
    }

    private fun computeRecommendedMinPeak(
        baseline: WakeNoiseBaseline?,
        samples: List<WakeCalibrationSample>,
        fallback: Int
    ): Int {
        val voicePeaks = samples.map { it.audioPeak }.filter { it > 0 }.sorted()
        if (voicePeaks.isEmpty()) {
            return baseline?.let {
                AssistantConfig.clampWakeMinAudioPeak((it.maxPeak * 1.45).toInt())
            } ?: AssistantConfig.clampWakeMinAudioPeak(fallback)
        }

        // Use lower-quartile voice peak so one extra-soft whisper doesn't collapse the noise gate.
        val q25Index = ((voicePeaks.size - 1) * 0.25).toInt()
        val refVoicePeak = voicePeaks[q25Index]
        val voiceCeiling = (refVoicePeak * 0.45).toInt()

        val raw = if (baseline != null) {
            val noiseFloorGuard = (baseline.maxPeak * 1.45).toInt()
            if (noiseFloorGuard <= voiceCeiling) {
                noiseFloorGuard
            } else {
                // If ambient noise is very close to voice peak, sit safely midway below voice.
                ((baseline.maxPeak + refVoicePeak) / 2).coerceAtMost(refVoicePeak - 50)
            }
        } else {
            voiceCeiling
        }

        return AssistantConfig.clampWakeMinAudioPeak(raw.coerceAtLeast(150))
    }
}

class WakeWordCalibrationManager(
    private val modelManager: WakeWordModelManager,
    private val wakeWordEngine: VoskWakeWordEngine,
    private val wakeWordController: WakeWordController,
    private val audioFocusManager: AssistantAudioFocusManager,
    private val settingsRepository: SettingsRepository
) {
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _livePeak = MutableStateFlow(0)
    val livePeak: StateFlow<Int> = _livePeak.asStateFlow()

    private val _liveFreeformText = MutableStateFlow("")
    val liveFreeformText: StateFlow<String> = _liveFreeformText.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var activeCapture: VoiceAudioCapture? = null

    suspend fun enterCalibrationSession() {
        _lastError.value = null
        wakeWordController.pauseForCalibration()
        audioFocusManager.acquire()
    }

    fun exitCalibrationSession() {
        requestStopCurrentCapture()
        _isRecording.value = false
        _audioLevel.value = 0f
        _livePeak.value = 0
        _liveFreeformText.value = ""
        audioFocusManager.release()
        wakeWordController.resumeAfterCalibration()
    }

    fun requestStopCurrentCapture() {
        stopRequested = true
        runCatching { activeCapture?.audioRecord?.stop() }
    }

    suspend fun measureNoiseBaseline(durationMs: Long = 2_000L): WakeNoiseBaseline? {
        _lastError.value = null
        stopRequested = false
        _isRecording.value = true
        _livePeak.value = 0
        _audioLevel.value = 0f
        _liveFreeformText.value = ""

        return try {
            withContext(Dispatchers.IO) {
                val capture = AudioInputHelper.createVoiceAudioRecord(
                    sampleRateHz = SAMPLE_RATE_HZ,
                    chunkSamples = CHUNK_SAMPLES,
                    tag = TAG
                ) ?: run {
                    _lastError.value = "Không thể mở micro để đo độ ồn nền."
                    return@withContext null
                }

                activeCapture = capture
                val buffer = ShortArray(CHUNK_SAMPLES)
                val startMs = System.currentTimeMillis()
                var maxPeak = 0
                var maxRms = 0.0
                var sumRms = 0.0
                var chunks = 0

                try {
                    while (!stopRequested && (System.currentTimeMillis() - startMs) < durationMs) {
                        val read = capture.audioRecord.read(buffer, 0, buffer.size)
                        if (read <= 0) continue
                        val peak = computePeak(buffer, read)
                        val rms = CloudAudioSttEngine.computeRms(buffer, read)
                        if (peak > maxPeak) maxPeak = peak
                        if (rms > maxRms) maxRms = rms
                        sumRms += rms
                        chunks++
                        _livePeak.value = peak
                        _audioLevel.value = (rms / 3_000.0).toFloat().coerceIn(0f, 1f)
                    }
                } finally {
                    AudioInputHelper.stopAndRelease(capture)
                    if (activeCapture === capture) activeCapture = null
                }

                if (chunks == 0) null else WakeNoiseBaseline(
                    maxPeak = maxPeak,
                    avgRms = sumRms / chunks,
                    maxRms = maxRms
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed measuring noise baseline", e)
            _lastError.value = e.message ?: "Lỗi khi đo độ ồn nền."
            null
        } finally {
            _isRecording.value = false
            _audioLevel.value = 0f
        }
    }

    suspend fun captureAttempt(
        lang: WakeWordModelLang,
        attemptIndex: Int,
        baseline: WakeNoiseBaseline?,
        maxDurationMs: Long = 4_000L,
        silenceAfterSpeechMs: Long = 900L
    ): WakeCalibrationSample? {
        _lastError.value = null
        val modelDir = modelManager.getModelDir(lang)
        if (modelDir == null) {
            _lastError.value = "Chưa tải mô hình ${lang.label}. Hãy tải mô hình trước khi hiệu chỉnh."
            return null
        }

        val config = settingsRepository.currentConfig()
        val isEnglish = lang == WakeWordModelLang.EN
        val targetPhrase = if (isEnglish) AssistantConfig.WAKE_PHRASE_EN else AssistantConfig.WAKE_PHRASE_VI
        val extraVariants = if (isEnglish) config.customEnWakeVariants else config.customVnWakeVariants
        val grammar = if (isEnglish) {
            VoskWakeWordEngine.buildEnGrammar(extraVariants)
        } else {
            VoskWakeWordEngine.buildVnGrammar(extraVariants)
        }

        stopRequested = false
        _isRecording.value = true
        _livePeak.value = 0
        _audioLevel.value = 0f
        _liveFreeformText.value = ""

        return try {
            val models = wakeWordEngine.prepareModels(listOf(modelDir))
            val model = models[modelDir.name]
            if (model == null) {
                _lastError.value = "Không nạp được mô hình ${lang.label}."
                return null
            }

            withContext(Dispatchers.IO) {
                val freeform = Recognizer(model, SAMPLE_RATE_HZ.toFloat()).apply {
                    runCatching { setWords(true) }
                    runCatching { setPartialWords(true) }
                }
                val grammarRec = Recognizer(model, SAMPLE_RATE_HZ.toFloat(), grammar).apply {
                    runCatching { setWords(true) }
                    runCatching { setPartialWords(true) }
                }

                val capture = AudioInputHelper.createVoiceAudioRecord(
                    sampleRateHz = SAMPLE_RATE_HZ,
                    chunkSamples = CHUNK_SAMPLES,
                    tag = TAG
                )
                if (capture == null) {
                    runCatching { freeform.close() }
                    runCatching { grammarRec.close() }
                    _lastError.value = "Không thể mở micro để thu âm."
                    return@withContext null
                }

                activeCapture = capture
                val buffer = ShortArray(CHUNK_SAMPLES)
                val startMs = System.currentTimeMillis()
                var maxPeak = 0
                var sumRms = 0.0
                var chunks = 0
                var speechDetected = false
                var lastSpeechMs = 0L
                val speechStartRms = maxOf(220.0, (baseline?.maxRms ?: 120.0) * 1.8)

                var freeformFinalParts = mutableListOf<String>()
                var freeformFinalTokens = mutableListOf<VoskWordToken>()
                var latestFreeformPartial = ""
                var latestFreeformPartialTokens: List<VoskWordToken> = emptyList()

                var grammarFinalParts = mutableListOf<String>()
                var latestGrammarPartial = ""
                var matchedViaPartial = false
                var matchedViaFinal = false
                var bestRejectReason = "text_mismatch"

                try {
                    while (!stopRequested && (System.currentTimeMillis() - startMs) < maxDurationMs) {
                        val read = capture.audioRecord.read(buffer, 0, buffer.size)
                        if (read <= 0) continue

                        val peak = computePeak(buffer, read)
                        val rms = CloudAudioSttEngine.computeRms(buffer, read)
                        if (peak > maxPeak) maxPeak = peak
                        sumRms += rms
                        chunks++
                        _livePeak.value = peak
                        _audioLevel.value = (rms / 3_000.0).toFloat().coerceIn(0f, 1f)

                        val nowMs = System.currentTimeMillis()
                        if (rms >= speechStartRms || peak >= (baseline?.maxPeak ?: 250) * 1.6) {
                            speechDetected = true
                            lastSpeechMs = nowMs
                        }

                        if (freeform.acceptWaveForm(buffer, read)) {
                            val json = freeform.result
                            val txt = WakePhraseMatcher.extractJsonText(json, "text")
                            if (txt.isNotBlank() && txt != "[unk]") {
                                freeformFinalParts.add(txt)
                                freeformFinalTokens.addAll(WakePhraseMatcher.parseWordTokens(json, "result"))
                            }
                        } else {
                            val pJson = freeform.partialResult
                            val pTxt = WakePhraseMatcher.extractJsonText(pJson, "partial")
                            if (pTxt.isNotBlank() && pTxt != "[unk]") {
                                latestFreeformPartial = pTxt
                                latestFreeformPartialTokens = WakePhraseMatcher.parseWordTokens(pJson, "partial_result")
                                val combined = (freeformFinalParts + pTxt).joinToString(" ").trim()
                                _liveFreeformText.value = combined
                            }
                        }

                        if (grammarRec.acceptWaveForm(buffer, read)) {
                            val gJson = grammarRec.result
                            val gTxt = WakePhraseMatcher.extractJsonText(gJson, "text")
                            if (gTxt.isNotBlank() && gTxt != "[unk]") {
                                grammarFinalParts.add(gTxt)
                            }
                            val check = verifyGrammar(isEnglish, gJson, isFinal = true, extraVariants = extraVariants)
                            if (check.matched) {
                                matchedViaFinal = true
                            } else if (check.reason != "text_mismatch") {
                                bestRejectReason = check.reason
                            }
                        } else {
                            val gpJson = grammarRec.partialResult
                            val gpTxt = WakePhraseMatcher.extractJsonText(gpJson, "partial")
                            if (gpTxt.isNotBlank() && gpTxt != "[unk]") {
                                latestGrammarPartial = gpTxt
                            }
                            val check = verifyGrammar(isEnglish, gpJson, isFinal = false, extraVariants = extraVariants)
                            if (check.matched) {
                                matchedViaPartial = true
                            } else if (check.reason != "text_mismatch" && bestRejectReason == "text_mismatch") {
                                bestRejectReason = check.reason
                            }
                        }

                        if (speechDetected && (nowMs - lastSpeechMs) >= silenceAfterSpeechMs && (nowMs - startMs) >= 900L) {
                            break
                        }
                    }

                    // Flush trailing hypothesis from both recognizers
                    val freeEndJson = freeform.finalResult
                    val freeEndText = WakePhraseMatcher.extractJsonText(freeEndJson, "text")
                    if (freeEndText.isNotBlank() && freeEndText != "[unk]") {
                        freeformFinalParts.add(freeEndText)
                        freeformFinalTokens.addAll(WakePhraseMatcher.parseWordTokens(freeEndJson, "result"))
                    }

                    val gramEndJson = grammarRec.finalResult
                    val gramEndText = WakePhraseMatcher.extractJsonText(gramEndJson, "text")
                    if (gramEndText.isNotBlank() && gramEndText != "[unk]") {
                        grammarFinalParts.add(gramEndText)
                    }
                    val endCheck = verifyGrammar(isEnglish, gramEndJson, isFinal = true, extraVariants = extraVariants)
                    if (endCheck.matched) {
                        matchedViaFinal = true
                    } else if (endCheck.reason != "text_mismatch") {
                        bestRejectReason = endCheck.reason
                    }
                } finally {
                    AudioInputHelper.stopAndRelease(capture)
                    if (activeCapture === capture) activeCapture = null
                    runCatching { freeform.close() }
                    runCatching { grammarRec.close() }
                }

                val finalFreeText = if (freeformFinalParts.isNotEmpty()) {
                    freeformFinalParts.joinToString(" ").trim()
                } else {
                    latestFreeformPartial.trim()
                }
                val finalFreeTokens = if (freeformFinalTokens.isNotEmpty()) {
                    freeformFinalTokens
                } else {
                    latestFreeformPartialTokens
                }
                val finalGrammarText = if (grammarFinalParts.isNotEmpty()) {
                    grammarFinalParts.joinToString(" ").trim()
                } else {
                    latestGrammarPartial.trim()
                }

                val audioSufficient = maxPeak >= config.wakeMinAudioPeak
                val matched = (matchedViaFinal || matchedViaPartial) && audioSufficient
                val rejectReason = when {
                    matched -> "ok"
                    (matchedViaFinal || matchedViaPartial) && !audioSufficient ->
                        "audio_too_quiet(peak=$maxPeak<${config.wakeMinAudioPeak})"
                    else -> bestRejectReason
                }

                _liveFreeformText.value = finalFreeText
                WakeCalibrationSample(
                    lang = lang,
                    targetPhrase = targetPhrase,
                    attemptIndex = attemptIndex,
                    audioPeak = maxPeak,
                    audioRms = if (chunks > 0) sumRms / chunks else 0.0,
                    freeformText = finalFreeText,
                    freeformTokens = finalFreeTokens,
                    grammarText = finalGrammarText,
                    grammarMatched = matched,
                    grammarRejectReason = rejectReason,
                    matchedViaPartial = matchedViaPartial && !matchedViaFinal
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed capturing wake calibration attempt", e)
            _lastError.value = e.message ?: "Lỗi khi ghi âm mẫu hiệu chỉnh."
            null
        } finally {
            _isRecording.value = false
            _audioLevel.value = 0f
        }
    }

    private fun verifyGrammar(
        isEnglish: Boolean,
        jsonStr: String,
        isFinal: Boolean,
        extraVariants: List<String>
    ): EnWakeCheckResult = if (isEnglish) {
        WakePhraseMatcher.verifyHeyAssistant(
            jsonStr = jsonStr,
            isFinal = isFinal,
            mediaPlaying = false,
            extraCandidates = extraVariants
        )
    } else {
        WakePhraseMatcher.verifyTroLyDau(
            jsonStr = jsonStr,
            isFinal = isFinal,
            mediaPlaying = false,
            extraCandidates = extraVariants
        )
    }

    private fun computePeak(buffer: ShortArray, length: Int): Int {
        var peak = 0
        for (i in 0 until length) {
            val v = abs(buffer[i].toInt())
            if (v > peak) peak = v
        }
        return peak
    }

    companion object {
        private const val TAG = "ShanchiWakeCalib"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_SAMPLES = 1_600
        const val TARGET_ATTEMPTS_PER_PHRASE = 10
    }
}
