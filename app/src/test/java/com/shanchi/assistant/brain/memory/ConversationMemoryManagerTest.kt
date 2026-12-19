package com.shanchi.assistant.brain.memory

import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.ConversationEntry
import com.shanchi.assistant.core.model.MemorySessionTimeout
import com.shanchi.assistant.core.model.PlanSource
import com.shanchi.assistant.core.model.ToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMemoryManagerTest {

    @Test
    fun ordersActiveSessionChronologicallyAndSkipsFailedEntries() {
        val manager = ConversationMemoryManager(maxRecentTurns = 5)
        val now = 1_000_000L
        val historyNewestFirst = listOf(
            ConversationEntry(
                id = 3,
                timestampMs = now - 10_000L,
                userText = "Đặt hẹn giờ 5 phút",
                assistantReply = "Đã đặt hẹn giờ 5 phút.",
                source = PlanSource.LOCAL_ROUTER,
                success = true,
                actionSummary = "set_timer(seconds=300)"
            ),
            ConversationEntry(
                id = 2,
                timestampMs = now - 20_000L,
                userText = "Lệnh lỗi",
                assistantReply = "Lỗi mạng",
                source = PlanSource.CLOUD_LLM,
                success = false
            ),
            ConversationEntry(
                id = 1,
                timestampMs = now - 40_000L,
                userText = "Bật đèn pin",
                assistantReply = "Đã bật đèn pin.",
                source = PlanSource.LOCAL_ROUTER,
                success = true,
                actionSummary = "toggle_flashlight(enabled=true)"
            )
        )

        val snapshot = manager.buildContext(
            historyNewestFirst = historyNewestFirst,
            nowMs = now,
            config = AssistantConfig(
                conversationMemoryEnabled = true,
                memorySessionTimeout = MemorySessionTimeout.MINUTES_15
            )
        )

        assertEquals(2, snapshot.recentTurns.size)
        assertEquals("Bật đèn pin", snapshot.recentTurns[0].userText)
        assertEquals("Đặt hẹn giờ 5 phút", snapshot.recentTurns[1].userText)
        assertNull(snapshot.sessionSummary)
    }

    @Test
    fun stopsAtSessionTimeoutBoundaryAndRespectsAlwaysMode() {
        val manager = ConversationMemoryManager(maxRecentTurns = 8)
        val now = 10_000_000L
        val twentyMinsAgo = now - 20 * 60_000L
        val historyNewestFirst = listOf(
            ConversationEntry(
                id = 2,
                timestampMs = now - 60_000L,
                userText = "Mở YouTube",
                assistantReply = "Đang mở YouTube.",
                success = true
            ),
            ConversationEntry(
                id = 1,
                timestampMs = twentyMinsAgo,
                userText = "Bật đèn pin",
                assistantReply = "Đã bật đèn pin.",
                success = true
            )
        )

        val limited = manager.buildContext(
            historyNewestFirst,
            now,
            AssistantConfig(memorySessionTimeout = MemorySessionTimeout.MINUTES_15)
        )
        assertEquals(1, limited.recentTurns.size)
        assertEquals("Mở YouTube", limited.recentTurns.first().userText)

        val always = manager.buildContext(
            historyNewestFirst,
            now,
            AssistantConfig(memorySessionTimeout = MemorySessionTimeout.ALWAYS)
        )
        assertEquals(2, always.recentTurns.size)
        assertEquals("Bật đèn pin", always.recentTurns[0].userText)
    }

    @Test
    fun buildsRollingSummaryWhenActiveSessionExceedsWindow() {
        val manager = ConversationMemoryManager(maxRecentTurns = 2, maxContextChars = 2_000)
        val now = 5_000_000L
        val historyNewestFirst = (4 downTo 1).map { idx ->
            ConversationEntry(
                id = idx.toLong(),
                timestampMs = now - (5 - idx) * 10_000L,
                userText = "Câu hỏi $idx",
                assistantReply = "Trả lời $idx",
                success = true,
                actionSummary = "tool_$idx"
            )
        }

        val snapshot = manager.buildContext(historyNewestFirst, now, AssistantConfig())
        assertEquals(2, snapshot.recentTurns.size)
        assertEquals("Câu hỏi 3", snapshot.recentTurns[0].userText)
        assertEquals("Câu hỏi 4", snapshot.recentTurns[1].userText)
        assertNotNull(snapshot.sessionSummary)
        assertTrue(snapshot.sessionSummary!!.contains("Câu hỏi 1"))
        assertTrue(snapshot.sessionSummary!!.contains("Câu hỏi 2"))
    }

    @Test
    fun returnsEmptyWhenMemoryDisabledAndFormatsToolSummary() {
        val manager = ConversationMemoryManager()
        val now = 1_000_000L
        val history = listOf(
            ConversationEntry(
                id = 1,
                timestampMs = now - 1_000L,
                userText = "Mở Zalo",
                assistantReply = "Đang mở Zalo.",
                success = true
            )
        )

        val disabled = manager.buildContext(
            history,
            now,
            AssistantConfig(conversationMemoryEnabled = false)
        )
        assertTrue(disabled.recentTurns.isEmpty())
        assertNull(disabled.sessionSummary)

        val summary = manager.summarizeToolCalls(
            listOf(
                ToolCall(
                    toolName = "open_app",
                    args = buildJsonObject { put("query", "Zalo") },
                    source = PlanSource.LOCAL_ROUTER
                )
            )
        )
        assertEquals("open_app(query=Zalo)", summary)
    }
}
