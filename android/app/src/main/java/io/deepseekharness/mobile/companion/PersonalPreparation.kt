package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One useful lead on the start page. Runs on device, with no model, embeddings, notifications or writes. */
internal object PersonalPreparation {
    internal data class Item(val kind: String, val id: String, val title: String, val at: Long)

    fun read(context: Context, now: Long = System.currentTimeMillis()): JSONObject {
        val access = RecallAccess.read(context)
        if (!access.knowledge) return JSONObject()
        val items = mutableListOf<Item>()
        fun upcoming(rows: JSONArray, recurring: Boolean) {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if (!PersonalQuery.usable(row)) continue
                val at = row.optLong(if (recurring) "nextAt" else "at")
                if (at <= now || at - now > 48 * 60 * 60_000L) continue
                items.add(Item(if (recurring) "routines" else "reminders", row.getString("id"), row.getString("text"), at))
            }
        }
        upcoming(CompanionReminder(context).list(), false)
        upcoming(CompanionRecurringReminder(context).list(), true)
        if (access.memory) runCatching {
            UnifiedUnderstandingStore.open(context).use { data ->
                val rows = data.queue.secretary.list(activeOnly = true, limit = 8).getJSONArray("items")
                for (i in 0 until rows.length()) {
                    val task = rows.getJSONObject(i)
                    val at = task.optLong("reminderAtMs")
                    if (at > now && at - now > 48 * 60 * 60_000L) continue
                    items.add(Item("tasks", task.getString("id"), task.getString("title"), at))
                }
            }
        }
        val selected = items.filter { it.title.length in 3..120 && PersonalQuery.terms(it.title).isNotEmpty() }
            .sortedBy { if (it.at > 0) it.at else Long.MAX_VALUE }.take(10)
        if (selected.isEmpty()) return JSONObject()
        val query = selected.joinToString(" ") { it.title.take(32) }
        val response = UnifiedRecallEngine.recall(context, query, scope = "knowledge", limit = 12,
            timeoutMs = 420, allowSemantic = false)
        if (!CompanionStore(context).knowledgeModelAccess) return JSONObject()
        return pick(selected, response)
    }

    internal fun pick(items: List<Item>, response: JSONObject): JSONObject {
        for (item in items) {
            val terms = PersonalQuery.terms(item.title)
            if (terms.isEmpty()) continue
            val notes = PersonalContext.select(item.title, emptyList(), response).entries.filter { entry ->
                if (entry.ref.kind != "knowledge") return@filter false
                val hits = PersonalQuery.matched(terms, entry.label + " " + entry.text)
                // A short generic overlap is a poor reason to interrupt the home screen.
                hits.size >= 2 || hits.any { it.length >= 5 && entry.label.contains(it, ignoreCase = true) }
            }
            if (notes.isEmpty()) continue
            val label = notes.firstOrNull { it.label.isNotBlank() }?.label.orEmpty()
            return JSONObject().put("kind", item.kind).put("id", item.id)
                .put("title", item.title).put("at", item.at)
                .put("count", notes.size).put("label", label.take(42))
        }
        return JSONObject()
    }
}
