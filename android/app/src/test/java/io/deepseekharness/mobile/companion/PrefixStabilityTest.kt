package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/**
 * 用和引擎相同的纯函数模拟多轮请求。
 * 完整的 WhaleNativeAgentEngine.send 依赖 Android Context，JVM 单测不跑真机网络。
 */
class PrefixStabilityTest {
    @Rule @JvmField val folder = TemporaryFolder()

    @Before
    fun resetMemory() {
        WhaleKvPrefixCacheGuard.resetForTest()
        WhalePrefixTrace.resetForTest()
    }

    @Test
    fun twelveTurnsStayBytePrefixIncludingTools() {
        val sim = sim()
        val toolAt = setOf(2, 5, 8)
        repeat(12) { n ->
            val tool = if (n in toolAt) "whale_code_read" else null
            val output = if (tool != null) "result-$n-" + "x".repeat(if (n == 2) 12_000 else 40_000) else null
            sim.turn("第${n + 1}轮问题", "第${n + 1}轮回答", tool, output, clientTurnIndex = n + 1)
        }
        assertEquals(List(12) { -1 }, sim.breaks)
        assertEquals(1, sim.systemTexts.toSet().size)
        assertEquals(1, sim.toolsJsons.toSet().size)
        val early = sim.toolBodies[3]
        val late = sim.toolBodies[6]
        assertNotNull(early)
        assertNotNull(late)
        assertTrue(early!!.length < 12_000)
        assertTrue(late!!.length < 40_000)
        assertTrue(jsonContains(sim.lastRequest, early))
        assertTrue(jsonContains(sim.lastRequest, late))
    }

    @Test
    fun turnsFifteenThroughThirtyIgnoreSlidingHistory() {
        val sim = sim()
        val ui = ArrayList<Pair<String, String>>()
        repeat(30) { n ->
            val window = ui.takeLast(14)
            sim.turn(
                user = "滑动窗口第${n + 1}句",
                assistant = "回答${n + 1}",
                historyWindow = window,
                clientTurnIndex = n + 1,
            )
            ui.add("user" to "界面上较短的第${n + 1}句")
            ui.add("assistant" to "界面摘要${n + 1}")
        }
        assertEquals(List(30) { -1 }, sim.breaks)
        assertFalse(WhalePromptLayout.shouldRebuild(true, 14, "a-14", 15, "a-14", 14))
    }

    @Test
    fun stalledVisibleWindowDoesNotReplaceTheTranscript() {
        val sim = sim()
        repeat(8) { n -> sim.turn("第${n + 1}轮", "答${n + 1}", clientTurnIndex = n + 1) }
        val before = sim.lastRequest
        sim.turn(
            user = "窗口滑走之后",
            assistant = "仍接在转录后面",
            historyWindow = listOf("user" to "界面旧句", "assistant" to "界面旧答"),
            clientTurnIndex = 4,
        )
        assertEquals(-1, sim.breaks.last())
        assertTrue(WhalePromptLayout.isJsonArrayBytePrefix(before, sim.lastRequest))
        assertFalse(sim.lastRequest.contains("界面旧句"))
        assertFalse(WhalePromptLayout.shouldRebuild(true, 8, "a-8", 9, "push-id", 0))
        assertFalse(WhalePromptLayout.shouldRebuild(true, 8, "a-8", 4, "a-8", 20))
        assertTrue(WhalePromptLayout.shouldRebuild(true, 8, "a-8", 4, "other", 20))
        assertFalse(WhalePromptLayout.shouldRebuild(true, 8, "a-8", 4, "other", 0))
    }

    @Test
    fun divergentAssistantAndStalledIndexRebuildsFromTheWindow() {
        val sim = sim()
        repeat(8) { n -> sim.turn("第${n + 1}轮", "答${n + 1}", clientTurnIndex = n + 1) }
        sim.turn(
            user = "窗口滑走之后",
            assistant = "按界面重写",
            historyWindow = listOf("user" to "界面旧句", "assistant" to "界面旧答"),
            clientTurnIndex = 4,
            clientAssistantTurnId = "other",
        )
        assertTrue(sim.breaks.last() >= 0)
        assertTrue(sim.lastRequest.contains("界面旧句"))
    }

