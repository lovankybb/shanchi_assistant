package com.shanchi.assistant.voice

import kotlinx.coroutines.flow.StateFlow

interface TextToSpeechEngine {
    val isReady: StateFlow<Boolean>
    val isVietnameseAvailable: StateFlow<Boolean>
    suspend fun speak(text: String, languageTag: String = "vi-VN")
    fun stop()
    fun release()
}
