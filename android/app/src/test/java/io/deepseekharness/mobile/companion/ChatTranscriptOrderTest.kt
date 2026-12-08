package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTranscriptOrderTest {
    @Test
    fun `agent reply stays below a user message sent while the agent is working`() {
        val ordered = ChatTranscriptOrder.order(listOf(
            ChatTranscriptOrder.Item("u1", "user"),
            ChatTranscriptOrder.Item("live", "assistant", open = true),
            ChatTranscriptOrder.Item("u2", "user"),
        ))
        assertEquals(listOf("u1", "u2", "live"), ordered.map { it.id })
    }

    @Test
    fun `open segments keep their order and stay below later user messages`() {
        val ordered = ChatTranscriptOrder.order(listOf(
            ChatTranscriptOrder.Item("u1", "user"),
            ChatTranscriptOrder.Item("ack", "assistant", open = true),
            ChatTranscriptOrder.Item("progress", "assistant", open = true),
            ChatTranscriptOrder.Item("u2", "user"),
            ChatTranscriptOrder.Item("u3", "user"),
            ChatTranscriptOrder.Item("final", "assistant", open = true),
        ))
        assertEquals(listOf("u1", "u2", "u3", "ack", "progress", "final"), ordered.map { it.id })
    }

    @Test
    fun `a settled reply does not jump when a later turn is still open`() {
        val ordered = ChatTranscriptOrder.order(listOf(
            ChatTranscriptOrder.Item("u1", "user"),
            ChatTranscriptOrder.Item("done", "assistant"),
            ChatTranscriptOrder.Item("u2", "user"),
            ChatTranscriptOrder.Item("live", "assistant", open = true),
        ))
        assertEquals(listOf("u1", "done", "u2", "live"), ordered.map { it.id })
    }
}
