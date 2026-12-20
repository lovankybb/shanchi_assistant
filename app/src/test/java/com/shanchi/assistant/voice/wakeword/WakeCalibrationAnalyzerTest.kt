package com.shanchi.assistant.voice.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCalibrationAnalyzerTest {

    @Test
    fun summarizeComputesHitsSuggestedVariantsRecommendedPeakAndReport() {
        val baseline = WakeNoiseBaseline(maxPeak = 300, avgRms = 90.0, maxRms = 140.0)
        val vnSamples = listOf(
            WakeCalibrationSample(
                lang = WakeWordModelLang.VN,
                targetPhrase = "trợ lý đâu",
                attemptIndex = 1,
                audioPeak = 1_800,
                audioRms = 620.0,
                freeformText = "trợ lý đâu",
                freeformTokens = listOf(
                    VoskWordToken("trợ", 0.88f, 0.1f, 0.3f),
                    VoskWordToken("lý", 0.90f, 0.32f, 0.5f),
                    VoskWordToken("đâu", 0.91f, 0.52f, 0.8f)
                ),
                grammarText = "trợ lý đâu",
                grammarMatched = true,
                grammarRejectReason = "ok",
                matchedViaPartial = true
            ),
            WakeCalibrationSample(
                lang = WakeWordModelLang.VN,
                targetPhrase = "trợ lý đâu",
                attemptIndex = 2,
                audioPeak = 1_400,
                audioRms = 510.0,
                freeformText = "trợ lý đông",
                freeformTokens = listOf(
                    VoskWordToken("trợ", 0.80f, 0.1f, 0.3f),
                    VoskWordToken("lý", 0.78f, 0.33f, 0.5f),
                    VoskWordToken("đông", 0.82f, 0.52f, 0.8f)
                ),
                grammarText = "",
                grammarMatched = false,
                grammarRejectReason = "text_mismatch",
                matchedViaPartial = false
            )
        )
        val enSamples = listOf(
            WakeCalibrationSample(
                lang = WakeWordModelLang.EN,
                targetPhrase = "hey assistant",
                attemptIndex = 1,
                audioPeak = 1_500,
                audioRms = 540.0,
                freeformText = "hi assistant",
                freeformTokens = listOf(
                    VoskWordToken("hi", 0.82f, 0.1f, 0.3f),
                    VoskWordToken("assistant", 0.85f, 0.35f, 0.85f)
                ),
                grammarText = "",
                grammarMatched = false,
                grammarRejectReason = "text_mismatch",
                matchedViaPartial = false
            )
        )

        val summary = WakeCalibrationAnalyzer.summarize(
            baseline = baseline,
            vnSamples = vnSamples,
            enSamples = enSamples,
            currentMinPeak = 250
        )

        assertEquals(1, summary.vnHitCount)
        assertEquals(0, summary.enHitCount)
        assertEquals(listOf("trợ lý đông"), summary.suggestedVnVariants)
        assertEquals(listOf("hi assistant"), summary.suggestedEnVariants)
        assertEquals(listOf("text_mismatch" to 1), summary.topVnRejectReasons)
        assertEquals(listOf("text_mismatch" to 1), summary.topEnRejectReasons)
        assertEquals(435, summary.recommendedMinPeak) // 300 * 1.45

        val report = summary.formatReportText()
        assertTrue(report.contains("BÁO CÁO HIỆU CHỈNH WAKE WORD"))
        assertTrue(report.contains("trợ lý đông"))
        assertTrue(report.contains("hi assistant"))
        assertTrue(report.contains("PASS(partial)"))
        assertTrue(report.contains("MISS(text_mismatch)"))
    }

    @Test
    fun summarizeHandlesNoSamplesGracefully() {
        val summary = WakeCalibrationAnalyzer.summarize(
            baseline = null,
            vnSamples = emptyList(),
            enSamples = emptyList(),
            currentMinPeak = 250
        )
        assertEquals(0, summary.vnHitCount)
        assertEquals(0, summary.enHitCount)
        assertEquals(250, summary.recommendedMinPeak)
        assertTrue(summary.suggestedVnVariants.isEmpty())
        assertTrue(summary.suggestedEnVariants.isEmpty())
    }
}
