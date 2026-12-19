package com.shanchi.assistant.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.shanchi.assistant.core.model.AssistantConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AndroidSpeechToTextEngine(
    private val context: Context,
    private val configProvider: (suspend () -> AssistantConfig)? = null
) : SpeechToTextEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<VoiceListeningState>(VoiceListeningState.Idle)
    override val state: StateFlow<VoiceListeningState> = _state.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    override val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var activeComponent: ComponentName? = null
    private var startJob: Job? = null
    private var sessionPeakRmsDb: Float = Float.NEGATIVE_INFINITY
    private var rmsSampleCount: Int = 0

    override fun isAvailable(): Boolean {
        val info = SpeechServiceDiagnostics.inspect(context)
        return info.availableServices.isNotEmpty() || SpeechRecognizer.isRecognitionAvailable(context)
    }

    override fun startListening(languageTag: String) {
        startListeningInternal(languageTag, silenceTimeoutMs = null)
    }

    fun startListening(languageTag: String, silenceTimeoutMs: Long) {
        startListeningInternal(languageTag, silenceTimeoutMs = silenceTimeoutMs)
    }

    private fun startListeningInternal(languageTag: String, silenceTimeoutMs: Long?) {
        startJob?.cancel()
        startJob = scope.launch {
            val silenceMs = silenceTimeoutMs
                ?: configProvider?.invoke()?.commandSilenceTimeoutMs
                ?: AssistantConfig.DEFAULT_COMMAND_SILENCE_MS
            if (!isActive) return@launch
            beginRecognizerListening(languageTag, silenceMs)
        }
    }

    private fun beginRecognizerListening(languageTag: String, silenceMs: Long) {
        val info = SpeechServiceDiagnostics.inspect(context)
        Log.i(
            TAG,
            "System STT startListening: default=${info.defaultService?.flattenToShortString()}, " +
                "available=${info.availableServices.map { it.flattenToShortString() }}, " +
                "preferredGoogle=${info.preferredGoogleService?.flattenToShortString()}, " +
                "silenceMs=$silenceMs"
        )

        if (info.availableServices.isEmpty() && !SpeechRecognizer.isRecognitionAvailable(context)) {
            _state.value = VoiceListeningState.Error(
                code = -1,
                userMessage = "Thiết bị chưa có dịch vụ nhận diện giọng nói hệ thống. Hãy cài 'Speech Recognition & Synthesis from Google' hoặc dùng chế độ Cloud STT."
            )
            return
        }

        // Warn immediately if only an untrusted third-party RecognitionService (e.g. Claude) exists
        if (info.preferredGoogleService == null && info.availableServices.isNotEmpty()) {
            val names = info.availableServices.joinToString { it.packageName }
            Log.w(TAG, "No Google RecognitionService found; available=$names")
        }

        val desiredComponent = info.preferredGoogleService
        if (recognizer == null || activeComponent != desiredComponent) {
            destroyRecognizerLocked()
            recognizer = createRecognizer(desiredComponent)
            activeComponent = desiredComponent
        }

        sessionPeakRmsDb = Float.NEGATIVE_INFINITY
        rmsSampleCount = 0
        _state.value = VoiceListeningState.Listening

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
        }
        runCatching { recognizer?.startListening(intent) }
            .onFailure { err ->
                Log.e(TAG, "startListening threw exception", err)
                destroyRecognizerLocked()
                _state.value = VoiceListeningState.Error(
                    code = -2,
                    userMessage = "Không khởi động được dịch vụ nhận diện giọng nói hệ thống."
                )
            }
    }

    override fun stopListening() {
        runOnMain {
            runCatching { recognizer?.stopListening() }
        }
    }

    override fun cancel() {
        startJob?.cancel()
        startJob = null
        runOnMain {
            runCatching { recognizer?.cancel() }
            _audioLevel.value = 0f
            _state.value = VoiceListeningState.Idle
        }
    }

    override fun release() {
        startJob?.cancel()
        startJob = null
        runOnMain {
            destroyRecognizerLocked()
            _audioLevel.value = 0f
            _state.value = VoiceListeningState.Idle
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun destroyRecognizerLocked() {
        runCatching { recognizer?.destroy() }
        recognizer = null
        activeComponent = null
    }

    private fun createRecognizer(preferredComponent: ComponentName?): SpeechRecognizer {
        val instance = if (preferredComponent != null) {
            Log.i(TAG, "Creating SpeechRecognizer bound to ${preferredComponent.flattenToShortString()}")
            SpeechRecognizer.createSpeechRecognizer(context, preferredComponent)
        } else {
            Log.i(TAG, "Creating default SpeechRecognizer")
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        return instance.apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    Log.i(TAG, "onReadyForSpeech")
                    sessionPeakRmsDb = Float.NEGATIVE_INFINITY
                    rmsSampleCount = 0
                    _state.value = VoiceListeningState.Listening
                }

                override fun onBeginningOfSpeech() {
                    Log.i(TAG, "onBeginningOfSpeech")
                }

                override fun onRmsChanged(rmsdB: Float) {
                    rmsSampleCount++
                    if (rmsdB > sessionPeakRmsDb) {
                        sessionPeakRmsDb = rmsdB
                    }
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    _audioLevel.value = normalized
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    Log.i(TAG, "onEndOfSpeech")
                    _audioLevel.value = 0f
                }

                override fun onError(error: Int) {
                    Log.w(TAG, "SpeechRecognizer onError code=$error")
                    _audioLevel.value = 0f
                    // Recreate recognizer cleanly after errors to avoid ERROR_RECOGNIZER_BUSY loops.
                    destroyRecognizerLocked()

                    val info = SpeechServiceDiagnostics.inspect(context)
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Lỗi thu âm micro."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Chưa cấp quyền micro."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Lỗi mạng khi nhận diện giọng nói."
                        SpeechRecognizer.ERROR_NO_MATCH -> "Mình chưa nghe rõ, bạn nói lại giúp nhé."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Không nghe thấy giọng nói."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Bộ nhận diện đang bận, thử lại sau giây lát."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Dịch vụ hệ thống chưa hỗ trợ ngôn ngữ này."
                        else -> if (!info.hasTrustedSystemService) {
                            "Dịch vụ STT mặc định trên máy (${info.defaultService?.packageName ?: "không rõ"}) không hỗ trợ. Hãy chọn chế độ 'Cloud STT' hoặc 'Tự động' trong Cài đặt."
                        } else {
                            "Không nhận diện được giọng nói (mã $error)."
                        }
                    }
                    _state.value = VoiceListeningState.Error(error, message)
                }

                override fun onResults(results: Bundle?) {
                    _audioLevel.value = 0f
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    val confidence = results
                        ?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                        ?.firstOrNull()
                    Log.i(
                        TAG,
                        "onResults: '$text' (peakRmsDb=$sessionPeakRmsDb, samples=$rmsSampleCount, conf=$confidence)"
                    )

                    if (text.isBlank()) {
                        _state.value = VoiceListeningState.Error(
                            SpeechRecognizer.ERROR_NO_MATCH,
                            "Mình chưa nghe rõ, bạn nói lại giúp nhé."
                        )
                    } else {
                        _state.value = VoiceListeningState.FinalResult(text)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        _state.value = VoiceListeningState.PartialResult(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    companion object {
        private const val TAG = "ShanchiSTT"
    }
}
