package com.shanchi.assistant.voice

import android.util.Log
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.TtsMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class HybridTextToSpeechEngine(
    private val systemEngine: AndroidTextToSpeechEngine,
    private val cloudEngine: CloudTtsEngine,
    private val configProvider: suspend () -> AssistantConfig,
    configFlow: Flow<AssistantConfig>? = null
) : TextToSpeechEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isVietnameseAvailable = MutableStateFlow(false)
    override val isVietnameseAvailable: StateFlow<Boolean> = _isVietnameseAvailable.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    val systemVietnameseAvailable: StateFlow<Boolean> = systemEngine.isVietnameseAvailable

    init {
        if (configFlow != null) {
            scope.launch {
                combine(
                    systemEngine.isReady,
                    systemEngine.isVietnameseAvailable,
                    configFlow
                ) { sysReady, sysVi, config ->
                    val hasCloud = CloudTtsEngine.hasAnyApiKey(config)
                    val ready = when (config.ttsMode) {
                        TtsMode.SYSTEM -> sysReady
                        TtsMode.CLOUD -> hasCloud || sysReady
                        TtsMode.AUTO -> sysReady || hasCloud
                    }
                    val viReady = when (config.ttsMode) {
                        TtsMode.SYSTEM -> sysVi
                        TtsMode.CLOUD -> hasCloud
                        TtsMode.AUTO -> sysVi || hasCloud
                    }
                    ready to viReady
                }.collect { (ready, viReady) ->
                    _isReady.value = ready
                    _isVietnameseAvailable.value = viReady
                }
            }
        } else {
            scope.launch {
                systemEngine.isReady.collect { _isReady.value = it }
            }
            scope.launch {
                systemEngine.isVietnameseAvailable.collect { _isVietnameseAvailable.value = it }
            }
        }
    }

    override suspend fun speak(text: String, languageTag: String): Boolean {
        val config = configProvider()
        return speakWithConfig(text = text, languageTag = languageTag, config = config)
    }

    suspend fun speakWithConfig(
        text: String,
        languageTag: String,
        config: AssistantConfig
    ): Boolean {
        val clean = SpeechTextFormatter.sanitizeForSpeech(text)
        if (clean.isBlank()) return false

        _lastError.value = null
        val hasCloudKey = CloudTtsEngine.hasAnyApiKey(config)
        return when (config.ttsMode) {
            TtsMode.SYSTEM -> {
                Log.i(TAG, "TTS mode=SYSTEM -> AndroidTextToSpeechEngine (lang=$languageTag)")
                val ok = systemEngine.speak(clean, languageTag, allowFallbackLocale = true)
                if (!ok) {
                    _lastError.value = systemEngine.lastError.value
                }
                ok
            }
            TtsMode.CLOUD -> {
                Log.i(TAG, "TTS mode=CLOUD -> CloudTtsEngine (lang=$languageTag, hasKey=$hasCloudKey)")
                if (hasCloudKey && cloudEngine.speakWithConfig(clean, languageTag, config)) {
                    true
                } else {
                    val cloudErr = cloudEngine.lastError.value
                    Log.w(TAG, "Cloud TTS failed or unconfigured, falling back to system TTS")
                    val sysOk = systemEngine.speak(clean, languageTag, allowFallbackLocale = true)
                    if (!sysOk) {
                        _lastError.value = cloudErr ?: systemEngine.lastError.value
                    }
                    sysOk
                }
            }
            TtsMode.AUTO -> {
                val systemSupportsLang = systemEngine.isLanguageAvailable(languageTag)
                if (systemSupportsLang) {
                    Log.i(TAG, "TTS mode=AUTO -> AndroidTextToSpeechEngine (lang=$languageTag)")
                    if (systemEngine.speak(clean, languageTag, allowFallbackLocale = false)) {
                        return true
                    }
                    Log.w(TAG, "System TTS failed during playback; trying Cloud TTS fallback")
                } else {
                    Log.i(TAG, "TTS mode=AUTO -> system lacks $languageTag; using Cloud TTS")
                }

                if (hasCloudKey && cloudEngine.speakWithConfig(clean, languageTag, config)) {
                    return true
                }

                val cloudErr = cloudEngine.lastError.value
                if (!systemSupportsLang && systemEngine.isReady.value) {
                    Log.w(TAG, "Cloud TTS unavailable; last-resort system TTS fallback")
                    val sysOk = systemEngine.speak(clean, languageTag, allowFallbackLocale = true)
                    if (!sysOk) {
                        _lastError.value = cloudErr ?: systemEngine.lastError.value
                    }
                    sysOk
                } else {
                    _lastError.value = cloudErr ?: systemEngine.lastError.value
                        ?: "Chưa có giọng đọc hệ thống hoặc API Key để phát giọng nói."
                    false
                }
            }
        }
    }

    override fun stop() {
        systemEngine.stop()
        cloudEngine.stop()
    }

    override fun release() {
        systemEngine.release()
        cloudEngine.release()
    }

    companion object {
        private const val TAG = "ShanchiTTS"
    }
}
