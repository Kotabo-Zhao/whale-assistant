package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId

class PersonalTasksTest {
    private val revision = "a".repeat(64)
    private fun task(title: String = "青芜出差资料交接", id: String = "handoff") = JSONObject().put("id", id)
        .put("title", title).put("state", "open").put("revision", revision)
        .put("note", "周三九点到图书馆南门。").put("nextAction", "带上样品")
        .put("sourceSession", "secretSession").put("lastOperationId", "secretOperation")

    @Test fun useMatchingOpenWorkWithoutConfusingAProjectWithAPreference() {
        val handoff = task()
        val claims = task("青芜出差报销材料", "claims").put("note", "带好发票。")
        val rows = listOf(task().put("state", "done"), claims, handoff, task().put("state", "cancelled"))
        val exact = "帮我准备「青芜出差资料交接」。结合已有资料整理要点。"
        val selected = PersonalTasks.select(exact, rows)
        assertEquals("handoff", selected.single().ref.id)
        val fragment = PersonalContext.select(exact, emptyList(), JSONObject(), selected).evidence()
        assertTrue(fragment.contains("未完成的待办"))
        assertTrue(fragment.contains("图书馆南门") && fragment.contains("带上样品"))
        assertFalse(fragment.contains("发票") || fragment.contains("secret"))
        assertEquals("claims", PersonalTasks.select("青芜出差报销要带什么", rows).single().ref.id)
        assertEquals(2, PersonalTasks.select("去青芜出差有什么事？", rows).size)
        assertTrue(PersonalTasks.select("我出差一般优先坐什么，座位选哪种？", rows).isEmpty())
        assertTrue(PersonalTasks.select("帮我写周报。这周归档了二十份资料，正在准备青芜出差。", rows).isEmpty())
        assertTrue(PersonalTasks.select("帮我看看待办事项和材料", rows).isEmpty())
    }

    @Test fun addingAnUnrelatedTravelNoteDoesNotDiluteAStrongFact() {
        val pref = JSONObject().put("id", "m").put("revision", revision).put("status", "confirmed")
            .put("text", "我出差优先坐高铁，靠过道座位。")
        val report = JSONObject().put("id", "k").put("revision", revision)
            .put("title", "青芜出差").put("snippet", "报销前保留发票。")
        val data = JSONObject().put("knowledge", JSONArray().put(report)).put("memories", JSONArray().put(pref))
        val answer = PersonalContext.select("我现在出差优先坐什么、选哪种座位？", emptyList(), data)
        assertEquals(listOf("memory"), answer.sources.map { it.kind })
        val specific = PersonalContext.select("去青芜出差怎么安排？帮我理一理。", emptyList(), data)
        assertEquals(listOf("memory", "knowledge"), specific.sources.map { it.kind })
        assertTrue(PersonalContext.select("出差报销需要什么", emptyList(), data).evidence().contains("发票"))
    }

    @Test fun onlyCurrentTaskVersionsHaveVisibleDetails() {
        val row = task().put("dueAtMs", 1782864000000L).put("reminderStatus", "elapsed").put("reminderAtMs", 1)
        val ref = SourceRef.from("tasks", row)!!
        val preview = PersonalSources.describe(ref, row)
        assertEquals("current", preview.getString("state"))
        assertFalse(preview.toString().contains("secret"))
        assertFalse(preview.getString("text").contains("提醒"))
        assertTrue(PersonalTasks.details(row, ZoneId.of("UTC")).contains("截止 2026-07-01 00:00"))
        val changed = PersonalSources.describe(ref, row.put("revision", "b".repeat(64)))
        assertEquals("changed", changed.getString("state"))
        assertFalse(changed.has("text"))
        assertEquals("unavailable", PersonalSources.describe(ref, row.put("state", "done")).getString("state"))
        assertEquals("unavailable", PersonalSources.describe(ref, task().put("id", "other")).getString("state"))
    }

    @Test fun lookupResultsAreCompactAndHaveLiveRefs() {
        val packet = PersonalContext.select("安排", emptyList(), JSONObject())
        val raw = JSONObject().put("items", JSONArray().put(task()).put(task("不展示", "c").put("state", "done")))
            .put("nextOffset", 20)
        val result = packet.toolResult("whale_secretary_list", raw.toString())
        assertTrue(result.contains("图书馆南门") && result.contains("带上样品"))
        assertFalse(result.contains("secret") || result.contains("handoff") || result.contains("不展示") || result.contains("revision"))
        assertTrue(JSONObject(result).getBoolean("more"))
        assertEquals(SourceRef("tasks", "handoff", revision), packet.sources.single())
    }

    @Test fun successfulWritesDoNotRepeatInternalIdentifiersInTheProviderPayload() {
        val task = task()
        val raw = JSONObject().put("saved", true).put("id", "handoff").put("item", task).toString()
        val context = PersonalContext.select("记到待办", emptyList(), JSONObject())
        val saved = context.toolResult("whale_secretary_add", raw)
        assertTrue(JSONObject(saved).getBoolean("saved"))
        assertTrue(saved.contains("周三九点"))
        assertFalse(saved.contains("handoff") || saved.contains("secret"))
        assertEquals("{}", context.toolResult("whale_secretary_add", raw.replace("true", "false")))
        val alarm = context.toolResult("whale_reminder_set", """{"id":"private","ref":"digest","localTime":"2027-02-01T10:00"}""")
        assertEquals("2027-02-01T10:00", JSONObject(alarm).getString("localTime"))
        assertFalse(alarm.contains("digest") || alarm.contains("private"))
    }
}
