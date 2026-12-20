package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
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

    @Test fun toolsFreshFactsAndSideEffectsKeepTheirOriginalRoute() {
        assertTrue(EverydayConversation.candidate("把「周三下午三点开会」改写得亲切一点"))
        listOf("后天上午九点帮我安排志愿者培训", "上次的资料在哪里", "打开微信", "查一下现在天气", "remind me in 5 minutes").forEach {
            assertFalse(it, EverydayConversation.candidate(it))
        }
        assertEquals(ThinkingEffort.NONE, EverydayConversation.effort("你好",null))
        assertEquals(ThinkingEffort.LOW, EverydayConversation.effort("12 × 5",null))
        assertEquals(ThinkingEffort.HIGH, EverydayConversation.effort("你好", ThinkingEffort.HIGH))
    }

    @Test fun outputMustBeOnePlainAnswerWithoutAReceipt() {
        assertEquals("hello", EverydayConversation.answer("""{"answer":"hello"}"""))
        listOf("{}", """{"answer":"a"}{}""", """{"answer":"已发送消息"}""",
            """{"answer":"a","tool_calls":[]}""", """{"answer":5}""", """{"answer":"<tool_call>"}""")
            .forEach { assertNull(it, EverydayConversation.answer(it)) }
    }

    @Test fun preserveToolContinuationsAndWireHistoryBoundaries() {
        val prior = JSONArray().put(JSONObject().put("role","user").put("content","hi"))
        assertFalse(EverydayConversation.usableHistory(prior))
        val second = JSONObject().put("role","assistant").put("content","hello")
        prior.put(second)
        assertTrue(EverydayConversation.usableHistory(prior))
        val wire = EverydayConversation.wireHistory(prior)
        assertEquals("hello", second.getString("content"))
        assertEquals("hello", JSONObject(wire.getJSONObject(1).getString("content")).getString("answer"))
        second.put("reasoning_content","preserve this")
        assertFalse(EverydayConversation.usableHistory(prior))
        second.remove("reasoning_content")
        second.put("tool_calls",JSONArray())
        assertFalse(EverydayConversation.usableHistory(prior))
    }
}
