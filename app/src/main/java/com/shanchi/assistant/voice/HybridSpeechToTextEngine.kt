package com.shanchi.assistant.voice

import android.content.Context
import android.speech.SpeechRecognizer
import android.util.Log
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.SttMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class HybridSpeechToTextEngine(
    private val context: Context,
    private val systemEngine: AndroidSpeechToTextEngine,
    private val cloudEngine: CloudAudioSttEngine,
    private val configProvider: suspend () -> AssistantConfig
) : SpeechToTextEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<VoiceListeningState>(VoiceListeningState.Idle)
    override val state: StateFlow<VoiceListeningState> = _state.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    override val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    @Volatile
    private var activeEngine: SpeechToTextEngine = systemEngine
    @Volatile
    private var activeLanguage: String = "vi-VN"
    @Volatile
    private var activeMode: SttMode = SttMode.AUTO
    private val failedSystemLanguages = ConcurrentHashMap.newKeySet<String>()
    private var startJob: Job? = null

    init {
        scope.launch {
            systemEngine.state.collect { st ->
                if (activeEngine === systemEngine) {
                    if (st is VoiceListeningState.Error &&
                        activeMode == SttMode.AUTO &&
                        isFallbackEligibleSystemError(st.code)
                    ) {
                        val config = configProvider()
                        if (hasCloudSttKey(config)) {
                            Log.w(
                                TAG,
                                "System STT failed (code=${st.code}) for lang=$activeLanguage; falling back to CloudAudioSttEngine"
                            )
                            failedSystemLanguages.add(activeLanguage)
                            activeEngine = cloudEngine
                            systemEngine.cancel()
                            cloudEngine.startListening(activeLanguage)
                            return@collect
                        }
                    }
                    _state.value = st
                }
            }
        }
        scope.launch {
            cloudEngine.state.collect { st ->
                if (activeEngine === cloudEngine) {
                    _state.value = st
                }
            }
        }
        scope.launch {
            systemEngine.audioLevel.collect { level ->
                if (activeEngine === systemEngine) {
                    _audioLevel.value = level
                }
            }
        }
        scope.launch {
            cloudEngine.audioLevel.collect { level ->
                if (activeEngine === cloudEngine) {
                    _audioLevel.value = level
                }
            }
        }
    }

    override fun isAvailable(): Boolean = true

    override fun startListening(languageTag: String) {
        startJob?.cancel()
        startJob = scope.launch {
            val config = configProvider()
            activeLanguage = languageTag
            activeMode = config.sttMode
            val selected = selectEngine(config, languageTag)
            if (selected !== activeEngine) {
                activeEngine.cancel()
            }
            activeEngine = selected
            Log.i(
                TAG,
                "STT mode=${config.sttMode} -> using ${selected::class.simpleName} (lang=$languageTag)"
            )
            if (selected === systemEngine) {
                systemEngine.startListening(languageTag, config.commandSilenceTimeoutMs)
            } else {
                selected.startListening(languageTag)
            }
        }
    }

    override fun stopListening() {
        activeEngine.stopListening()
    }

    override fun cancel() {
        startJob?.cancel()
        startJob = null
        systemEngine.cancel()
        cloudEngine.cancel()
        _audioLevel.value = 0f
        _state.value = VoiceListeningState.Idle
    }

    override fun release() {
        startJob?.cancel()
        startJob = null
        systemEngine.release()
        cloudEngine.release()
        _audioLevel.value = 0f
        _state.value = VoiceListeningState.Idle
    }

    private fun selectEngine(config: AssistantConfig, languageTag: String): SpeechToTextEngine = when (config.sttMode) {
        SttMode.SYSTEM -> systemEngine
        SttMode.CLOUD_AUDIO -> cloudEngine
        SttMode.AUTO -> {
            if (languageTag in failedSystemLanguages && hasCloudSttKey(config)) {
                Log.i(
                    TAG,
                    "AUTO STT skipping system STT for $languageTag (previously unsupported); using CloudAudioSttEngine"
                )
                cloudEngine
            } else {
                val info = SpeechServiceDiagnostics.inspect(context)
                Log.i(
                    TAG,
                    "AUTO STT inspect: default=${info.defaultService?.flattenToShortString()}, " +
                        "available=${info.availableServices.map { it.flattenToShortString() }}, " +
                        "preferredGoogle=${info.preferredGoogleService?.flattenToShortString()}"
                )
                if (info.hasTrustedSystemService) {
                    systemEngine
                } else {
                    cloudEngine
                }
            }
        }
    }

    private fun hasCloudSttKey(config: AssistantConfig): Boolean =
        config.geminiApiKey.isNotBlank() || config.openAiApiKey.isNotBlank()

    companion object {
        private const val TAG = "ShanchiSTT"

        fun isFallbackEligibleSystemError(errorCode: Int): Boolean = when (errorCode) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
            -1,
            -2 -> true
            else -> false
        }
    }
}
