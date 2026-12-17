package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolContinuationsTest {
    private val endpoint = "https://api.deepseek.com/v1/chat/completions"
    private val field = "reasoning_content"

    @Test fun wireOnlyAndScopedToMatchingModelAndTurn() {
        val state = ToolContinuations()
        val turn = HistoryPayload.assistantToolTurn("", JSONArray().put(JSONObject().put("id","id1")))
        val messages = JSONArray().put(turn).put(JSONObject().put("role","tool").put("tool_call_id","id1").put("content","42"))
        state.remember(turn,endpoint,"model","ephemeral")
        WhaleHarnessCore.ToolCallRecovery.sanitizeMessageSequence(messages)
        WhaleReasoningNormalizer.normalizeBeforeRequest(messages)
        repeat(2) {
            assertEquals("ephemeral",state.forRequest(messages,endpoint,"model").getJSONObject(0).getString(field))
        }
        assertFalse(messages.toString().contains(field))
        assertFalse(state.forRequest(messages,"https://example.org","model").toString().contains(field))
        assertEquals("",state.forRequest(messages,endpoint,"fallback").getJSONObject(0).getString(field))
        assertEquals("",ToolContinuations().forRequest(messages,endpoint,"model").getJSONObject(0).getString(field))
    }

    @Test fun errorStatusSurvivesWithoutReturningServerBody() {
        val response = WhaleConversationExperience.friendlyFailure(ModelHttpException(400,"private response".repeat(30)))
        assertTrue(response.contains("400"))
        assertFalse(response.contains("private"))
        assertTrue(WhaleConversationExperience.friendlyFailure(TransientHttpException("private",429)).contains("429"))
    }
}
