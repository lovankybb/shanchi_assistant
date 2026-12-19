package com.shanchi.assistant.voice

import android.content.Context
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
    private var startJob: Job? = null

    init {
        scope.launch {
            systemEngine.state.collect { st ->
                if (activeEngine === systemEngine) {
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
            val selected = selectEngine(config)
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

    private fun selectEngine(config: AssistantConfig): SpeechToTextEngine = when (config.sttMode) {
        SttMode.SYSTEM -> systemEngine
        SttMode.CLOUD_AUDIO -> cloudEngine
        SttMode.AUTO -> {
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

    companion object {
        private const val TAG = "ShanchiSTT"
    }
}
