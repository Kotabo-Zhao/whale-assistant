package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgendaReceiptTest {
    private val id = "2926f102-6c18-4a63-bc9d-350acdaf85a8"
    private fun saved(name: String, row: JSONObject, ok: Boolean = true) =
        AgendaReceipt.from(name, WhaleNativeToolRegistry.ToolOutcome(name, "saved", ok, row.toString()))

    @Test fun aChatReceiptIsDerivedOnlyFromDisplayFieldsOfAnActualRow() {
        val row = JSONObject().put("id", id).put("text", "带伞").put("kind", "routines").put("localTime", "2027-01-01T08:00")
            .put("repeat", "weekly").put("weekday", 5).put("change", "updated").put("ref", "not for the chat")
            .put("notificationStatus", "CHANNEL_DISABLED")
        val item = saved("whale_reminder_set", row)!!
        assertEquals("routines:$id", item.key)
        assertEquals(5, item.display.getInt("weekday"))
        assertTrue(item.display.getBoolean("checkNotifications"))
        assertFalse(item.display.has("ref"))
        val json = WhaleNativeAgentEngine.StepRecord("whale_reminder_set", "done", true, 4, item.key, item).json()
        assertEquals(item.key, json.getString("detail"))
        assertEquals("带伞", json.getJSONObject("agenda").getString("title"))
        assertNull(saved("whale_reminder_set", row, false))
        assertNull(saved("whale_reminder_list", row))
        assertNull(saved("whale_secretary_add", row))
        assertNull(saved("whale_reminder_set", row.put("weekday", 0)))
        assertNull(saved("whale_reminder_set", JSONObject().put("status", "awaiting_approval")))
    }

    @Test fun toDoLinkUsesThePersistedIdentityAndNeverExportsPrivateNotes() {
        val item = JSONObject().put("id", id).put("state", "open").put("title", "试衣服").put("note", "private")
        val row = JSONObject().put("id", id).put("saved", true).put("item", item)
        val receipt = saved("whale_secretary_add", row)!!
        assertEquals("tasks:$id", receipt.key)
        assertEquals(1, receipt.display.length())
        assertEquals("试衣服", receipt.display.getString("title"))
        item.put("id", "other")
        assertNull(saved("whale_secretary_add", row))
    }

    @Test fun voiceAndHistoryUseThePhoneTimeButKeepTheOtherAnswer() {
        val row = JSONObject().put("id", id).put("text", "浇花").put("kind", "reminders").put("localTime", "2026-12-27T01:11")
            .put("repeat", "once").put("change", "created").put("notificationStatus", "READY")
        val item = saved("whale_reminder_set", row)!!
        val step = WhaleNativeAgentEngine.StepRecord("whale_reminder_set", "done", true, 4, item.key, item)
        val wrong = "手机电量100%，正在充电。\n已设置提醒：02:11 给薄荷浇水。"
        assertEquals(wrong, ReminderResponse.ground(wrong, emptyList(), false))
        assertEquals(wrong, ReminderResponse.ground(wrong, listOf(step.copy(ok = false)), false))
        val answer = "手机电量100%，正在充电。\n已设好 12月27日 01:11 的提醒。"
        assertEquals(answer, ReminderResponse.ground(wrong, listOf(step), false))
        assertEquals(answer, ReminderResponse.ground("手机电量100%，正在充电，我会提醒你给兰花喷水。", listOf(step), false))
        val en = ReminderResponse.ground("Battery 80%, I've set a reminder at 02:11.", listOf(step, step), true)
        assertEquals("Battery 80%.\nReminder set for 2026-12-27 01:11.", en)
        val other = "会议在明天 02:11 开始。\n记得带上资料。"
        assertEquals(other, ReminderResponse.ground(other, listOf(step), false))
        assertNull(saved("whale_reminder_set", row.put("localTime", "2026-02-30T25:60")))
    }

    @Test fun changedSeriesKeepsItsCycleAndDeliveryWarning() {
        val row = JSONObject().put("id", id).put("text", "运动").put("kind", "routines").put("localTime", "2027-01-01T08:00")
            .put("repeat", "weekly").put("weekday", 5).put("change", "updated").put("notificationStatus", "CHANNEL_DISABLED")
        val item = saved("whale_reminder_set", row)!!
        val step = WhaleNativeAgentEngine.StepRecord("whale_reminder_set", "done", true, 4, item.key, item)
        val result = ReminderResponse.ground("我把时间改到了早上 08:10。", listOf(step), false)
        assertTrue(result.contains("每周五 08:00"))
        assertFalse(result.contains("08:10"))
        assertTrue(result.contains("通知设置"))
    }
}
