package io.deepseekharness.mobile.companion

import org.json.JSONObject
import java.time.LocalDateTime

/** The chat gets the saved title and display fields, never the edit token or the full ledger row. */
internal data class AgendaReceipt(val key: String, val display: JSONObject) {
    companion object {
        private val uuid = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val localTime = Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d""")

        fun from(name: String, outcome: WhaleNativeToolRegistry.ToolOutcome): AgendaReceipt? {
            if (!outcome.ok || name != "whale_reminder_set" && name != "whale_secretary_add") return null
            return runCatching {
                val row = JSONObject(outcome.payload)
                val id = row.getString("id").takeIf(uuid::matches) ?: return null
                if (name == "whale_secretary_add") {
                    if (!row.optBoolean("saved")) return null
                    val item = row.getJSONObject("item")
                    if (item.getString("id") != id || item.getString("state") != "open") return null
                    val title = item.getString("title").trim().takeIf { it.length in 1..140 } ?: return null
                    return AgendaReceipt("tasks:$id", JSONObject().put("title", title))
                }
                val kind = row.getString("kind").takeIf { it == "reminders" || it == "routines" } ?: return null
                val title = row.getString("text").trim().takeIf { it.length in 1..200 } ?: return null
                val time = row.getString("localTime").takeIf(localTime::matches) ?: return null
                LocalDateTime.parse(time)
                val change = row.getString("change").takeIf { it in setOf("created", "updated", "unchanged") } ?: return null
                val repeat = row.getString("repeat")
                if (kind == "reminders" && repeat != "once") return null
                if (kind == "routines" && repeat != "daily" && repeat != "weekly") return null
                val display = JSONObject().put("title", title).put("localTime", time)
                    .put("change", change).put("repeat", repeat)
                    .put("checkNotifications", row.optString("notificationStatus") != "READY")
                if (repeat == "weekly") display.put("weekday", row.getInt("weekday").takeIf { it in 1..7 } ?: return null)
                AgendaReceipt("$kind:$id", display)
            }.getOrNull()
        }
    }
}