    @Test
    fun compactionCanStartOnTheFirstRoundOnceTheTranscriptIsLong() {
        assertTrue(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 0, -1))
        assertFalse(WhalePromptLayout.shouldCompact(10_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 0, -1))
        assertFalse(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 1, 0))
        assertTrue(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 4, 0))
        assertFalse(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 0, -1, userTurn = 11, lastCompactedUserTurn = 10))
        assertTrue(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 0, -1, userTurn = 14, lastCompactedUserTurn = 10))
        assertFalse(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 0, -1, userTurn = 10, lastCompactedUserTurn = 10))
        assertTrue(WhalePromptLayout.shouldCompact(50_000, WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD, 4, 0, userTurn = 10, lastCompactedUserTurn = 10))
    }

    @Test
    fun restartKeepsFrozenPrefixAndAppends() {
        val dir = folder.newFolder("restart")
        val first = sim(dir)
        repeat(3) { n -> first.turn("重启前$n", "答$n", clientTurnIndex = n + 1) }
        val frozenBefore = WhaleSessionTranscript(dir).load("whale-main")!!.frozenStablePrefix
        WhaleKvPrefixCacheGuard.resetForTest()
        val second = sim(dir, frozenIfMissing = "记忆已经变了，不该写进旧前缀")
        second.turn("重启后继续", "还在", clientTurnIndex = 4)
        val frozenAfter = WhaleSessionTranscript(dir).load("whale-main")!!.frozenStablePrefix
        assertEquals(frozenBefore, frozenAfter)
        assertEquals(-1, second.breaks.last())
        assertTrue(WhalePromptLayout.isJsonArrayBytePrefix(first.lastRequest, second.lastRequest))
    }

    @Test
    fun modelStaysPinnedInsideASessionEvenAtPeak() {
        val peak = Instant.parse("2026-12-07T02:30:00Z").toEpochMilli()
        assertTrue(WhaleTokenMeter.isDeepSeekPeakUtc(peak))
        val short = WhaleModelRouter.route("deepseek-v4-pro", "好", false, 0f, peak)
        val deep = WhaleModelRouter.route("deepseek-v4-pro", "请分析一下这个方案的风险并给出规划", false, 0f, peak)
        assertEquals("deepseek-flash", short.model)
        assertEquals("deepseek-v4-pro", deep.model)

        val sim = sim(now = peak)
        sim.turn("好", "在", clientTurnIndex = 1)
        sim.turn("请分析一下这个方案的风险并给出规划", "分析如下", clientTurnIndex = 2)
        assertEquals(listOf("deepseek-flash", "deepseek-flash"), sim.models)

        val fresh = sim(now = peak)
        fresh.sessionId = "whale-other"
        fresh.turn("请分析一下这个方案的风险并给出规划", "另一段", clientTurnIndex = 1)
        fresh.turn("好", "仍用深模型", clientTurnIndex = 2)
        assertEquals(listOf("deepseek-v4-pro", "deepseek-v4-pro"), fresh.models)
        assertEquals("deepseek-v4-pro", WhaleSessionModelPin.compactionModel("deepseek-v4-pro", ""))
        assertEquals("deepseek-chat", WhaleSessionModelPin.compactionModel("deepseek-v4-pro", "deepseek-chat"))
        val switched = WhaleSessionModelPin.resolve(
            "deepseek-chat",
            "deepseek-v4-pro",
            "deepseek-v4-pro:old",
            WhaleSessionModelPin.fingerprint("deepseek-v4-pro", "another-test-key"),
            false,
        )
        assertEquals("model_switch", switched.reason)
        assertEquals("deepseek-v4-pro", switched.model)
    }

    @Test
    fun compactionBreaksOnceThenAppendsAndKeepsToolPairs() {
        val sim = sim()
        sim.turn("目标", "开始", toolName = "whale_code_read", toolOutput = "旧工具结果-" + "k".repeat(20_000), clientTurnIndex = 1)
        sim.turn("补一句", "继续", clientTurnIndex = 2)
        sim.turn("再补", "仍在", toolName = "whale_code_read", toolOutput = "kept-tool-result", clientTurnIndex = 3)
        val before = sim.lastRequest
        val beforeHashes = sim.lastHashes()
        val folded = sim.compact(summary = "用户要做完这件事。已确认的事实写在这里，足够当检查点。")
        assertNotNull(folded)
        assertTrue(WhalePromptLayout.toolCallPairsBalanced(folded))
        assertTrue(folded.toString().contains("kept-tool-result"))
        assertTrue(folded.toString().contains("call-3"))
        assertEquals("deepseek-flash", sim.compactionModelUsed)
        val compactReq = JSONArray(before).put(JSONObject().put("role", "user").put("content", WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_INSTRUCTION))
        assertTrue(WhalePromptLayout.isJsonArrayBytePrefix(before, compactReq.toString()))
        sim.turn("压缩后的下一句", "接上", clientTurnIndex = 4, replacePrior = folded)
        assertTrue(sim.breaks.last() > 0)
        repeat(3) { n -> sim.turn("压缩后再聊${n + 1}", "纯追加${n + 1}", clientTurnIndex = 5 + n) }
        assertEquals(listOf(-1, -1, -1), sim.breaks.takeLast(3))
        assertTrue(beforeHashes.isNotEmpty())
    }

    @Test
    fun toolResultsAreFrozenOnce() {
        val exploratory = "e".repeat(12_000)
        val once = WhalePromptLayout.freezeToolResult("whale_web_search", exploratory)
        assertTrue(once.length < exploratory.length)
        val heavy = "h".repeat(40_000)
        val frozenHeavy = WhalePromptLayout.freezeToolResult("whale_code_read", heavy)
        assertTrue(frozenHeavy.length < 36_000)
        val sim = sim()
        sim.turn("看长输出", "看过了", "whale_web_search", exploratory, clientTurnIndex = 1)
        val captured = sim.toolBodies.values.first()
        assertEquals(once, captured)
        sim.turn("别改旧结果", "没改", clientTurnIndex = 2)
        sim.turn("再确认", "还是原文", "whale_code_read", heavy, clientTurnIndex = 3)
        assertEquals(frozenHeavy, sim.toolBodies.getValue(3))
        sim.turn("下一轮仍带着原文", "没改过", clientTurnIndex = 4)
        assertTrue(jsonContains(sim.lastRequest, captured))
        assertTrue(jsonContains(sim.lastRequest, sim.toolBodies.getValue(3)))
        assertFalse(jsonContains(sim.lastRequest, exploratory))
        assertFalse(jsonContains(sim.lastRequest, heavy))
    }

    @Test
    fun callersDoNotUseOrClearTheMainTranscript() {
        val dir = folder.newFolder("isolation")
        val main = sim(dir)
        main.turn("主会话", "在", clientTurnIndex = 1)
        val file = WhaleSessionTranscript(dir).load("whale-main")
        assertNotNull(file)
        assertEquals("whale-offline-oq-9", WhalePromptLayout.offlineSessionId("oq-9"))
        val overlay = WhalePromptLayout.overlaySessionId("whale-main")
        assertTrue(overlay.startsWith("whale-overlay-"))
        assertNotEquals("whale-main", overlay)
        assertEquals("whale-overlay-ask", WhalePromptLayout.overlaySessionId(null))
        assertFalse(WhalePromptLayout.usesTranscript(overlay))
        assertFalse(WhalePromptLayout.usesTranscript("whale-offline-oq-9"))
        assertFalse(WhalePromptLayout.usesTranscript("whale-overlay-ask"))
        assertFalse(WhalePromptLayout.usesTranscript("whale-worker-job"))
        assertTrue(WhalePromptLayout.usesTranscript("whale-main"))
        assertFalse(WhalePromptLayout.CLEAR_ON_EMPTY_HISTORY)
        val kept = WhalePromptLayout.adoptPrior(true, emptyList(), file!!.messages)
        assertEquals(file.messages.toString(), kept.toString())
        assertNotNull(WhaleSessionTranscript(dir).load("whale-main"))
    }

    @Test
    fun petTurnsExtendAndKeepSystemStable() {
        val card = JSONObject()
            .put("name", "小鲸")
            .put("postHistory", "小鲸保持角色")
            .put(
                "worldBook",
                JSONObject().put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("constant", true).put("enabled", true).put("content", "恒定设定").put("keys", JSONArray().put("灯塔")))
                        .put(JSONObject().put("constant", false).put("enabled", true).put("content", "触发条目").put("keys", JSONArray().put("灯塔"))),
                ).toString(),
            )
        val system = WhalePromptLayout.petStaticSystem(card)
        assertTrue(system.contains("恒定设定"))
        assertFalse(system.contains("触发条目"))
        val dialogue = ArrayList<Pair<String, String>>()
        var previous: JSONArray? = null
        var last = ""
        repeat(3) { n ->
            val user = if (n == 1) "我们去灯塔看看" else "第${n + 1}句闲聊"
            dialogue.add("user" to user)
            val historyText = dialogue.joinToString("\n") { it.second }
            val volatile = WhalePromptLayout.petVolatile(
                "主人：小赵",
                "秘书台账：空",
                WhalePromptLayout.petTriggeredWorld(card, historyText),
                PetRoleplayPrompt.afterHistory(card),
            )
            val messages = WhalePromptLayout.alignPetMessages(previous, system, dialogue, volatile)
            assertEquals(system, messages.getJSONObject(0).getString("content"))
            if (last.isNotEmpty()) assertTrue(WhalePromptLayout.isJsonArrayBytePrefix(last, messages.toString()))
            val visibleUser = (0 until messages.length()).mapNotNull { messages.optJSONObject(it) }
                .last { it.optString("role") == "user" && !it.optString("content").startsWith(WhalePromptLayout.PET_VOLATILE_PREFIX) }
            assertFalse(visibleUser.getString("content").contains("小鲸保持角色"))
            assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").startsWith(WhalePromptLayout.PET_VOLATILE_PREFIX))
            if (n >= 1) assertTrue(messages.toString().contains("触发条目"))
            last = messages.toString()
            val saved = JSONArray(messages.toString())
            saved.put(JSONObject().put("role", "assistant").put("content", "角色回复$n"))
            previous = saved
            dialogue.add("assistant" to "角色回复$n")
        }
    }

    @Test
    fun workersShareSystemAndTools() {
        val system = WhalePromptLayout.workerSystemPrompt()
        assertFalse(system.contains("Session="))
        val tools = JSONArray().put(JSONObject().put("type", "function").put("function", JSONObject().put("name", "whale_recall")))
        val left = WhalePromptLayout.assemble(system, null, JSONArray(), WhalePromptLayout.workerUserContent("whale-worker-a", "动态", "同一任务"))
        val right = WhalePromptLayout.assemble(system, null, JSONArray(), WhalePromptLayout.workerUserContent("whale-worker-b-s2", "动态", "同一任务"))
        assertEquals(left.getJSONObject(0).toString(), right.getJSONObject(0).toString())
        assertEquals(tools.toString(), JSONArray(tools.toString()).toString())
        assertNotEquals(left.getJSONObject(1).getString("content"), right.getJSONObject(1).getString("content"))
        assertTrue(left.getJSONObject(1).getString("content").contains("whale-worker-a"))
        assertTrue(left.getJSONObject(1).getString("content").contains("上一阶段") || !left.getJSONObject(1).getString("content").contains("Session="))
    }

    @Test
    fun usageBucketsAndPrefixBreakAt() {
        val withMiss = JSONObject()
            .put("prompt_tokens", 100)
            .put("prompt_cache_hit_tokens", 80)
            .put("prompt_cache_miss_tokens", 20)
        assertEquals(80L, WhaleTokenMeter.extractCacheHitTokens(withMiss))
        assertEquals(20L, WhaleTokenMeter.extractCacheMissTokens(withMiss))
        val zeroMiss = JSONObject().put("prompt_cache_miss_tokens", 0)
        assertEquals(0L, WhaleTokenMeter.extractCacheMissTokens(zeroMiss))
        val absent = JSONObject().put("prompt_tokens", 50).put("prompt_cache_hit_tokens", 10)
        assertEquals(null, WhaleTokenMeter.extractCacheMissTokens(absent))

        val hitMiss = WhaleUsageBuckets.normalize(100, 80, 20)
        assertEquals(100L, hitMiss.first)
        assertEquals(80L, hitMiss.second)
        assertEquals(20L, hitMiss.third)
        val fallback = WhaleUsageBuckets.normalize(50, 10, null)
        assertEquals(50L, fallback.first)
        assertEquals(10L, fallback.second)
        assertEquals(40L, fallback.third)

        val scenes = JSONObject()
        WhaleUsageBuckets.add(scenes, "chat", 80, 20)
        WhaleUsageBuckets.add(scenes, "pet_router", 0, 30)
        WhaleUsageBuckets.add(scenes, "vision", 1, 9)
        val rows = WhaleUsageBuckets.bySceneArray(scenes)
        assertEquals(3, rows.length())
        assertEquals(0.8, WhaleUsageBuckets.ratioOf(scenes, setOf("chat")), 0.0001)
        assertEquals(1.0 / 40.0, WhaleUsageBuckets.ratioOf(scenes, WhaleUsageBuckets.BACKGROUND_SCENES), 0.0001)

        val base = listOf("sys", "frozen", "u1")
        assertEquals(-1, WhalePrefixTrace.prefixBreakAt(emptyList(), base))
        assertEquals(-1, WhalePrefixTrace.prefixBreakAt(base, base + "a1"))
        assertEquals(1, WhalePrefixTrace.prefixBreakAt(base, listOf("sys", "CHANGED", "u1")))
        assertEquals(0, WhalePrefixTrace.prefixBreakAt(base, listOf("other", "frozen", "u1")))
    }

    @Test
    fun thirtyTurnsWithRestartAndCompactionBreakOnlyAtCompaction() {
        val dir = folder.newFolder("thirty")
        val sim = sim(dir)
        repeat(6) { n -> sim.turn("前$n", "答$n", clientTurnIndex = n + 1) }
        WhaleKvPrefixCacheGuard.resetForTest()
        val resumed = sim(dir)
        resumed.breaks.addAll(sim.breaks)
        repeat(4) { n -> resumed.turn("中$n", "答中$n", clientTurnIndex = 7 + n) }
        val folded = resumed.compact("检查点足够长，用来接上后面的对话，不要丢掉最近两轮。")
        assertNotNull(folded)
        resumed.turn("折之后", "接上了", clientTurnIndex = 11, replacePrior = folded)
        val breakIndex = resumed.breaks.lastIndex
        repeat(3) { n -> resumed.turn("尾$n", "尾答$n", clientTurnIndex = 12 + n) }
        resumed.breaks.forEachIndexed { index, value ->
            if (index == breakIndex) assertTrue(value > 0) else assertEquals(-1, value)
        }
        assertTrue(resumed.breaks.size >= 14)
    }

    private fun jsonContains(json: String, text: String): Boolean {
        val quoted = JSONObject.quote(text)
        return json.contains(quoted.substring(1, quoted.length - 1))
    }

    private fun sim(dir: java.io.File = folder.newFolder(), now: Long = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli(), frozenIfMissing: String = "冻结的会话上下文"): ChatSim {
        return ChatSim(dir, now, frozenIfMissing)
    }

    private class ChatSim(
        private val dir: java.io.File,
        private val now: Long,
        private val frozenIfMissing: String,
    ) {
        var sessionId: String = "whale-main"
        private val store = WhaleSessionTranscript(dir)
        private val system = "你是鲸鱼助手。这段系统提示在整个会话里保持不变。"
        private val tools = JSONArray().put(JSONObject().put("type", "function").put("function", JSONObject().put("name", "whale_recall")))
        val breaks = ArrayList<Int>()
        val models = ArrayList<String>()
        val systemTexts = ArrayList<String>()
        val toolsJsons = ArrayList<String>()
        val toolBodies = LinkedHashMap<Int, String>()
        var lastRequest: String = ""
        var compactionModelUsed: String = ""
        private var requestFile = java.io.File(dir, "last-request.txt")

        init {
            if (requestFile.isFile) lastRequest = requestFile.readText()
        }

        fun lastHashes(): List<String> = WhaleSessionTranscript.hashesOf(store.load(sessionId)?.lastRequestHashes ?: JSONArray())

        fun turn(
            user: String,
            assistant: String,
            toolName: String? = null,
            toolOutput: String? = null,
            historyWindow: List<Pair<String, String>>? = null,
            clientTurnIndex: Int? = null,
            replacePrior: JSONArray? = null,
            clientAssistantTurnId: String? = null,
        ) {
            val state = store.load(sessionId)
            if (replacePrior != null && state != null) {
                state.messages = replacePrior
            }
            val fingerprint = WhaleSessionModelPin.fingerprint("deepseek-v4-pro", "test-key-not-secret")
            val routed = WhaleModelRouter.route("deepseek-v4-pro", user, false, 0f, now).model
            val pin = WhaleSessionModelPin.resolve(
                state?.sessionModel,
                routed,
                state?.modelFingerprint,
                fingerprint,
                state?.sessionModel.isNullOrBlank(),
            )
            models.add(pin.model)
            val frozen = when {
                state == null || state.frozenDirty || state.frozenStablePrefix.isEmpty() -> frozenIfMissing
                else -> state.frozenStablePrefix
            }
            val rebuild = WhalePromptLayout.shouldRebuild(
                hasTranscript = state != null && state.messages.length() > 0,
                transcriptUserTurns = state?.clientTurnIndex ?: 0,
                transcriptAssistantId = state?.lastAssistantTurnId.orEmpty(),
                clientTurnIndex = clientTurnIndex,
                lastAssistantTurnId = clientAssistantTurnId ?: state?.lastAssistantTurnId,
                historyCount = historyWindow?.size ?: 0,
            )
            val prior = if (replacePrior != null) replacePrior else WhalePromptLayout.adoptPrior(rebuild, historyWindow.orEmpty(), state?.messages)
            val messages = WhalePromptLayout.assemble(system, frozen, prior, "用户消息：$user")
            systemTexts.add(messages.getJSONObject(0).getString("content"))
            toolsJsons.add(tools.toString())
            val previous = WhaleSessionTranscript.hashesOf(state?.lastRequestHashes ?: JSONArray())
            val hashes = WhalePrefixTrace.messageHashes(messages)
            val breakAt = WhalePrefixTrace.prefixBreakAt(previous, hashes)
            breaks.add(breakAt)
            if (lastRequest.isNotEmpty() && breakAt < 0 && replacePrior == null) {
                assertTrue(WhalePromptLayout.isJsonArrayBytePrefix(lastRequest, messages.toString()))
            }
            lastRequest = messages.toString()
            requestFile.writeText(lastRequest)
            val committed = WhalePromptLayout.tailAfterHeader(messages, WhalePromptLayout.headerCount(frozen))
            if (toolName != null) {
                val body = WhalePromptLayout.freezeToolResult(toolName, toolOutput.orEmpty())
                toolBodies[clientTurnIndex ?: toolBodies.size + 1] = body
                committed.put(
                    JSONObject().put("role", "assistant").put("content", "").put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "call-$clientTurnIndex")
                                .put("type", "function")
                                .put("function", JSONObject().put("name", toolName).put("arguments", "{}")),
                        ),
                    ),
                )
                committed.put(JSONObject().put("role", "tool").put("tool_call_id", "call-$clientTurnIndex").put("content", body))
            }
            committed.put(JSONObject().put("role", "assistant").put("content", assistant))
            val next = state ?: WhaleSessionTranscript.State()
            next.messages = committed
            next.frozenStablePrefix = frozen
            next.frozenDirty = false
            next.sessionModel = pin.model
            next.modelFingerprint = fingerprint
            next.toolsHash = toolsJsons.last()
            next.clientTurnIndex = clientTurnIndex ?: (next.clientTurnIndex + 1)
            next.lastAssistantTurnId = "a-${next.clientTurnIndex}"
            val hashArr = JSONArray()
            hashes.forEach { hashArr.put(it) }
            next.lastRequestHashes = hashArr
            store.save(sessionId, next)
        }

        fun compact(summary: String): JSONArray {
            val state = store.load(sessionId) ?: error("没有转录")
            compactionModelUsed = WhaleSessionModelPin.compactionModel(state.sessionModel, "")
            val header = 2
            val messages = WhalePromptLayout.assemble(system, state.frozenStablePrefix, state.messages, "占位，折叠前会去掉")
            messages.remove(messages.length() - 1)
            val folded = WhalePromptLayout.foldOldestTurns(messages, summary, header, keepUserTurns = 2)
                ?: error("没有折叠")
            val tail = WhalePromptLayout.tailAfterHeader(folded, header)
            state.messages = tail
            store.save(sessionId, state)
            return tail
        }
    }
}
