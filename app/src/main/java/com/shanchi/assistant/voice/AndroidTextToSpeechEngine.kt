package com.shanchi.assistant.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

class AndroidTextToSpeechEngine(
    context: Context
) : TextToSpeechEngine {

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isVietnameseAvailable = MutableStateFlow(true)
    override val isVietnameseAvailable: StateFlow<Boolean> = _isVietnameseAvailable.asStateFlow()

    private var activeDeferred: CompletableDeferred<Unit>? = null
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val viLocale = Locale.forLanguageTag("vi-VN")
                val result = tts?.isLanguageAvailable(viLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
                val hasVi = result >= TextToSpeech.LANG_AVAILABLE
                _isVietnameseAvailable.value = hasVi
                tts?.language = if (hasVi) viLocale else Locale.getDefault()
                tts?.setSpeechRate(1.05f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        activeDeferred?.complete(Unit)
                        activeDeferred = null
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        activeDeferred?.complete(Unit)
                        activeDeferred = null
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        activeDeferred?.complete(Unit)
                        activeDeferred = null
                    }
                })
                _isReady.value = true
            } else {
                _isReady.value = false
            }
        }
    }

    override suspend fun speak(text: String, languageTag: String) {
        val clean = text.trim()
        val engine = tts ?: return
        if (clean.isBlank() || !_isReady.value) return

        val desiredLocale = Locale.forLanguageTag(languageTag)
        val availability = engine.isLanguageAvailable(desiredLocale)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = desiredLocale
        }

        stop()
        val deferred = CompletableDeferred<Unit>()
        activeDeferred = deferred
        val utteranceId = UUID.randomUUID().toString()
        val status = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            activeDeferred = null
            return
        }
        deferred.await()
    }

    override fun stop() {
        runCatching { tts?.stop() }
        activeDeferred?.complete(Unit)
        activeDeferred = null
    }

    override fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        _isReady.value = false
    }
}
