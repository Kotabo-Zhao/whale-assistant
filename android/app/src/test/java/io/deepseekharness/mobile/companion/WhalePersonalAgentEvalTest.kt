package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Personal Agent 端到端核心场景自动化回归 Eval 套件（25 项核心能力断言）。
 *
 * 覆盖五大本地高价值能力：
 * 1. 后台共享浏览器阻断检测与人工接管握手（Shared Browser + Human Takeover）
 * 2. 长期目标账本里程碑与进度计算（Goal Ledger v2）
 * 3. L3 程序性技能词法匹配与结构化序列化（Procedural Skills）
 * 4. 多 Agent 防假完成门禁、独立验收裁决与 TTL 回收（Multi-Agent v2）
 * 5. L1/L2 分层分类与情感羁绊演进（Memory & Emotion）
 */
class WhalePersonalAgentEvalTest {

    // --- 1. Shared Browser Blocker Detection & Takeover Handshake ---

    @Test
    fun eval01_sharedBrowserDetectsCaptchaPaymentAndLoginBlockers() {
        val captcha = WhaleWebRenderer.detectBlocker(
            url = "https://example.com/search",
            title = "安全验证",
            content = "请完成滑动验证以继续访问",
        )
        assertTrue(captcha.blocked)
        assertEquals("captcha", captcha.kind)

        val payment = WhaleWebRenderer.detectBlocker(
            url = "https://shop.example.com/checkout",
            title = "收银台",
            content = "请确认支付金额 ¥199.00",
        )
        assertTrue(payment.blocked)
        assertEquals("payment", payment.kind)

        val login = WhaleWebRenderer.detectBlocker(
            url = "https://passport.example.com/login",
            title = "账号登录",
            content = "请先登录后查看订单",
        )
        assertTrue(login.blocked)
        assertEquals("login", login.kind)

        val normal = WhaleWebRenderer.detectBlocker(
            url = "https://kotlinlang.org/docs/coroutines-guide.html",
            title = "Coroutines guide",
            content = "Asynchronous or non-blocking programming is an important part of the development landscape.",
        )
        assertFalse(normal.blocked)
    }

    @Test
    fun eval02_sharedBrowserHumanTakeoverHandshakeResolvesCleanly() {
        val ticket = WhaleWebRenderer.requestHumanTakeover(
            url = "https://example.com/verify",
            reason = "需要完成短信验证码",
            kind = "captcha",
            waitTimeoutMs = 0L,
        )
        assertFalse(ticket.resolved)
        assertNotNull(WhaleWebRenderer.getTakeover(ticket.id))

        val ok = WhaleWebRenderer.resolveTakeover(ticket.id, continued = true, note = "用户已完成验证")
        assertTrue(ok)
        val updated = WhaleWebRenderer.getTakeover(ticket.id)
        assertNotNull(updated)
        assertTrue(updated!!.resolved)
        assertTrue(updated.continued)
        assertEquals("用户已完成验证", updated.note)
    }

    // --- 2. Goal Ledger v2 Progress & Backward Compatibility ---

    @Test
    fun eval03_goalLedgerComputesProgressPctAndRoundTripsV2Fields() {
        val g = WhaleGoalGraphStore.Goal(
            id = "goal-japan",
            title = "筹备 10 月日本旅行",
            status = "active",
            nextAction = "比价机票并锁定酒店",
            subTasks = listOf("办签证", "订机票", "订酒店", "做行程表"),
            blockers = "等待确认同行人数",
            updatedAt = 1_700_000_000_000L,
            completedSubTasks = listOf("办签证", "订机票"),
            targetDate = "2026-10-01",
            linkedTopics = listOf("旅行", "预算"),
            autonomyLevel = "auto_prep",
            lastProgressNote = "已完成签证材料核对",
            lastReviewedAt = 1_700_000_000_000L,
        )
        assertEquals(50, g.progressPct)

        val json = g.json()
        assertEquals(50, json.getInt("progressPct"))
        val restored = WhaleGoalGraphStore.Goal.fromJson(json)
        assertNotNull(restored)
        assertEquals("2026-10-01", restored!!.targetDate)
        assertEquals("auto_prep", restored.autonomyLevel)
        assertEquals(2, restored.completedSubTasks.size)
        assertEquals(50, restored.progressPct)

        // 兼容旧版未含 v2 字段的 JSON
        val legacy = JSONObject()
            .put("id", "goal-old")
            .put("title", "旧版目标")
            .put("status", "active")
            .put("nextAction", "继续推进")
            .put("subTasks", JSONArray(listOf("步骤一")))
            .put("blockers", "")
            .put("updatedAt", 100L)
        val parsedLegacy = WhaleGoalGraphStore.Goal.fromJson(legacy)
        assertNotNull(parsedLegacy)
        assertEquals("ask_first", parsedLegacy!!.autonomyLevel)
        assertEquals(0, parsedLegacy.progressPct)
    }

    // --- 3. L3 Procedural Skills Tokenization & Serialization ---

