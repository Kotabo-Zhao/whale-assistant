package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleCrossModuleIntegrityTest {

    @Test
    fun kvPrefixGuardInvalidatesFrozenPrefixOnStructuralMutationWithoutLosingHistoryReplay() {
        val sid = "whale-main"
        WhaleKvPrefixCacheGuard.clearSession(sid)

        val v1 = WhaleKvPrefixCacheGuard.getOrFreezeSessionPrefix(sid) { "[主人档案] v1" }
        WhaleKvPrefixCacheGuard.recordSentUserPayload(sid, 0, "你好", "[时间] 10时\n\n用户消息：你好")

        // 结构性变更（如清记忆、新造工具、加 MCP）仅失效会话前缀，下一轮自动重新加载最新状态
        WhaleKvPrefixCacheGuard.invalidateAllSessionPrefixes()
        val v2 = WhaleKvPrefixCacheGuard.getOrFreezeSessionPrefix(sid) { "[主人档案] v2" }

        assertNotEquals(v1, v2)
        assertEquals("[主人档案] v2", v2)
        // 历史用户消息回放映射不受影响
        assertEquals("[时间] 10时\n\n用户消息：你好", WhaleKvPrefixCacheGuard.resolveHistoryUserContent(sid, 0, "你好"))
    }

    @Test
    fun proactiveEngineUnansweredBackoffBlocksLowValueNudgeButAllowsUrgent() {
        // 模拟送达 2 次未回应后，普通提示 (eventValue=55) 被门控拦截
        val allowLow = WhaleProactiveEngine.shouldIntervene(
            eventValue = 55,
            isUserBusy = false,
            minutesSinceLastPrompt = 120L,
            dismissedStreak = 0,
            isQuietHours = false,
            unansweredStreak = 2,
        )
        assertEquals(false, allowLow)

        // 紧急事项 (eventValue=92) 仍放行
        val allowUrgent = WhaleProactiveEngine.shouldIntervene(
            eventValue = 92,
            isUserBusy = false,
            minutesSinceLastPrompt = 120L,
            dismissedStreak = 0,
            isQuietHours = false,
            unansweredStreak = 2,
        )
        assertTrue(allowUrgent)
    }
}
