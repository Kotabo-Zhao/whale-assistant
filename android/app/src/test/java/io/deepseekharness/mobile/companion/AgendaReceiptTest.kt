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
}
