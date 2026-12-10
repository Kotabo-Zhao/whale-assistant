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

    @Test
    fun runawayGuard_detectsSameErrorFamilyAndResetsOnProgress() {
        val guard = WhaleRunawayGuard(repeatThreshold = 3)
        // 不同 UUID/行号/路径但属于同一错误家族，连续 3 次应触发 SAME_ERROR_FAMILY
        assertNull(guard.observeOutcome("whale_code_run", false, "Permission denied at /tmp/a/1.py line 12 id 123e4567-e89b-12d3-a456-426614174000").signal)
        assertNull(guard.observeOutcome("whale_code_run", false, "Permission denied at /tmp/b/2.py line 98 id 999e4567-e89b-12d3-a456-426614174111").signal)
        val hit = guard.observeOutcome("whale_code_run", false, "Permission denied at /var/c/3.py line 404 id 555e4567-e89b-12d3-a456-426614174222")
        assertEquals(WhaleRunawayGuard.SignalKind.SAME_ERROR_FAMILY, hit.signal)
        assertNotNull(hit.reminder)

        // 成功后重置错误家族计数
        assertNull(guard.observeOutcome("whale_code_run", true, "ok: generated report.pdf").signal)
        assertNull(guard.observeOutcome("whale_code_run", false, "Permission denied at /tmp/d/4.py line 1").signal)
    }

    @Test
    fun runawayGuard_detectsPollingAndExactResultRepeat() {
        val guard = WhaleRunawayGuard(repeatThreshold = 3)
        assertNull(guard.observeOutcome("whale_worker_status", true, "{\"state\":\"running\"}").signal)
        assertNull(guard.observeOutcome("whale_worker_status", true, "{\"state\":\"running\"}").signal)
        val poll = guard.observeOutcome("whale_worker_status", true, "{\"state\":\"running\"}")
        assertEquals(WhaleRunawayGuard.SignalKind.POLLING_REPEAT, poll.signal)

        assertNull(guard.observeOutcome("whale_recall", true, "{\"hits\":[]}").signal)
        assertNull(guard.observeOutcome("whale_recall", true, "{\"hits\":[]}").signal)
        val exact = guard.observeOutcome("whale_recall", true, "{\"hits\":[]}")
        assertEquals(WhaleRunawayGuard.SignalKind.EXACT_RESULT_REPEAT, exact.signal)
    }

    @Test
    fun reasoningNormalizer_stripsCrossModelFieldsAndDetectsSignatureErrors() {
        val messages = JSONArray()
            .put(
                JSONObject()
                    .put("role", "assistant")
                    .put("reasoning_content", "secret-thought")
                    .put("thought_signature", "sig_abc")
                    .put(
                        "content",
                        JSONArray()
                            .put(JSONObject().put("type", "thinking").put("thinking", "abc"))
                            .put(JSONObject().put("type", "text").put("text", "final answer")),
                    ),
            )
            .put(
                JSONObject()
                    .put("role", "assistant")
                    .put("reasoning", "only-reasoning")
                    .put("content", ""),
            )
        assertTrue(WhaleReasoningNormalizer.normalizeBeforeRequest(messages, signedReasoningReset = true))
        val first = messages.getJSONObject(0)
        assertFalse(first.has("reasoning_content"))
        assertFalse(first.has("thought_signature"))
        assertEquals(1, first.getJSONArray("content").length())
        assertEquals("text", first.getJSONArray("content").getJSONObject(0).getString("type"))
        val second = messages.getJSONObject(1)
        assertEquals("(no content)", second.getString("content"))

        assertTrue(WhaleReasoningNormalizer.isReasoningSignatureRejection("HTTP 400: invalid_encrypted_content"))
        assertTrue(WhaleReasoningNormalizer.isReasoningSignatureRejection("anthropic-thinking-prefix-mismatch"))
        assertFalse(WhaleReasoningNormalizer.isReasoningSignatureRejection("HTTP 429 rate limit exceeded"))
    }

    @Test
    fun assemblyFingerprint_isCanonicalAcrossKeyOrdering() {
        val t1 = JSONArray().put(JSONObject().put("b", 2).put("a", 1))
        val t2 = JSONArray().put(JSONObject().put("a", 1).put("b", 2))
        val f1 = WhaleAssemblyFingerprint.compute("sys", t1)
        val f2 = WhaleAssemblyFingerprint.compute("sys", t2)
        assertEquals(f1, f2)
        assertEquals(16, f1.systemPromptHash.length)
        assertEquals(16, f1.toolsHash.length)
    }

    @Test
    fun runControl_steerCancelsSteerableToolFuturesImmediately() {
        val control = WhaleNativeAgentEngine.RunControl()
        var cancelledFlag = false
        val fakeFuture = object : java.util.concurrent.Future<String> {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancelledFlag = true
                return true
            }
            override fun isCancelled(): Boolean = cancelledFlag
            override fun isDone(): Boolean = cancelledFlag
            override fun get(): String = ""
            override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit?): String = ""
        }
        control.setToolPhase(true)
        control.trackSteerableTool(fakeFuture)
        control.steer("先别查了，直接改用方案 B")
        assertTrue(cancelledFlag)
        assertTrue(control.steerInterrupt.get())
        assertTrue(control.hasPendingSteer())
    }

    @Test
    fun verificationGate_assemblesHostProvenanceEvidenceBrief() {
        val brief = WhaleSuperagentCore.VerificationGate.assembleEvidenceBrief(
            objective = "生成竞品调研报告并校验输出",
            claim = "已完成报告并落盘",
            toolEvents = listOf(
                WhaleSuperagentCore.VerificationGate.ToolEvidence("whale_web_search", "搜索竞品", true, elapsedMs = 420L),
                WhaleSuperagentCore.VerificationGate.ToolEvidence("whale_code_run", "生成 PDF", true, detail = "report.pdf", elapsedMs = 890L),
            ),
            deterministicNotes = listOf("report.pdf exists (42KB)"),
        )
        assertEquals(2, brief.getInt("version"))
        assertEquals("worker_session", brief.getString("provenance"))
        assertEquals(2, brief.getJSONObject("toolStats").getInt("succeeded"))
        assertEquals(0, brief.getJSONObject("toolStats").getInt("failed"))
        assertEquals(2, brief.getJSONArray("toolIndex").length())

        val prompt = WhaleSuperagentCore.VerificationGate.buildVerifierPrompt(
            title = "竞品报告",
            task = "生成竞品调研报告",
            criteria = listOf("生成 report.pdf"),
            workerOutput = "已完成",
            deterministicNotes = listOf("report.pdf exists"),
            evidenceBrief = brief,
        )
        assertTrue(prompt.user.contains("evidenceBrief"))
        assertTrue(prompt.user.contains("worker_session"))
    }

    @Test
    fun dreamLock_preventsConcurrentAcquireAndRestoresMtimeOnFailure() {
        val tempDir = kotlin.io.path.createTempDirectory("whale-dream-test").toFile()
        val lockFile = java.io.File(tempDir, ".consolidate-lock")
        val now = 1_700_000_000_000L
        val h1 = WhaleDreamLock.tryAcquire(lockFile, nowMs = now)
        assertNotNull(h1)
        // 未过期时第二次获取被拒绝
        assertNull(WhaleDreamLock.tryAcquire(lockFile, nowMs = now + 10_000L))
        // 失败回滚后删除新建的锁文件，允许重新获取
        WhaleDreamLock.restoreAfterFailure(h1!!)
        assertFalse(lockFile.exists())
        val h2 = WhaleDreamLock.tryAcquire(lockFile, nowMs = now + 20_000L)
        assertNotNull(h2)
        WhaleDreamLock.releaseSuccess(h2!!, completedAtMs = now + 30_000L)
        assertFalse(WhaleDreamLock.shouldScan(lastConsolidatedAtMs = now + 30_000L, lastScanAtMs = 0L, nowMs = now + 60_000L))
        assertTrue(WhaleDreamLock.shouldScan(lastConsolidatedAtMs = now, lastScanAtMs = 0L, nowMs = now + WhaleDreamLock.MINIMUM_INTERVAL_MS + 1L))
        tempDir.deleteRecursively()
    }
}
