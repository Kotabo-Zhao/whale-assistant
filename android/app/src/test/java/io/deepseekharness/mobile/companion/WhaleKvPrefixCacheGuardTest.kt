package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class WhaleKvPrefixCacheGuardTest {

    @Test
    fun sessionPrefixStaysFrozenAcrossTurnsAndResetsOnClear() {
        val sid = "test-kv-session-1"
        WhaleKvPrefixCacheGuard.clearSession(sid)

        var counter = 0
        val p1 = WhaleKvPrefixCacheGuard.getOrFreezeSessionPrefix(sid) {
            counter++
            "[主人档案] 芯片设计\n[记忆目录] 工作(5)"
        }
        val p2 = WhaleKvPrefixCacheGuard.getOrFreezeSessionPrefix(sid) {
            counter++
            "[主人档案] 变化后的内容"
        }

        assertEquals(1, counter)
        assertEquals(p1, p2)

        WhaleKvPrefixCacheGuard.clearSession(sid)
        val p3 = WhaleKvPrefixCacheGuard.getOrFreezeSessionPrefix(sid) {
            counter++
            "[主人档案] 新会话内容"
        }
        assertEquals(2, counter)
        assertEquals("[主人档案] 新会话内容", p3)
    }

    @Test
    fun crossTurnUserPayloadReplaysByteIdenticallyEvenOnRepeatedUserText() {
        val sid = "test-kv-session-2"
        WhaleKvPrefixCacheGuard.clearSession(sid)

        val payloadTurn0 = "[时间] 2026-11-29 周日 10时\n\n用户消息：继续"
        val payloadTurn2 = "[时间] 2026-11-29 周日 11时\n\n用户消息：继续"

        WhaleKvPrefixCacheGuard.recordSentUserPayload(sid, 0, "继续", payloadTurn0)
        WhaleKvPrefixCacheGuard.recordSentUserPayload(sid, 2, "继续", payloadTurn2)

        assertEquals(payloadTurn0, WhaleKvPrefixCacheGuard.resolveHistoryUserContent(sid, 0, "继续"))
        assertEquals(payloadTurn2, WhaleKvPrefixCacheGuard.resolveHistoryUserContent(sid, 2, "继续"))
        assertEquals("未记录消息", WhaleKvPrefixCacheGuard.resolveHistoryUserContent(sid, 1, "未记录消息"))
    }

    @Test
    fun unchangedDeltaIsSkippedToShrinkUncachedTail() {
        val sid = "test-kv-session-3"
        WhaleKvPrefixCacheGuard.clearSession(sid)

        assertEquals("[时间] 2026-11-29 10时", WhaleKvPrefixCacheGuard.filterUnchangedDelta(sid, "time", "[时间] 2026-11-29 10时"))
        // 同一小时内第二轮不再重复注入时间尾巴
        assertEquals("", WhaleKvPrefixCacheGuard.filterUnchangedDelta(sid, "time", "[时间] 2026-11-29 10时"))
        // 跨小时后重新注入新时间
        assertEquals("[时间] 2026-11-29 11时", WhaleKvPrefixCacheGuard.filterUnchangedDelta(sid, "time", "[时间] 2026-11-29 11时"))
    }
}
