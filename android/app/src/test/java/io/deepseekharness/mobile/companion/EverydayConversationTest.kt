package io.deepseekharness.mobile.companion

import org.junit.Assert.*
import org.junit.Test

class EverydayConversationTest {
    @Test fun onlyUnambiguousReadOnlyRequestsCanSkipTheModel() {
        assertEquals("battery", EverydayConversation.reading("现在手机电量还剩多少？"))
        assertEquals("volume", EverydayConversation.reading("媒体音量多少"))
        listOf("电量低了提醒我", "把媒体音量调到 35%", "写一首关于电量的诗", "音量\n多少").forEach {
            assertNull(EverydayConversation.reading(it))
        }
    }

    @Test fun toolsAndQuestionsOutsideTheTwoLocalReadingsReachTheModel() {
        listOf("后天上午九点帮我安排志愿者培训", "上次的资料在哪里", "打开微信", "查一下现在天气", "remind me in 5 minutes",
            "把「周三下午三点开会」改写得亲切一点", "你好", "电量多少，半小时后叫我充电").forEach {
            assertNull(it, EverydayConversation.reading(it))
        }
    }

    @Test fun explicitThinkingEffortTakesPrecedenceOverTheAutomaticChoice() {
        assertEquals(ThinkingEffort.NONE, EverydayConversation.effort("你好",null))
        assertEquals(ThinkingEffort.LOW, EverydayConversation.effort("12 × 5",null))
        assertEquals(ThinkingEffort.HIGH, EverydayConversation.effort("你好", ThinkingEffort.HIGH))
    }
}
