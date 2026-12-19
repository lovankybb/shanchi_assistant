package com.shanchi.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAudioSttParserTest {

    @Test
    fun parsesGeminiAudioTranscription() {
        val raw = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "Bật đèn pin giúp tôi\n" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val result = CloudAudioSttEngine.parseGeminiTranscriptionResponse(raw)
        assertTrue(result.isSuccess)
        assertEquals("Bật đèn pin giúp tôi", result.getOrNull())
    }

    @Test
    fun parsesOpenAiWhisperTranscription() {
        val raw = """{ "text": " Mở YouTube " }"""
        val result = CloudAudioSttEngine.parseOpenAiTranscriptionResponse(raw)
        assertTrue(result.isSuccess)
        assertEquals("Mở YouTube", result.getOrNull())
    }

    @Test
    fun rejectsMalformedJson() {
        assertTrue(CloudAudioSttEngine.parseGeminiTranscriptionResponse("{bad").isFailure)
        assertTrue(CloudAudioSttEngine.parseOpenAiTranscriptionResponse("{bad").isFailure)
    }

    @Test
    fun recognizesTrustedGooglePackages() {
        assertTrue(SpeechServiceDiagnostics.isTrustedPackage("com.google.android.tts"))
        assertTrue(SpeechServiceDiagnostics.isTrustedPackage("com.google.android.googlequicksearchbox"))
        assertFalse(SpeechServiceDiagnostics.isTrustedPackage("com.anthropic.claude"))
    }

    @Test
    fun definesExpectedNoSpeechTimeoutCode() {
        assertEquals(-15, CloudAudioSttEngine.NO_SPEECH_TIMEOUT_CODE)
    }
}
