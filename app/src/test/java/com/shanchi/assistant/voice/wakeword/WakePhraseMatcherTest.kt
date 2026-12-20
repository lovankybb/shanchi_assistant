package com.shanchi.assistant.voice.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakePhraseMatcherTest {

    @Test
    fun parsePhrasesSplitsCommaAndNewlineAndTrims() {
        val parsed = WakePhraseMatcher.parsePhrases("  người đâu , assistant \n hey shanchi ,\r\n  ,  \n ơi bạn  ")
        assertEquals(
            listOf("người đâu", "assistant", "hey shanchi", "ơi bạn"),
            parsed
        )
    }

    @Test
    fun parsePhrasesReturnsEmptyForBlankInput() {
        assertEquals(emptyList<String>(), WakePhraseMatcher.parsePhrases(""))
        assertEquals(emptyList<String>(), WakePhraseMatcher.parsePhrases(" , \n , \r\n "))
    }

    @Test
    fun extractJsonTextExtractsTextAndPartialSafely() {
        assertEquals(
            "người đâu",
            WakePhraseMatcher.extractJsonText("""{"text" : "người đâu"}""", "text")
        )
        assertEquals(
            "alo assistant",
            WakePhraseMatcher.extractJsonText("""{"partial" : "  alo assistant  "}""", "partial")
        )
        assertEquals(
            "",
            WakePhraseMatcher.extractJsonText("""{"partial" : ""}""", "partial")
        )
    }

    @Test
    fun extractJsonTextHandlesMalformedAndUnexpectedJson() {
        assertEquals("", WakePhraseMatcher.extractJsonText("", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("   ", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("{not valid json", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("""{"other": "hello"}""", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("""{"text": null}""", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("""{"text": 123}""", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("""{"text": ["a"]}""", "text"))
        assertEquals("", WakePhraseMatcher.extractJsonText("""["array"]""", "text"))
    }

    @Test
    fun matchHypothesisMatchesVietnameseWithAndWithoutDiacritics() {
        val phrases = listOf("người đâu", "điện thoại ơi")

        assertEquals(
            "người đâu",
            WakePhraseMatcher.matchHypothesis("alo người đâu ơi", phrases)
        )
        assertEquals(
            "người đâu",
            WakePhraseMatcher.matchHypothesis("Alo Nguoi Dau oi", phrases)
        )
        assertEquals(
            "điện thoại ơi",
            WakePhraseMatcher.matchHypothesis("dien thoai oi mo den pin", phrases)
        )
        assertEquals(
            "người đâu",
            WakePhraseMatcher.matchHypothesis("NGƯỜI ĐÂU!", phrases)
        )
    }

    @Test
    fun matchHypothesisMatchesWhenConfiguredPhraseLacksDiacritics() {
        val phrases = listOf("nguoi dau")
        assertEquals(
            "nguoi dau",
            WakePhraseMatcher.matchHypothesis("Alo Người Đâu ơi", phrases)
        )
    }

    @Test
    fun matchHypothesisEnforcesTokenWordBoundaries() {
        val phrases = listOf("assistant", "người đâu")

        assertEquals("assistant", WakePhraseMatcher.matchHypothesis("hey assistant", phrases))
        assertEquals("assistant", WakePhraseMatcher.matchHypothesis("Okay, Assistant!", phrases))

        assertNull(WakePhraseMatcher.matchHypothesis("hey assistants", phrases))
        assertNull(WakePhraseMatcher.matchHypothesis("myassistant is here", phrases))
        assertNull(WakePhraseMatcher.matchHypothesis("assistantship program", phrases))
        assertNull(WakePhraseMatcher.matchHypothesis("người đâuvậy", phrases))
        assertNull(WakePhraseMatcher.matchHypothesis("côngười đâu", phrases))
    }

    @Test
    fun matchHypothesisRequiresContiguousOrderedTokens() {
        val phrases = listOf("người đâu")

        assertNull(WakePhraseMatcher.matchHypothesis("đâu người", phrases))
        assertNull(WakePhraseMatcher.matchHypothesis("người ở đâu", phrases))
        assertEquals("người đâu", WakePhraseMatcher.matchHypothesis("người người đâu", phrases))
        assertEquals("người đâu", WakePhraseMatcher.matchHypothesis("người câu", phrases))
    }

    @Test
    fun matchFixedWakePhraseMatchesOptimizedTroLyDauAndHeyAssistant() {
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchFixedWakePhrase("trợ lý đâu"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchFixedWakePhrase("alo tro ly dau"))
        assertEquals("hey assistant", WakePhraseMatcher.matchFixedWakePhrase("hey assistant"))
        assertEquals("hey assistant", WakePhraseMatcher.matchFixedWakePhrase("okay hey assistant!"))

        assertNull(WakePhraseMatcher.matchFixedWakePhrase("trợ lý"))
        assertNull(WakePhraseMatcher.matchFixedWakePhrase("assistant"))
        assertNull(WakePhraseMatcher.matchFixedWakePhrase("[unk]"))
        assertNull(WakePhraseMatcher.matchFixedWakePhrase("xử lý"))
    }

    @Test
    fun verifyHeyAssistantRequiresWellPronouncedAssistantAndRejectsStaleHey() {
        val validFinal = """
            {
              "result": [
                {"conf": 0.90, "start": 0.50, "end": 0.80, "word": "hey"},
                {"conf": 0.91, "start": 0.85, "end": 1.40, "word": "assistant"}
              ],
              "text": "hey assistant"
            }
        """.trimIndent()
        assertEquals(true, WakePhraseMatcher.verifyHeyAssistant(validFinal, isFinal = true).matched)

        // Rejects stale "hey" spoken > 1s earlier
        val staleGap = """
            {
              "result": [
                {"conf": 0.90, "start": 0.50, "end": 0.80, "word": "hey"},
                {"conf": 0.95, "start": 2.10, "end": 2.65, "word": "assistant"}
              ],
              "text": "hey assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(staleGap, isFinal = true).matched)

        // Rejects low-confidence hallucinated "assistant"
        val lowConf = """
            {
              "result": [
                {"conf": 0.92, "start": 0.50, "end": 0.80, "word": "hey"},
                {"conf": 0.45, "start": 0.84, "end": 1.30, "word": "assistant"}
              ],
              "text": "hey assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(lowConf, isFinal = true).matched)

        // Rejects tiny clipped noise on "assistant"
        val tooShort = """
            {
              "partial_result": [
                {"conf": 0.90, "start": 0.50, "end": 0.75, "word": "hey"},
                {"conf": 0.90, "start": 0.80, "end": 0.95, "word": "assistant"}
              ],
              "partial": "hey assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(tooShort, isFinal = false).matched)

        // Accepts normal/accented final and partial "hey assistant" with moderate confidence & brisk cadence
        val accentedFinal = """
            {
              "result": [
                {"conf": 0.75, "start": 0.40, "end": 0.68, "word": "hey"},
                {"conf": 0.60, "start": 0.85, "end": 1.09, "word": "assistant"}
              ],
              "text": "hey assistant"
            }
        """.trimIndent()
        assertEquals(true, WakePhraseMatcher.verifyHeyAssistant(accentedFinal, isFinal = true).matched)

        val responsivePartial = """
            {
              "partial_result": [
                {"conf": 0.80, "start": 0.40, "end": 0.65, "word": "hey"},
                {"conf": 0.66, "start": 0.72, "end": 0.99, "word": "assistant"}
              ],
              "partial": "hey assistant"
            }
        """.trimIndent()
        assertEquals(true, WakePhraseMatcher.verifyHeyAssistant(responsivePartial, isFinal = false).matched)

        // Relaxes slightly when media audio is actively playing, while still blocking very low conf
        val mediaMixedFinal = """
            {
              "result": [
                {"conf": 0.70, "start": 0.40, "end": 0.65, "word": "hey"},
                {"conf": 0.50, "start": 0.78, "end": 0.98, "word": "assistant"}
              ],
              "text": "hey assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(mediaMixedFinal, isFinal = true, mediaPlaying = false).matched)
        assertEquals(true, WakePhraseMatcher.verifyHeyAssistant(mediaMixedFinal, isFinal = true, mediaPlaying = true).matched)

        val mediaMixedPartial = """
            {
              "partial_result": [
                {"conf": 0.70, "start": 0.40, "end": 0.65, "word": "hey"},
                {"conf": 0.56, "start": 0.74, "end": 0.97, "word": "assistant"}
              ],
              "partial": "hey assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(mediaMixedPartial, isFinal = false, mediaPlaying = false).matched)
        assertEquals(true, WakePhraseMatcher.verifyHeyAssistant(mediaMixedPartial, isFinal = false, mediaPlaying = true).matched)
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(lowConf, isFinal = true, mediaPlaying = true).matched)

        // Rejects bare "hey"
        val bareHey = """{"result": [{"conf": 0.95, "start": 0.50, "end": 0.80, "word": "hey"}], "text": "hey"}"""
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(bareHey, isFinal = true).matched)
    }

    @Test
    fun matchVnTroLyDauAcceptsChoLyDauPhoneticVariantAndRejectsPartial() {
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("trợ lý đâu"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("chợ lý đâu"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("chờ lý đầu"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("trở lý đây"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("chợ lý đây"))
        assertEquals("trợ lý đâu", WakePhraseMatcher.matchVnTroLyDau("trợ ly đau"))
        assertNull(WakePhraseMatcher.matchVnTroLyDau("trợ lý"))
        assertNull(WakePhraseMatcher.matchVnTroLyDau("xin chào"))
    }

    @Test
    fun matchHypothesisSkipsBlankPhrasesAndHandlesEmptyInputs() {
        assertNull(WakePhraseMatcher.matchHypothesis("", listOf("assistant")))
        assertNull(WakePhraseMatcher.matchHypothesis("   ", listOf("assistant")))
        assertNull(WakePhraseMatcher.matchHypothesis("hey assistant", emptyList()))
        assertNull(WakePhraseMatcher.matchHypothesis("hey assistant", listOf("", "   ", "...")))
        assertEquals(
            "assistant",
            WakePhraseMatcher.matchHypothesis("hey assistant", listOf("  ", "assistant", "người đâu"))
        )
    }

    @Test
    fun verifyTroLyDauRequiresConfidenceDurationAndCompactTiming() {
        val validFinal = """
            {
              "result": [
                {"conf": 0.85, "start": 0.30, "end": 0.50, "word": "trợ"},
                {"conf": 0.88, "start": 0.54, "end": 0.72, "word": "lý"},
                {"conf": 0.90, "start": 0.76, "end": 1.02, "word": "đâu"}
              ],
              "text": "trợ lý đâu"
            }
        """.trimIndent()
        assertEquals(true, WakePhraseMatcher.verifyTroLyDau(validFinal, isFinal = true).matched)

        // Rejects low-confidence noise mapped into VN wake grammar
        val lowConf = """
            {
              "result": [
                {"conf": 0.42, "start": 0.30, "end": 0.50, "word": "trợ"},
                {"conf": 0.45, "start": 0.54, "end": 0.72, "word": "lý"},
                {"conf": 0.48, "start": 0.76, "end": 1.02, "word": "đâu"}
              ],
              "text": "trợ lý đâu"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyTroLyDau(lowConf, isFinal = true).matched)

        // Rejects clipped noise burst (< 300ms)
        val tooShort = """
            {
              "partial_result": [
                {"conf": 0.90, "start": 0.50, "end": 0.58, "word": "trợ"},
                {"conf": 0.90, "start": 0.59, "end": 0.66, "word": "lý"},
                {"conf": 0.90, "start": 0.67, "end": 0.74, "word": "đâu"}
              ],
              "partial": "trợ lý đâu"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyTroLyDau(tooShort, isFinal = false).matched)

        // Rejects scattered noise hits with > 0.65s gap
        val staleGap = """
            {
              "result": [
                {"conf": 0.88, "start": 0.20, "end": 0.40, "word": "trợ"},
                {"conf": 0.88, "start": 1.25, "end": 1.45, "word": "lý"},
                {"conf": 0.90, "start": 1.50, "end": 1.75, "word": "đâu"}
              ],
              "text": "trợ lý đâu"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyTroLyDau(staleGap, isFinal = true).matched)

        // Rejects partial without word metadata so it waits for verified metadata or final
        val partialNoMetadata = """{"partial": "trợ lý đâu"}"""
        assertEquals(false, WakePhraseMatcher.verifyTroLyDau(partialNoMetadata, isFinal = false).matched)
    }

    @Test
    fun sanitizeLearnedVariantsFiltersUnsafeOrAlreadyCoveredPhrases() {
        val vn = WakePhraseMatcher.sanitizeLearnedVariants(
            isEnglish = false,
            rawSamples = listOf(
                "[unk]",
                "đâu",
                "trợ lý đâu",
                "trợ lý đông",
                "Trợ lý đông",
                "tớ đi đâu",
                "alo [unk] trợ lý đông"
            )
        )
        assertEquals(listOf("trợ lý đông", "tớ đi đâu", "alo trợ lý đông"), vn)

        val en = WakePhraseMatcher.sanitizeLearnedVariants(
            isEnglish = true,
            rawSamples = listOf(
                "hey",
                "hey assistant",
                "hi assistant",
                "hey a system",
                "hi assistant"
            )
        )
        assertEquals(listOf("hi assistant", "hey a system"), en)
    }

    @Test
    fun verifyMethodsAcceptLearnedExtraCandidatesAndBuildValidGrammar() {
        val vnExtraJson = """
            {
              "result": [
                {"conf": 0.85, "start": 0.20, "end": 0.42, "word": "trợ"},
                {"conf": 0.82, "start": 0.45, "end": 0.65, "word": "lý"},
                {"conf": 0.88, "start": 0.68, "end": 0.92, "word": "đông"}
              ],
              "text": "trợ lý đông"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyTroLyDau(vnExtraJson, isFinal = true).matched)
        assertEquals(
            true,
            WakePhraseMatcher.verifyTroLyDau(
                vnExtraJson,
                isFinal = true,
                extraCandidates = listOf("trợ lý đông")
            ).matched
        )

        val enExtraJson = """
            {
              "result": [
                {"conf": 0.85, "start": 0.20, "end": 0.40, "word": "hi"},
                {"conf": 0.86, "start": 0.44, "end": 0.90, "word": "assistant"}
              ],
              "text": "hi assistant"
            }
        """.trimIndent()
        assertEquals(false, WakePhraseMatcher.verifyHeyAssistant(enExtraJson, isFinal = true).matched)
        assertEquals(
            true,
            WakePhraseMatcher.verifyHeyAssistant(
                enExtraJson,
                isFinal = true,
                extraCandidates = listOf("hi assistant")
            ).matched
        )

        val grammar = WakePhraseMatcher.buildGrammarJson(
            baseEntries = listOf("trợ lý đâu"),
            extraVariants = listOf("trợ lý đông", "trợ lý đâu")
        )
        assertEquals("""["trợ lý đâu","trợ lý đông","[unk]"]""", grammar)
    }
}