    @Test
    fun eval04_proceduralSkillsTokenizeMixedQueriesAndRoundTripMetadata() {
        val tokens = WhalePlaybookStore.tokenize("统计 11 月电费并导出 CSV 报表")
        assertTrue(tokens.contains("11"))
        assertTrue(tokens.contains("csv"))
        assertTrue(tokens.contains("电费"))
        assertTrue(tokens.contains("统计"))

        val pb = WhalePlaybookStore.Playbook(
            id = "pb-1",
            trigger = "统计月度电费账单",
            steps = "优先按已验证工具链执行：whale_recall → whale_code_run",
            updatedAt = 1_700_000_000_000L,
            toolChain = listOf("whale_recall", "whale_code_run"),
            successCount = 3,
            source = "auto_distilled",
            verified = true,
        )
        val restored = WhalePlaybookStore.Playbook.fromJson(pb.json())
        assertNotNull(restored)
        assertEquals(3, restored!!.successCount)
        assertEquals("auto_distilled", restored.source)
        assertEquals(listOf("whale_recall", "whale_code_run"), restored.toolChain)
        assertTrue(restored.verified)
    }

    // --- 4. Multi-Agent Reliability v2 ---

    @Test
    fun eval05_multiAgentPowGuardAndVerificationGateEnforceHonestCompletion() {
        val fake203ms = WhaleSuperagentCore.ProofOfWorkGuard.verify("完成", elapsedMs = 203L, toolCallCount = 0)
        assertFalse(fake203ms.ok)
        assertTrue(fake203ms.retryable)

        val realWork = WhaleSuperagentCore.ProofOfWorkGuard.verify(
            reply = "已完成 5 项帧率优化并写入黑板 artifact/perf_report",
            elapsedMs = 8200L,
            toolCallCount = 4,
        )
        assertTrue(realWork.ok)

        val criteria = WhaleSuperagentCore.VerificationGate.parseCriteria("1. 输出黑板报告；2. 无编译错误；3. 实测 55fps")
        assertEquals(3, criteria.size)
        val verdictFail = WhaleSuperagentCore.VerificationGate.parseVerdict(
            """{"verdict":"fail","summary":"缺少真机帧率证据","checks":[{"item":"实测 55fps","passed":false,"evidence":"仅有静态推测"}]}""",
            criteria,
        )
        assertFalse(verdictFail.passed)
        assertTrue(verdictFail.failedItems.first().contains("实测 55fps"))
        assertEquals(
            WhaleSuperagentCore.TicketStage.WORKING_VERIFYING,
            WhaleSuperagentCore.computeStage(reportState = "verifying", assignmentState = "verifying"),
        )
    }

    // --- 5. Memory Classification & Bond Stage Evolution ---

    @Test
    fun eval06_emotionBondLadderAndMemoryTaxonomyStayAccurate() {
        var state = WhaleEmotionEngine.defaultState("default", "鲸鱼娘")
        assertEquals(WhaleEmotionEngine.BondStage.WARMING_UP, state.bondStage)

        repeat(6) {
            state = WhaleEmotionEngine.evolveFromTurn(state, "谢谢你帮我整理代码架构，太靠谱啦！", hourOfDay = 20)
        }
        assertTrue(state.interactions >= 6)
        assertTrue(state.bondLevel >= 2)
        val prompt = WhaleEmotionEngine.buildDynamicPrompt(state)
        assertTrue(prompt.contains("当前情感与性格养成状态"))
        assertTrue(prompt.contains("关系阶段"))

        assertEquals(
            WhaleMemoryTaxonomy.Category.PREFERENCE,
            WhaleMemoryTaxonomy.classify("我比较喜欢深色像素主题，不喜欢太花哨的弹窗"),
        )
        assertEquals(
            WhaleMemoryTaxonomy.Category.CONSTRAINT,
            WhaleMemoryTaxonomy.classify("我对花生严重过敏，严禁推荐含花生的食物"),
        )
    }

    @Test
    fun eval_taskBudgetCapAndResetOnResume() {
        assertTrue(TaskBudgetPolicy.TOKEN_CAP >= 2_000_000L)
        assertTrue(TaskBudgetPolicy.TIME_CAP_MS >= 40L * 60L * 1000L)
        val key = "whale-worker-eval-budget-reset"
        TaskBudgetLedger.reset(key)
        TaskBudgetLedger.note(key, 800_000L, nowMs = 1_000L)
        assertEquals(TaskBudgetPolicy.Verdict.CONTINUE, TaskBudgetPolicy.evaluate(5_000L, TaskBudgetLedger.tokens(key)))
        TaskBudgetLedger.note(key, TaskBudgetPolicy.TOKEN_CAP, nowMs = 2_000L)
        assertEquals(TaskBudgetPolicy.Verdict.PAUSE, TaskBudgetPolicy.evaluate(5_000L, TaskBudgetLedger.tokens(key)))
        TaskBudgetLedger.reset(key)
        assertEquals(0L, TaskBudgetLedger.tokens(key))
        assertEquals(0L, TaskBudgetLedger.elapsed(key, 10_000L))
        assertEquals(TaskBudgetPolicy.Verdict.CONTINUE, TaskBudgetPolicy.evaluate(0L, TaskBudgetLedger.tokens(key)))
    }

