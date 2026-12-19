package com.shanchi.assistant.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

class AndroidTextToSpeechEngine(
    context: Context
) : TextToSpeechEngine {

    private val appContext = context.applicationContext

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isVietnameseAvailable = MutableStateFlow(false)
    override val isVietnameseAvailable: StateFlow<Boolean> = _isVietnameseAvailable.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var activeDeferred: CompletableDeferred<Boolean>? = null
    private var initDeferred: CompletableDeferred<Boolean> = CompletableDeferred()
    private var tts: TextToSpeech? = null

    @Volatile
    private var released = false

    init {
        initEngine(enginePackage = null, allowGoogleFallback = true)
    }

    private fun initEngine(enginePackage: String?, allowGoogleFallback: Boolean) {
        if (released) return
        val label = enginePackage ?: "default"
        var candidate: TextToSpeech? = null
        candidate = TextToSpeech(
            appContext,
            { status ->
                if (released) {
                    runCatching { candidate?.shutdown() }
                    return@TextToSpeech
                }
                if (status != TextToSpeech.SUCCESS) {
                    Log.w(TAG, "TextToSpeech init failed (engine=$label, status=$status)")
                    val canTryGoogle = allowGoogleFallback && enginePackage != GOOGLE_TTS_PACKAGE
                    if (canTryGoogle && hasInstalledEngine(candidate, GOOGLE_TTS_PACKAGE)) {
                        runCatching { candidate?.shutdown() }
                        initEngine(GOOGLE_TTS_PACKAGE, allowGoogleFallback = false)
                        return@TextToSpeech
                    }
                    _isReady.value = false
                    _isVietnameseAvailable.value = false
                    _lastError.value = "Thiết bị chưa cài dịch vụ giọng đọc hệ thống (ví dụ: Speech Recognition & Synthesis from Google)."
                    initDeferred.complete(false)
                    return@TextToSpeech
                }

                val activeTts = candidate ?: return@TextToSpeech
                val viLocale = Locale.forLanguageTag("vi-VN")
                val viAvailability = runCatching { activeTts.isLanguageAvailable(viLocale) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                val hasVi = viAvailability >= TextToSpeech.LANG_AVAILABLE

                if (!hasVi && allowGoogleFallback && enginePackage != GOOGLE_TTS_PACKAGE) {
                    val defaultEngine = runCatching { activeTts.defaultEngine }.getOrNull()
                    if (defaultEngine != GOOGLE_TTS_PACKAGE && hasInstalledEngine(activeTts, GOOGLE_TTS_PACKAGE)) {
                        Log.i(TAG, "Default TTS ($defaultEngine) lacks vi-VN ($viAvailability); switching to Google TTS")
                        runCatching { activeTts.shutdown() }
                        initEngine(GOOGLE_TTS_PACKAGE, allowGoogleFallback = false)
                        return@TextToSpeech
                    }
                }

                configureTts(activeTts, hasVi, viLocale)
                tts = activeTts
                _isVietnameseAvailable.value = hasVi
                _isReady.value = true
                _lastError.value = if (hasVi) {
                    null
                } else {
                    "Bộ đọc hệ thống chưa có gói giọng tiếng Việt (vi-VN)."
                }
                initDeferred.complete(true)
                Log.i(
                    TAG,
                    "TextToSpeech ready (engine=${runCatching { activeTts.defaultEngine }.getOrNull() ?: label}, viAvailable=$hasVi, code=$viAvailability)"
                )
            },
            enginePackage
        )
    }

    private fun hasInstalledEngine(instance: TextToSpeech?, targetPackage: String): Boolean {
        val engines = runCatching { instance?.engines }.getOrNull().orEmpty()
        if (engines.any { it.name == targetPackage }) return true
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.queryIntentServices(intent, 0)
            }
        }.getOrNull().orEmpty()
        return resolved.any { it.serviceInfo?.packageName == targetPackage }
    }

    private fun configureTts(engine: TextToSpeech, hasVi: Boolean, viLocale: Locale) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        runCatching { engine.setAudioAttributes(attrs) }
        engine.language = if (hasVi) viLocale else Locale.getDefault()
        engine.setSpeechRate(1.05f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                activeDeferred?.complete(true)
                activeDeferred = null
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                Log.w(TAG, "TTS utterance error (utteranceId=$utteranceId)")
                activeDeferred?.complete(false)
                activeDeferred = null
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(TAG, "TTS utterance error code=$errorCode (utteranceId=$utteranceId)")
                activeDeferred?.complete(false)
                activeDeferred = null
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                activeDeferred?.complete(false)
                activeDeferred = null
            }
        })
    }

    fun isLanguageAvailable(languageTag: String): Boolean {
        val engine = tts ?: return false
        if (!_isReady.value) return false
        val locale = Locale.forLanguageTag(languageTag)
        val availability = runCatching { engine.isLanguageAvailable(locale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return availability >= TextToSpeech.LANG_AVAILABLE
    }

    override suspend fun speak(text: String, languageTag: String): Boolean =
        speak(text = text, languageTag = languageTag, allowFallbackLocale = false)

    suspend fun speak(
        text: String,
        languageTag: String = "vi-VN",
        allowFallbackLocale: Boolean = false
    ): Boolean {
        val clean = SpeechTextFormatter.sanitizeForSpeech(text)
        if (clean.isBlank() || released) return false

        if (!_isReady.value && !initDeferred.isCompleted) {
            withTimeoutOrNull(INIT_WAIT_TIMEOUT_MS) {
                initDeferred.await()
            }
        }

        val engine = tts ?: run {
            _lastError.value = "Thiết bị chưa cài dịch vụ giọng đọc hệ thống."
            return false
        }
        if (!_isReady.value) {
            _lastError.value = "Dịch vụ giọng đọc hệ thống chưa sẵn sàng."
            return false
        }

        val desiredLocale = Locale.forLanguageTag(languageTag)
        val availability = runCatching { engine.isLanguageAvailable(desiredLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)

        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = desiredLocale
        } else if (!allowFallbackLocale) {
            Log.w(TAG, "System TTS does not support $languageTag (availability=$availability)")
            _lastError.value = "Bộ đọc hệ thống chưa hỗ trợ ngôn ngữ $languageTag."
            return false
        } else {
            Log.w(TAG, "System TTS lacks $languageTag ($availability); using default locale")
        }

        _lastError.value = null

        val maxChunk = runCatching { TextToSpeech.getMaxSpeechInputLength() }
            .getOrDefault(3_500)
            .coerceIn(500, 3_500)
        val chunks = SpeechTextFormatter.chunkForTts(clean, maxChunk)
        if (chunks.isEmpty()) return false

        stop()

        return try {
            for (chunk in chunks) {
                val deferred = CompletableDeferred<Boolean>()
                activeDeferred = deferred
                val utteranceId = UUID.randomUUID().toString()
                val status = engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (status != TextToSpeech.SUCCESS) {
                    Log.w(TAG, "engine.speak returned error status=$status")
                    _lastError.value = "Bộ đọc hệ thống trả về lỗi (mã $status)."
                    activeDeferred = null
                    return false
                }
                val timeoutMs = maxOf(8_000L, chunk.length * 180L)
                val completed = withTimeoutOrNull(timeoutMs) {
                    deferred.await()
                }
                if (completed == null) {
                    Log.w(TAG, "System TTS timed out after ${timeoutMs}ms")
                    _lastError.value = "Bộ đọc hệ thống phản hồi quá chậm."
                    if (activeDeferred === deferred) {
                        activeDeferred = null
                    }
                    runCatching { engine.stop() }
                    return false
                }
                if (!completed) {
                    _lastError.value = "Bộ đọc hệ thống không phát được âm thanh."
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
        runCatching { tts?.stop() }
        activeDeferred?.complete(false)
        activeDeferred = null
    }

    override fun release() {
        released = true
        stop()
        initDeferred.complete(false)
        runCatching { tts?.shutdown() }
        tts = null
        _isReady.value = false
        _isVietnameseAvailable.value = false
    }

    companion object {
        private const val TAG = "ShanchiTTS"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        private const val INIT_WAIT_TIMEOUT_MS = 2_500L
    }
}
