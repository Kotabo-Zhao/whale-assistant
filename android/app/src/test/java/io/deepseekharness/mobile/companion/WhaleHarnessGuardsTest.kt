package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WhaleHarnessGuardsTest {

    @Before
    fun setUp() {
        WhaleTurnFence.resetForTest()
    }

    @Test
    fun replyLoopGuard_detectsRepetitiveThinkingSentences() {
        val guard = WhaleReplyLoopGuard(loopWindow = 24, loopDistinct = 4)
        var tripped: WhaleReplyLoopGuard.Trip? = null
        val phrases = listOf("Now.\n", "Writing.\n", "Go.\n", "OK.\n")
        for (i in 0 until 40) {
            tripped = guard.feedReasoning(phrases[i % phrases.size])
            if (tripped != null) break
        }
        assertNotNull(tripped)
        assertTrue(tripped!!.reasoning)
        assertFalse(tripped.runOn)
        assertEquals(24, tripped.window)
    }

    @Test
    fun replyLoopGuard_detectsRunOnLoopWithoutLineBreaks() {
        val guard = WhaleReplyLoopGuard(unitMostChars = 120, runOnUnits = 3, runOnDistinct = 4)
        var tripped: WhaleReplyLoopGuard.Trip? = null
        val chunk = "mcp mcp mcp tool ".repeat(12)
        for (i in 0 until 5) {
            tripped = guard.feedText(chunk)
            if (tripped != null) break
        }
        assertNotNull(tripped)
        assertFalse(tripped!!.reasoning)
        assertTrue(tripped.runOn)
        assertTrue(guard.spokeVisibleText)
    }

    @Test
    fun replyLoopGuard_ignoresVariedCodeAndPunctuationLines() {
        val guard = WhaleReplyLoopGuard(loopWindow = 20, loopDistinct = 4)
        for (i in 0 until 60) {
            assertNull(guard.feedText("{\n}\n---\nval item$i = computeValue($i)\n"))
        }
    }

    @Test
    fun streamRetryBoundary_identifiesGhostEmptyCompletionOnly() {
        assertTrue(StreamRetryBoundary.isEmptyCompletion("", null, 0L, reportedByApi = false))
        assertTrue(StreamRetryBoundary.isEmptyCompletion("   ", JSONArray(), 0L, reportedByApi = true))
        assertFalse(StreamRetryBoundary.isEmptyCompletion("hello", null, 0L, reportedByApi = false))
        val tools = JSONArray().put(JSONObject().put("id", "call_1"))
        assertFalse(StreamRetryBoundary.isEmptyCompletion("", tools, 0L, reportedByApi = true))
    }

    @Test
    fun turnFence_blocksLateCallbacksAndPreventsNewerTurnRelease() {
        val turn1 = WhaleTurnFence.claim("s1")
        val turn2 = WhaleTurnFence.claim("s1")
        assertTrue(WhaleTurnFence.isReleased("s1", turn1))
        assertFalse(WhaleTurnFence.isReleased("s1", turn2))

        val received = mutableListOf<String>()
        val listener = object : WhaleNativeAgentEngine.StreamListener {
            override fun onDelta(chunk: String) {
                received.add(chunk)
            }
        }
        val guarded1 = WhaleTurnFence.guardListener("s1", turn1, listener)!!
        val guarded2 = WhaleTurnFence.guardListener("s1", turn2, listener)!!

        guarded1.onDelta("stale-from-turn1")
        guarded2.onDelta("fresh-from-turn2")
        assertEquals(listOf("fresh-from-turn2"), received)

        // 释放旧 turn1 不应误释放活跃的 turn2
        WhaleTurnFence.release("s1", turn1)
        assertFalse(WhaleTurnFence.isReleased("s1", turn2))
        WhaleTurnFence.release("s1", turn2)
        assertTrue(WhaleTurnFence.isReleased("s1", turn2))
    }

    @Test
    fun microcompactor_clearsOldHeavyToolResultsAndKeepsRecentFive() {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", "sys"))
        for (i in 1..8) {
            messages.put(JSONObject().put("role", "tool").put("tool_call_id", "c$i").put("content", "payload-$i-" + "x".repeat(500)))
        }
        // 未超阈值且未空闲时不触发，保护 KV Cache
        val skipped = WhaleMicrocompactor.maybeMicrocompact(
            messages = messages,
            protectedPrefixCount = 1,
            fullCompactionThresholdChars = 50_000,
            idleElapsedMs = 0L,
        )
        assertFalse(skipped.applied)
        assertEquals("below_threshold", skipped.reason)

        // 超过阈值（85% of 4000 = 3400）时清理最旧的 3 条，保留最近 5 条
        val applied = WhaleMicrocompactor.maybeMicrocompact(
            messages = messages,
            protectedPrefixCount = 1,
            fullCompactionThresholdChars = 4_000,
            keepRecentToolResults = 5,
            minSavedChars = 600,
        )
        assertTrue(applied.applied)
        assertEquals(3, applied.clearedCount)
        assertTrue(applied.savedChars > 1_200)
        for (idx in 1..3) {
            assertEquals(WhaleMicrocompactor.CLEARED_MARKER, messages.getJSONObject(idx).getString("content"))
        }
        for (idx in 4..8) {
            assertTrue(messages.getJSONObject(idx).getString("content").startsWith("payload-$idx-"))
        }
    }

    @Test
    fun microcompactor_triggersOnIdleTimeoutEvenBelowThreshold() {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", "sys"))
        for (i in 1..7) {
            messages.put(JSONObject().put("role", "tool").put("tool_call_id", "c$i").put("content", "data-" + "y".repeat(450)))
        }
        val res = WhaleMicrocompactor.maybeMicrocompact(
            messages = messages,
            protectedPrefixCount = 1,
            fullCompactionThresholdChars = 100_000,
            idleElapsedMs = 65L * 60L * 1000L,
        )
        assertTrue(res.applied)
        assertEquals("idle_applied", res.reason)
        assertEquals(2, res.clearedCount)
    }

    @Test
    fun sharedWindowCompactionPolicy_reservesDynamicOutputAndCircuitBreaks() {
        assertEquals(21_000, SharedWindowCompactionPolicy.outputReserveTokens(128_000))
        assertEquals(80_000, SharedWindowCompactionPolicy.outputReserveTokens(1_000_000))
        assertEquals(107_000, SharedWindowCompactionPolicy.effectiveInputWindowTokens(128_000))

        // 128k - 21k - 13k = 94k 触发阈值
        assertFalse(SharedWindowCompactionPolicy.shouldTriggerByProviderTokens(90_000L, 128_000))
        assertTrue(SharedWindowCompactionPolicy.shouldTriggerByProviderTokens(95_000L, 128_000))
        // 连续失败 3 次触发熔断
        assertFalse(SharedWindowCompactionPolicy.shouldTriggerByProviderTokens(120_000L, 128_000, consecutiveFailures = 3))
    }
}
