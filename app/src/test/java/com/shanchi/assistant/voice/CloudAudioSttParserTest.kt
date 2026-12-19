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

    @Test
    fun adaptiveSpeechDetectorDetectsSpeechAndSilenceTimeout() {
        val vad = CloudAudioSttEngine.AdaptiveSpeechDetector(
            silenceTimeoutMs = 1_800L,
            maxDurationMs = 15_000L,
            noSpeechTimeoutMs = 5_000L,
            minRecordMs = 600L
        )
        val start = 1_000L
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(140.0, 1_100L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(150.0, 1_200L, start))
        // Sustained normal voice (~480 RMS) triggers SpeechStarted on 2nd consecutive chunk
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(480.0, 1_300L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.SpeechStarted, vad.onChunk(520.0, 1_400L, start))
        // Silence for 1700ms does not stop yet
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(130.0, 3_100L, start))
        // Silence >= 1800ms triggers StopSilence
        assertTrue(vad.onChunk(130.0, 3_250L, start) is CloudAudioSttEngine.VadDecision.StopSilence)
    }

    @Test
    fun adaptiveSpeechDetectorEmitsNoSpeechTimeoutWhenQuiet() {
        val vad = CloudAudioSttEngine.AdaptiveSpeechDetector(
            silenceTimeoutMs = 1_800L,
            maxDurationMs = 15_000L,
            noSpeechTimeoutMs = 5_000L,
            minRecordMs = 600L
        )
        val start = 0L
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(150.0, 200L, start))
        // Single transient spike does not lock speech
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(360.0, 300L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(140.0, 400L, start))
        assertTrue(vad.onChunk(140.0, 5_050L, start) is CloudAudioSttEngine.VadDecision.StopNoSpeech)
    }
}
