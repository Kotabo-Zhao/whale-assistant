package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WhaleNativeWorkerPoolTest {

    @Test
    fun generatedTitleMarksTruncationAndKeepsWordsAndSurrogatesIntact() {
        assertEquals("周末 读书", WorkerRuntimeWake.defaultTaskTitle(" 周末\n读书 "))
        assertEquals("Prepare Amber reading plan with short…",
            WorkerRuntimeWake.defaultTaskTitle("Prepare Amber reading plan with short breaks for a weekend with friends"))
        val prefix = "鲸".repeat(40)
        assertEquals(prefix + "…", WorkerRuntimeWake.defaultTaskTitle(prefix + "🐳鲸"))
        assertEquals(prefix + "🐳", WorkerRuntimeWake.defaultTaskTitle(prefix + "🐳"))
    }

    @Test
    fun lateReplyOrStopCannotOverwriteAResultOrAReplacementRun() {
        val id = UUID.randomUUID().toString()
        val pool = WhaleNativeWorkerPool
        val active = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldRun = UUID.randomUUID().toString()
        val currentRun = UUID.randomUUID().toString()
        val full = "一段较长且可以复制的结果".repeat(300)
        try {
            pool.submit("写报告", id = id, runId = oldRun) {
                pool.setAttention(id, "需要确认格式")
                assertTrue(pool.settle(id, "completed", full, oldRun))
                active.countDown()
                full
            }
            assertTrue(active.await(4, TimeUnit.SECONDS))
            assertFalse(pool.cancel(id, oldRun))
            assertFalse(pool.deliverFollowup(id, "补充", oldRun).first)
            val done = checkNotNull(pool.detail(id))
            assertEquals("completed", done.getString("state"))
            assertEquals("", done.getString("attention"))
            assertEquals(full, done.getString("output"))
            assertTrue(done.getString("summary").length < full.length)
            assertFalse(pool.get(id)!!.has("output"))
            val next = CountDownLatch(1)
            pool.submit("继续写报告", id = id, runId = currentRun) {
                next.countDown()
                release.await(5, TimeUnit.SECONDS)
                "最新结果"
            }
            assertTrue(next.await(4, TimeUnit.SECONDS))
            assertFalse(pool.cancel(id, oldRun))
            assertFalse(pool.deliverFollowup(id, "不要投到新一轮", oldRun).first)
            assertFalse(pool.settle(id, "completed", "旧一轮返回", oldRun))
            assertEquals(currentRun, pool.runningJobs()[id])
            assertTrue(pool.unreadFollowups(id).isEmpty())
        } finally {
            release.countDown()
            pool.cancel(id)
            pool.remove(id)
        }
    }

    @Test
    fun stopRetainsPartialTextAndRejectsLatePublication() {
        val pool = WhaleNativeWorkerPool
        val id = UUID.randomUUID().toString()
        val active = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runId = UUID.randomUUID().toString()
        try {
            pool.submit("长任务", id = id, runId = runId) {
                pool.updateProgress(id, preview = "已经整理到第 2 页")
                pool.setAttention(id, "目标是什么")
                active.countDown()
                try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) {
                    if (!pool.settle(id, "completed", "迟到的结果", runId)) stopped.countDown()
                }
                "迟到的结果"
            }
            assertTrue(active.await(4, TimeUnit.SECONDS))
            assertTrue(pool.cancel(id, runId))
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            assertFalse(pool.cancel(id))
            assertFalse(pool.deliverFollowup(id, "补充", runId).first)
            val control = WhaleNativeAgentEngine.RunControl()
            pool.attachControl(id, control)
            assertTrue(control.cancelled.get())
            val state = checkNotNull(pool.detail(id))
            assertEquals("cancelled", state.getString("state"))
            assertEquals("", state.getString("attention"))
            assertEquals("已经整理到第 2 页", state.getString("output"))
        } finally {
            release.countDown()
            pool.cancel(id)
            pool.remove(id)
        }
    }

    @Test
    fun followupArrivingBeforeControlIsAttachedIsSteeredExactlyOnce() {
        val pool = WhaleNativeWorkerPool
        val id = UUID.randomUUID().toString()
        val active = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            pool.submit("演示", id = id) {
                active.countDown()
                release.await(5, TimeUnit.SECONDS)
                "完成"
            }
            assertTrue(active.await(4, TimeUnit.SECONDS))
            val runId = pool.get(id)!!.getString("runId")
            assertTrue(pool.deliverFollowup(id, "先列提纲", runId).first)
            val control = WhaleNativeAgentEngine.RunControl()
            pool.attachControl(id, control)
            pool.attachControl(id, control)
            assertTrue(pool.deliverFollowup(id, "再写正文", runId).first)
            assertEquals(listOf("先列提纲", "再写正文"), control.drainSteers())
            assertEquals(2, pool.markInputsRead(id).size)
            assertEquals(2, pool.readFollowupIds(id).size)
            assertTrue(pool.unreadFollowups(id).isEmpty())
        } finally {
            release.countDown()
            pool.cancel(id)
            pool.remove(id)
        }
    }

    @Test
    fun submitWithUnifiedIdTracksLiveProgressAndCompletion() {
        val id = UUID.randomUUID().toString()
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)

        val returnedId = WhaleNativeWorkerPool.submit(title = "测试后台整理任务", id = id) {
            WhaleNativeWorkerPool.updateProgress(id, round = 2, step = "正在执行工具：whale_knowledge_save", preview = "已整理第 2 节内容")
            started.countDown()
            allowFinish.await(5, TimeUnit.SECONDS)
            "最终完成摘要：4 节全部写入资料库"
        }

        assertEquals(id, returnedId)
        assertTrue(started.await(5, TimeUnit.SECONDS))

        val runningSnap = WhaleNativeWorkerPool.get(id)
        assertNotNull(runningSnap)
        assertEquals("running", runningSnap!!.getString("state"))
        assertEquals(2, runningSnap.getInt("round"))
        assertEquals("正在查资料", runningSnap.getString("currentStep"))
        assertFalse(runningSnap.getString("currentStep").contains("whale_"))
        assertTrue(runningSnap.getString("livePreview").contains("第 2 节"))
        assertTrue(id in WhaleNativeWorkerPool.activeIds())

        allowFinish.countDown()
        var finished = false
        for (i in 0 until 40) {
            val s = WhaleNativeWorkerPool.get(id)
            if (s?.optString("state") == "completed") {
                finished = true
                assertTrue(s.getString("summary").contains("最终完成摘要"))
                assertEquals("已完成", s.getString("currentStep"))
                break
            }
            Thread.sleep(50)
        }
        assertTrue("Worker should reach completed state", finished)
        assertFalse(id in WhaleNativeWorkerPool.activeIds())
        assertTrue(WhaleNativeWorkerPool.recentSummaries(10).contains("测试后台整理任务"))
        assertTrue(WhaleNativeWorkerPool.remove(id))
    }

    @Test
    fun terminalSnapshotPublishesTheResultAndCompletionTimeTogether() {
        repeat(36) { round ->
            val id = UUID.randomUUID().toString()
            val expected = "第 ${round + 1} 项已经整理好"
            WhaleNativeWorkerPool.submit(title = "结果与状态同步", id = id) {
                WhaleNativeWorkerPool.updateProgress(id, preview = "还在整理")
                expected
            }
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                var snapshot = checkNotNull(WhaleNativeWorkerPool.get(id))
                while (snapshot.getString("state") != "completed" && System.nanoTime() < deadline) {
                    Thread.yield()
                    snapshot = checkNotNull(WhaleNativeWorkerPool.get(id))
                }
                assertEquals("completed", snapshot.getString("state"))
                assertEquals(expected, snapshot.getString("summary"))
                assertEquals("已完成", snapshot.getString("currentStep"))
                assertTrue(snapshot.getLong("finishedAtMs") >= snapshot.getLong("startedAtMs"))
            } finally {
                WhaleNativeWorkerPool.remove(id)
            }
        }
    }

    @Test
    fun cancelMarksWorkerCancelledAndClearFinishedRemovesIt() {
        val id = UUID.randomUUID().toString()
        val started = CountDownLatch(1)
        val block = CountDownLatch(1)

        WhaleNativeWorkerPool.submit(title = "可取消的长任务", id = id) {
            started.countDown()
            block.await(10, TimeUnit.SECONDS)
            "should-not-finish"
        }

        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertTrue(WhaleNativeWorkerPool.cancel(id))
        val cancelled = WhaleNativeWorkerPool.get(id)
        assertNotNull(cancelled)
        assertEquals("cancelled", cancelled!!.getString("state"))
        assertEquals("已取消", cancelled.getString("currentStep"))
        assertFalse(id in WhaleNativeWorkerPool.activeIds())

        val cleared = WhaleNativeWorkerPool.clearFinished()
        assertTrue(cleared >= 1)
    }

    @Test
    fun proofOfWorkGuardBlocksZeroWorkAndFallbackFakeCompletion() {
        val emptyCheck = WhaleSuperagentCore.ProofOfWorkGuard.verify("", elapsedMs = 203L, toolCallCount = 0)
        assertFalse(emptyCheck.ok)
        assertTrue(emptyCheck.retryable)

        val fastFake = WhaleSuperagentCore.ProofOfWorkGuard.verify("好的已完成", elapsedMs = 203L, toolCallCount = 0)
        assertFalse(fastFake.ok)
        assertTrue(fastFake.reason.contains("203ms"))

        val fallback = WhaleSuperagentCore.ProofOfWorkGuard.verify("这一步的时间或额度到上限了，我先停一下。", elapsedMs = 2500L, toolCallCount = 1)
        assertFalse(fallback.ok)

        val valid = WhaleSuperagentCore.ProofOfWorkGuard.verify("已完成 3 项脚本修复并写入共享黑板 artifact/fix_1", elapsedMs = 4200L, toolCallCount = 2)
        assertTrue(valid.ok)
    }

    @Test
    fun verificationGateParsesCriteriaAndStructuredVerdict() {
        val criteria = WhaleSuperagentCore.VerificationGate.parseCriteria("1. 帧率稳定 55fps；\n2. 黑板产物非空；\n- 无编译报错")
        assertEquals(3, criteria.size)
        assertEquals("帧率稳定 55fps", criteria[0])

        val passOutcome = WhaleSuperagentCore.VerificationGate.parseVerdict(
            """{"verdict":"pass","summary":"三项验收全部达标","checks":[{"item":"帧率稳定 55fps","passed":true,"evidence":"实测 58fps"}]}""",
            criteria,
        )
        assertTrue(passOutcome.passed)
        assertTrue(passOutcome.failedItems.isEmpty())

        val failOutcome = WhaleSuperagentCore.VerificationGate.parseVerdict(
            """```json\n{"verdict":"fail","summary":"缺少实测证据","checks":[{"item":"帧率稳定 55fps","passed":false,"evidence":"未提供帧率日志"}]}\n```""",
            criteria,
        )
        assertFalse(failOutcome.passed)
        assertEquals(1, failOutcome.failedItems.size)
        assertTrue(failOutcome.formatReport().contains("[FAIL]"))

        val stage = WhaleSuperagentCore.computeStage(reportState = "verifying", assignmentState = "verifying")
        assertEquals(WhaleSuperagentCore.TicketStage.WORKING_VERIFYING, stage)
    }

    @Test
    fun blankWorkerResultIsRejectedAndExpiredTerminalSlotsAreAutoReaped() {
        val id = UUID.randomUUID().toString()
        WhaleNativeWorkerPool.submit(title = "空产出防假完成测试", id = id) {
            "   "
        }
        var failed = false
        for (i in 0 until 40) {
            val s = WhaleNativeWorkerPool.get(id)
            if (s?.optString("state") == "failed") {
                failed = true
                assertEquals("空产出已拦截", s.getString("currentStep"))
                break
            }
            Thread.sleep(40)
        }
        assertTrue("Blank output must transition to failed instead of completed", failed)

        // 自动 TTL 回收：将 nowMs 推进 15 分钟应自动清除该终态槽位
        val futureNow = System.currentTimeMillis() + 15 * 60 * 1000L
        val reaped = WhaleNativeWorkerPool.reapExpired(maxAgeMs = 10 * 60 * 1000L, nowMs = futureNow)
        assertTrue(reaped >= 1)
        assertNull(WhaleNativeWorkerPool.get(id))
    }
}
