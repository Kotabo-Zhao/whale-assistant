package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleConversationExperienceTest {
    @Test
    fun ackIsShortAndNamesTheFirstStepWithoutWaitingForTheModel() {
        val ack = WhaleConversationExperience.composeAck("帮我看一下手机电量")
        assertEquals("我先看下设备状态", ack)
        assertTrue(ack.length <= 20)
        assertEquals("", WhaleConversationExperience.composeAck("你好"))
        val planned = WhaleConversationExperience.composeAck("处理一下", "去查资料")
        assertTrue(planned.startsWith("我先"))
        assertTrue(planned.length <= 20)
    }

    @Test
    fun interimTextSurvivesTheFinalRound() {
        val kept = WhaleConversationExperience.retainSpokenBeforeTools("我先去查电量。", "电量还有 80%。")
        assertEquals(listOf("我先去查电量。", "电量还有 80%。"), kept)
        val same = WhaleConversationExperience.retainSpokenBeforeTools("就这句", "就这句")
        assertEquals(listOf("就这句"), same)
    }

    @Test
    fun progressIsOnlyResultBlockerOrPlan() {
        assertEquals("blocker", WhaleConversationExperience.classifyMilestone("whale_web_fetch", false, "网页打不开")?.level)
        assertEquals("result", WhaleConversationExperience.classifyMilestone("whale_web_search", true, "查到三篇")?.level)
        assertEquals("plan", WhaleConversationExperience.classifyMilestone("whale_worker_submit", true, "改去后台")?.level)
        assertEquals(null, WhaleConversationExperience.classifyMilestone("whale_phone_back", true, "返回上一页"))
    }

    @Test
    fun riskGateParksSendDeleteInstallAndPayment() {
        assertTrue(WhaleConversationExperience.requiresApproval(WhaleConversationExperience.riskTier("whale_share_text", """{"text":"你好"}""")))
        assertTrue(WhaleConversationExperience.requiresApproval(WhaleConversationExperience.riskTier("whale_knowledge_delete", """{"id":"1"}""")))
        assertTrue(WhaleConversationExperience.requiresApproval(WhaleConversationExperience.riskTier("whale_py_install", """{"name":"requests"}""")))
        assertEquals(
            WhaleConversationExperience.RiskTier.PAYMENT,
            WhaleConversationExperience.riskTier("whale_phone_action", """{"target":"确认支付"}"""),
        )
        assertFalse(WhaleConversationExperience.requiresApproval(WhaleConversationExperience.riskTier("whale_device_status", "{}")))
        assertTrue(WhaleConversationExperience.approvalSummary("whale_share_text", """{"text":"草稿"}""").contains("草稿"))
    }

    @Test
    fun cancelTargetsOneTaskOrEveryRunningTask() {
        assertEquals(listOf("job-1"), WhaleConversationExperience.cancelTargets("job-1", listOf("job-1", "job-2")))
        assertEquals(listOf("job-1", "job-2"), WhaleConversationExperience.cancelTargets(null, listOf("job-1", "job-2")))
        assertEquals(listOf("job-1", "job-2"), WhaleConversationExperience.cancelTargets("  ", listOf("job-1", "job-2")))
    }

    @Test
    fun chipsStayOffPlainAnswers() {
        assertTrue(WhaleConversationExperience.chipsOnDemand(emptyList(), "已经帮你把桌宠尺寸调到 160dp 了。", false).isEmpty())
        val choice = WhaleConversationExperience.chipsOnDemand(emptyList(), "你还没说今晚吃还是改明天？", false)
        assertEquals(listOf("今晚吃", "改明天", "先不急"), choice)
        assertTrue(WhaleConversationExperience.chipsOnDemand(listOf("继续"), "随便", true).isEmpty())
        val generic = WhaleNativeAgentEngine.inferFallbackSuggestions("告诉我你的想法？")
        assertEquals(listOf("好的，按你建议做", "再详细说说", "先这样"), generic)
        assertTrue(WhaleConversationExperience.chipsOnDemand(emptyList(), "告诉我你的想法？", false).isEmpty())
    }

    @Test
    fun slowToolsHandOffAt25SecondsAndRecoveryDoesNotWaitForChat() {
        assertEquals(25_000L, WhaleConversationExperience.SLOW_TOOL_HANDOFF_MS)
        assertTrue(WhaleConversationExperience.shouldHandoffSlowTool("whale_web_fetch", false))
        assertTrue(WhaleConversationExperience.shouldHandoffSlowTool("whale_code_run", false))
        assertFalse(WhaleConversationExperience.shouldHandoffSlowTool("whale_mcp_call", true))
        assertFalse(WhaleConversationExperience.shouldHandoffSlowTool("whale_clipboard", false))
        assertTrue(WhaleConversationExperience.shouldResumeWithoutUserMessage(30_000L, live = false))
        assertFalse(WhaleConversationExperience.shouldResumeWithoutUserMessage(30_000L, live = true))
        assertFalse(WhaleConversationExperience.shouldResumeWithoutUserMessage(WhaleConversationExperience.RECOVERY_MAX_AGE_MS + 1, live = false))
    }

    @Test
    fun schedulesWeeklyAndCustomIntervalsAndMonitorConditions() {
        val now = 1_700_000_000_000L
        assertEquals(now + 7L * 24L * 60L * 60L * 1000L, WhaleConversationExperience.nextTriggerMs(now, "weekly", 0))
        assertEquals(now + 90L * 60_000L, WhaleConversationExperience.nextTriggerMs(now, "custom", 90))
        assertEquals("weekly", WhaleConversationExperience.normalizeCadence("weekly", false))
        assertEquals("daily", WhaleConversationExperience.normalizeCadence("", true))
        assertTrue(WhaleConversationExperience.monitorConditionMet("当前价格 88 元", "lt", "100"))
        assertFalse(WhaleConversationExperience.monitorConditionMet("当前价格 120 元", "lt", "100"))
        assertTrue(WhaleConversationExperience.monitorConditionMet("快递已签收", "contains", "签收"))
        assertTrue(WhaleConversationExperience.monitorTaskPrompt("盯着", "https://example.com", "lt", "100").contains("未触发"))
        assertTrue(WhaleConversationExperience.shouldSilenceMonitorRelay("监控：机票", "未触发"))
        assertFalse(WhaleConversationExperience.shouldSilenceMonitorRelay("监控：机票", "已触发：降到 80"))
    }

    @Test
    fun friendlyFailuresAndMemoryUndoIds() {
        val raw = WhaleConversationExperience.friendlyFailure("java.lang.IllegalStateException: boom\nat Engine.kt:1")
        assertFalse(raw.contains("Exception"))
        assertTrue(WhaleConversationExperience.friendlyFailure("请先配置 API Key").contains("模型与密钥"))
        assertEquals(
            "11111111-1111-1111-1111-111111111111",
            WhaleConversationExperience.memoryIdFromPayload("""{"id":"11111111-1111-1111-1111-111111111111"}"""),
        )
        assertEquals(null, WhaleConversationExperience.memoryIdFromPayload("""{"id":"nope"}"""))
    }

    @Test
    fun guidelinesAskForAShortAckAndHonestVerification() {
        val text = WhaleConversationExperience.communicationGuidelines()
        assertTrue(text.contains("≤20 字"))
        assertTrue(text.contains("未验证"))
        assertTrue(text.contains("不是每条都带"))
    }

    @Test
    fun memoryForgetSkipsTheCardAndDangerousApprovalsAreNotCached() {
        val forget = """{"id":"11111111-1111-1111-1111-111111111111"}"""
        val tier = WhaleConversationExperience.riskTier("whale_memory_delete", forget)
        assertFalse(WhaleConversationExperience.requiresApproval(tier, "whale_memory_delete", forget))
        assertTrue(WhaleConversationExperience.requiresApproval(WhaleConversationExperience.riskTier("whale_knowledge_delete", """{"id":"1"}"""), "whale_knowledge_delete", """{"id":"1"}"""))
        assertEquals(WhaleConversationExperience.ApprovalRetention.NEVER, WhaleConversationExperience.approvalRetention("whale_share_text", """{"text":"hi"}"""))
        assertEquals(WhaleConversationExperience.ApprovalRetention.NEVER, WhaleConversationExperience.approvalRetention("whale_phone_action", """{"target":"确认支付"}"""))
        assertEquals(WhaleConversationExperience.ApprovalRetention.TIMED, WhaleConversationExperience.approvalRetention("whale_py_install", """{"name":"requests"}"""))
        assertEquals("mf-11111111-5", WhaleConversationExperience.undoTokenFromPayload("""{"undoToken":"mf-11111111-5"}"""))
        assertEquals(null, WhaleConversationExperience.undoTokenFromPayload("""{"undoToken":"11111111-1111-1111-1111-111111111111"}"""))
    }
}
