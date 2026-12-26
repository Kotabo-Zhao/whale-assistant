package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PersonalTurnTest {
    private fun call(name: String) = JSONObject().put("function", JSONObject().put("name", name))

    @Test fun directActionAndClarificationUseTheSameModelCall() {
        assertFalse(PersonalTurn.needsPlanner(null))
        assertFalse(PersonalTurn.needsPlanner(JSONArray()))
        val calls = JSONArray().put(call("whale_reminder_set")).put(call("whale_secretary_add"))
        assertFalse(PersonalTurn.needsPlanner(calls))
        // Do not create a partial reminder before the whole request goes to the planner.
        assertTrue(PersonalTurn.needsPlanner(calls.put(call(PersonalTurn.PLAN))))
        assertTrue(PersonalTurn.needsPlanner(JSONArray().put(call("whale_call"))))
        assertTrue(PersonalTurn.needsPlanner(JSONArray().put(call("custom_unknown"))))
        assertFalse(PersonalTurn.accepts(PersonalTurn.PLAN))
        assertFalse(PersonalTurn.accepts("whale_phone_action"))
    }

    @Test fun aSuccessfulReadOrFailedWriteIsNotAnAlarm() {
        val query = WhaleNativeAgentEngine.StepRecord("whale_reminder_list", "查看提醒", true, 1)
        val failed = WhaleNativeAgentEngine.StepRecord("whale_reminder_set", "未设置", false, 1)
        val written = failed.copy(ok = true, detail = "reminders:id")
        listOf("好的，我帮你设置一个提醒，过四十分钟叫你一声。", "提醒已设置。", "I'll remind you in an hour.",
            "I've set a reminder.", "已为你设好提醒").forEach { text ->
            assertTrue(text, PersonalTurn.missingReceipt(text, listOf(query, failed)))
            assertFalse(text, PersonalTurn.missingReceipt(text, listOf(written)))
        }
        assertTrue(PersonalTurn.canRecheck(listOf(query)))
        assertFalse(PersonalTurn.canRecheck(listOf(query, failed)))
        assertFalse(PersonalTurn.canRecheck(listOf(written)))
        listOf("好的，我已把“取书”提醒往后挪了半小时，现在是早上9:30。", "已改到明早九点。", "I moved the reminder to 9:30.").forEach {
            assertTrue(it, PersonalTurn.missingReceipt(it, listOf(query)))
            assertFalse(it, PersonalTurn.missingReceipt(it, listOf(query, written)))
        }
        assertFalse(PersonalTurn.missingReceipt("提醒可以推迟，你想改到几点？", listOf(query)))
        assertTrue(PersonalTurn.missingReceipt("已添加到待办", listOf(written)))
        assertTrue(PersonalTurn.missingReceipt("已经存入资料库。", listOf(written)))
        listOf("还没设置提醒。", "几点提醒你？", "我可以帮你设置提醒吗？", "你是想让我提醒你吗？", "请告诉我具体时间。", "我来帮你设置提醒。你想什么时候换水？",
            "When should I set a reminder?", "I can set a reminder for you.").forEach {
            assertFalse(it, PersonalTurn.missingReceipt(it, emptyList()))
        }
    }

    @Test fun retryAddsNoFakeClaimToPersistentHistory() {
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "别让我忘了带书"))
        val before = history.toString()
        val request = PersonalTurn.recheck(history)
        assertEquals(before, history.toString())
        assertEquals(2, request.length())
        assertFalse(request.toString().contains("已设提醒"))
        assertTrue(request.getJSONObject(1).getString("content").contains("缺信息"))
    }

    @Test fun holdShortPromisesButStreamLongAnswersOnce() {
        val output = mutableListOf<String>()
        val pending = PersonalTurn.Preview()
        pending.push("好的，我会", output::add)
        pending.push("提醒你关窗。" + "。".repeat(90), output::add)
        assertTrue(output.isEmpty())
        val streamed = PersonalTurn.Preview()
        val intro = "有个办法。".repeat(17)
        streamed.push(intro, output::add)
        assertEquals(listOf(intro), output)
        streamed.push("先准备一本笔记本。", output::add)
        streamed.flush(output::add)
        assertEquals(listOf(intro, "先准备一本笔记本。"), output)
        val short = PersonalTurn.Preview()
        short.push("几点提醒你？", output::add)
        short.flush(output::add)
        assertEquals("几点提醒你？", output.last())
    }
}