    @Test
    fun eval07_crossChannelPetAppMemorySyncAndInvalidation() {
        val rows = JSONArray()
            .put(JSONObject().put("id", "u1").put("role", "user").put("text", "我刚买了台 Mac Mini 准备跑本地模型").put("source", "app").put("atMs", 1_000_000L))
            .put(JSONObject().put("id", "a1").put("role", "assistant").put("text", "好耶，推荐先测 32B 量化版本").put("source", "app").put("atMs", 1_000_001L))
            .put(JSONObject().put("id", "u2").put("role", "user").put("text", "桌宠帮我记住我喜欢冰美式").put("source", "pet").put("atMs", 1_005_000L))
            .put(JSONObject().put("id", "a2").put("role", "assistant").put("text", "已记住你喜欢冰美式").put("source", "pet").put("atMs", 1_005_001L))

        // Pet side sees App turns, excludes its own pet turns
        val (petPrompt, petWatermark) = WhaleSharedChatStore.formatCrossChannelBridge(
            rows = rows,
            currentSource = "pet",
            sinceMs = 0L,
            nowMs = 1_010_000L,
        )
        assertTrue(petPrompt.contains("App 主界面"))
        assertTrue(petPrompt.contains("Mac Mini"))
        assertFalse(petPrompt.contains("冰美式"))
        assertEquals(1_000_001L, petWatermark)

        // Once watermark advances, already-synced turns are NOT re-injected
        val (petPromptAfter, _) = WhaleSharedChatStore.formatCrossChannelBridge(
            rows = rows,
            currentSource = "pet",
            sinceMs = petWatermark,
            nowMs = 1_010_000L,
        )
        assertEquals("", petPromptAfter)

        // App side sees Pet turns, excludes its own app turns
        val (appPrompt, appWatermark) = WhaleSharedChatStore.formatCrossChannelBridge(
            rows = rows,
            currentSource = "app",
            sinceMs = 0L,
            nowMs = 1_010_000L,
        )
        assertTrue(appPrompt.contains("悬浮桌宠"))
        assertTrue(appPrompt.contains("冰美式"))
        assertFalse(appPrompt.contains("Mac Mini"))
        assertEquals(1_005_001L, appWatermark)

        // Transcript persists lastSharedSyncMs and markAllFrozenDirty invalidates both Pet & App sessions
        val tmpDir = java.nio.file.Files.createTempDirectory("whale-sync-eval").toFile()
        try {
            val transcripts = WhaleSessionTranscript(tmpDir)
            transcripts.save("whale-app-main", WhaleSessionTranscript.State(frozenStablePrefix = "old-app", lastSharedSyncMs = appWatermark))
            transcripts.save("whale-pet", WhaleSessionTranscript.State(frozenStablePrefix = "old-pet", lastSharedSyncMs = petWatermark))
            assertEquals(appWatermark, transcripts.load("whale-app-main")?.lastSharedSyncMs)
            assertEquals(petWatermark, transcripts.load("whale-pet")?.lastSharedSyncMs)
            transcripts.markAllFrozenDirty()
            assertTrue(transcripts.load("whale-app-main")?.frozenDirty == true)
            assertTrue(transcripts.load("whale-pet")?.frozenDirty == true)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun eval08_teamCompletionCoordinatorWakeupBarrierAndPrompt() {
        assertFalse(WorkerRuntimeWake.shouldTriggerCoordinatorWakeup(activeWorkerCount = 1, pendingReportCount = 2, consecutiveWakeups = 0))
        assertTrue(WorkerRuntimeWake.shouldTriggerCoordinatorWakeup(activeWorkerCount = 0, pendingReportCount = 2, consecutiveWakeups = 0))
        assertFalse(WorkerRuntimeWake.shouldTriggerCoordinatorWakeup(activeWorkerCount = 0, pendingReportCount = 1, consecutiveWakeups = 3))

        val prompt = WorkerRuntimeWake.buildCoordinatorWakeupPrompt(
            listOf(
                WorkerRuntimeWake.CompletedWorkerReport(
                    workerId = "w1",
                    title = "竞品调研",
                    roleLabel = "学者",
                    handoffKey = "party/researcher/w1",
                    state = "done",
                    summary = "已完成 3 份核心指标对比",
                    finishedAtMs = 1000L,
                ),
                WorkerRuntimeWake.CompletedWorkerReport(
                    workerId = "w2",
                    title = "脚本验证",
                    roleLabel = "圣骑",
                    handoffKey = "party/verifier/w2",
                    state = "paused",
                    summary = "已跑完 80% 用例，剩余边界待补跑",
                    finishedAtMs = 2000L,
                ),
            ),
        )
        assertTrue(prompt.contains("共 2 项"))
        assertTrue(prompt.contains("party/researcher/w1"))
        assertTrue(prompt.contains("阶段暂存（可自主续跑）"))
        assertTrue(prompt.contains("不要把半成品直接甩给主人"))
    }
}
