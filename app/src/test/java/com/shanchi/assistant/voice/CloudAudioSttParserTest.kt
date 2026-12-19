package com.shanchi.assistant.voice

import android.speech.SpeechRecognizer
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
    fun identifiesFallbackEligibleSystemSttErrors() {
        assertTrue(HybridSpeechToTextEngine.isFallbackEligibleSystemError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
        assertTrue(HybridSpeechToTextEngine.isFallbackEligibleSystemError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED))
        assertTrue(HybridSpeechToTextEngine.isFallbackEligibleSystemError(SpeechRecognizer.ERROR_CLIENT))
        assertFalse(HybridSpeechToTextEngine.isFallbackEligibleSystemError(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(HybridSpeechToTextEngine.isFallbackEligibleSystemError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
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
        assertEquals(2, vad.voicedChunkCount)
        // Silence for 1700ms does not stop yet
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(130.0, 3_100L, start))
        // Silence >= 1800ms triggers StopSilence
        assertTrue(vad.onChunk(130.0, 3_250L, start) is CloudAudioSttEngine.VadDecision.StopSilence)
    }

    @Test
    fun adaptiveSpeechDetectorIgnoresInitialSpeakerFadeOutTail() {
        val vad = CloudAudioSttEngine.AdaptiveSpeechDetector(
            silenceTimeoutMs = 1_800L,
            maxDurationMs = 15_000L,
            noSpeechTimeoutMs = 5_000L,
            minRecordMs = 600L
        )
        val start = 0L
        // First 200ms carries loud fading speaker audio right after AudioFocus
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(1_600.0, 100L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(900.0, 200L, start))
        assertFalse(vad.hasDetectedSpeech)
        // Baseline settles cleanly once speaker fades, allowing subsequent soft voice to trigger
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(140.0, 300L, start))
        assertTrue(vad.noiseFloorRms <= 180.0)
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(450.0, 400L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.SpeechStarted, vad.onChunk(480.0, 500L, start))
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
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(900.0, 300L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(140.0, 400L, start))
        assertTrue(vad.onChunk(140.0, 5_050L, start) is CloudAudioSttEngine.VadDecision.StopNoSpeech)
    }

    @Test
    fun adaptiveSpeechDetectorRejectsSingleSpikesAndAdaptsToSteadyAmbientNoise() {
        val vad = CloudAudioSttEngine.AdaptiveSpeechDetector(
            silenceTimeoutMs = 1_800L,
            maxDurationMs = 15_000L,
            noSpeechTimeoutMs = 5_000L,
            minRecordMs = 600L
        )
        val start = 0L
        // Steady moderate fan/room noise (~350 RMS) adapts baseline without false trigger
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(350.0, 300L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(360.0, 400L, start))
        // Single loud spike (1 chunk) does not trigger speech
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(2_000.0, 500L, start))
        assertEquals(CloudAudioSttEngine.VadDecision.Continue, vad.onChunk(340.0, 600L, start))
        assertFalse(vad.hasDetectedSpeech)
        assertTrue(vad.onChunk(340.0, 5_050L, start) is CloudAudioSttEngine.VadDecision.StopNoSpeech)
    }

    @Test
    fun computeRmsIgnoresDcOffset() {
        val dcOnly = ShortArray(1_600) { 1_200 }
        assertEquals(0.0, CloudAudioSttEngine.computeRms(dcOnly, dcOnly.size), 0.01)
    }

    @Test
    fun filtersWhisperVerboseJsonNoiseSegmentsAndHallucinations() {
        val highNoSpeechJson = """
            {
              "text": "Hãy đăng ký kênh để ủng hộ nhé",
              "segments": [
                {
                  "text": "Hãy đăng ký kênh để ủng hộ nhé",
                  "no_speech_prob": 0.88,
                  "avg_logprob": -0.45,
                  "compression_ratio": 1.2
                }
              ]
            }
        """.trimIndent()
        assertEquals("", CloudAudioSttEngine.parseOpenAiTranscriptionResponse(highNoSpeechJson).getOrNull())

        val validVerboseJson = """
            {
              "text": "Bật đèn pin",
              "segments": [
                {
                  "text": "Bật đèn pin",
                  "no_speech_prob": 0.08,
                  "avg_logprob": -0.25,
                  "compression_ratio": 1.1
                }
              ]
            }
        """.trimIndent()
        assertEquals("Bật đèn pin", CloudAudioSttEngine.parseOpenAiTranscriptionResponse(validVerboseJson).getOrNull())

        val hallucinationPlain = """{ "text": "Thanks for watching!" }"""
        assertEquals("", CloudAudioSttEngine.parseOpenAiTranscriptionResponse(hallucinationPlain).getOrNull())

        val hallucinationVi = """{ "text": "Cảm ơn các bạn đã theo dõi và hẹn gặp lại." }"""
        assertEquals("", CloudAudioSttEngine.parseOpenAiTranscriptionResponse(hallucinationVi).getOrNull())

        // Normal user commands and polite dismissals must not be stripped
        assertEquals("Cảm ơn em", CloudAudioSttEngine.sanitizeTranscript("Cảm ơn em"))
        assertEquals("Mở YouTube", CloudAudioSttEngine.sanitizeTranscript("Mở YouTube"))
    }
}
