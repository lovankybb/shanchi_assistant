package com.shanchi.assistant.brain

import com.shanchi.assistant.brain.llm.LlmContext
import com.shanchi.assistant.brain.llm.SystemPromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpConversationTest {

    @Test
    fun detectsExplicitDismissalsInVietnameseAndEnglish() {
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Không", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Không ạ.", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Không cần đâu", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Thôi nhé!", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("No", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("No thanks.", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Nothing else", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("That's all", wasFollowUp = true))
    }

    @Test
    fun treatsPoliteThanksAsEndOnlyDuringFollowUp() {
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Cảm ơn em", wasFollowUp = true))
        assertTrue(AssistantOrchestrator.isFollowUpDismissal("Thank you", wasFollowUp = true))
        assertFalse(AssistantOrchestrator.isFollowUpDismissal("Cảm ơn em", wasFollowUp = false))
    }

    @Test
    fun doesNotConfuseNormalCommandsWithDismissals() {
        assertFalse(AssistantOrchestrator.isFollowUpDismissal("Tắt đèn pin", wasFollowUp = true))
        assertFalse(AssistantOrchestrator.isFollowUpDismissal("Tắt nó đi", wasFollowUp = true))
        assertFalse(AssistantOrchestrator.isFollowUpDismissal("Mở YouTube", wasFollowUp = true))
        assertFalse(AssistantOrchestrator.isFollowUpDismissal("Không bật đèn pin nữa à", wasFollowUp = true))
    }

    @Test
    fun systemPromptInstructsBossAddressForm() {
        val prompt = SystemPromptBuilder.build(
            LlmContext(
                currentTimeIso = "2026-12-20T03:20:00+07:00",
                installedAppNames = listOf("YouTube"),
                accessibilityConnected = true,
                writeSettingsGranted = true,
                callPhoneGranted = true,
                languageTag = "vi-VN"
            )
        )
        assertTrue(prompt.contains("Sếp"))
        assertTrue(prompt.contains("Boss"))
    }

    @Test
    fun noResponseTimeoutUsesFiveSecondsAndExpectedFarewell() {
        assertEquals(5_000L, AssistantOrchestrator.FOLLOW_UP_NO_RESPONSE_TIMEOUT_MS)
        assertEquals(
            "Cần gì hỗ trợ thì gọi em nhé.",
            AssistantOrchestrator.noResponseFarewellFor("vi-VN")
        )
        assertEquals(
            "If you need any help, just call me!",
            AssistantOrchestrator.noResponseFarewellFor("en-US")
        )
    }
}
