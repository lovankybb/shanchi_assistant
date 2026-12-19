package com.shanchi.assistant.voice

import kotlinx.coroutines.flow.StateFlow

sealed interface VoiceListeningState {
    data object Idle : VoiceListeningState
    data object Listening : VoiceListeningState
    data class PartialResult(val text: String) : VoiceListeningState
    data class FinalResult(val text: String) : VoiceListeningState
    data class Error(val code: Int, val userMessage: String) : VoiceListeningState
}

interface SpeechToTextEngine {
    val state: StateFlow<VoiceListeningState>
    val audioLevel: StateFlow<Float>
    fun isAvailable(): Boolean
    fun startListening(languageTag: String)
    fun stopListening()
    fun cancel()
    fun release()
}
