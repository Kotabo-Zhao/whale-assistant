package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Cross-reference user-created open to-dos. The worker queue, inferred tasks and closed items
 * are not additional evidence for the conversation. */
internal object PersonalTasks {
    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
    private val explicitlyRequested = Regex("""待办|交接|跟进|清单|没做|还差|下一步|\b(?:to[- ]?dos?|tasks?|checklist|next steps?)\b""", RegexOption.IGNORE_CASE)
    private val generic = setOf("待办", "清单", "跟进", "任务", "说明", "事项", "内容", "相关", "材料", "需要",
        "工作", "一份", "问题", "确认", "以下", "落实", "task", "tasks", "list", "about", "todo", "notes", "checklist")

    fun load(context: Context, session: String, query: String): List<PersonalContext.Entry> {
        val hints = PersonalQuery.terms(query) - generic
        if (hints.isEmpty() || !RecallAccess.read(context, session).memory) return emptyList()
        val candidates = UnifiedUnderstandingStore.open(context).use { it.queue.secretary.contextCandidates(hints) }
        return select(query, candidates)
    }

    fun select(query: String, candidates: List<JSONObject>): List<PersonalContext.Entry> {
        val hints = PersonalQuery.terms(query) - generic
        val focus = PersonalQuery.focus(query)
        val explicit = explicitlyRequested.containsMatchIn(query)
        val ranked = candidates.mapNotNull { row ->
            val title = row.optString("title").trim()
            val ref = SourceRef.from("tasks", row) ?: return@mapNotNull null
            if (!usable(row)) return@mapNotNull null
            val hits = PersonalQuery.matched(hints, title)
            val exact = title.length >= 3 && query.contains(title, ignoreCase = true)
            if (hits.isEmpty() || !exact && hits.size < 2 && !explicit && hits.none { it.length >= 5 }) return@mapNotNull null
            if (!exact && focus.isNotEmpty() && hits.none { it in focus } && !explicit) return@mapNotNull null
            val score = (if (exact) 100 else 0) + hits.sumOf { it.length } + hits.count { it in focus }
            score to PersonalContext.Entry(ref, title.take(100), details(row).ifEmpty { "未完成" }.take(260))
        }.sortedByDescending { it.first }
        val best = ranked.firstOrNull()?.first ?: return emptyList()
        return ranked.filter { it.first >= best - 1 }.distinctBy { it.second.ref.id }.take(2).map { it.second }
    }

    fun usable(row: JSONObject) = row.optString("state") == "open" && row.optString("title").isNotBlank()

    fun details(row: JSONObject, zone: ZoneId = ZoneId.systemDefault()): String {
        val parts = mutableListOf<String>()
        for ((field, label) in listOf("note" to "", "nextAction" to "下一步", "waitingFor" to "等待")) {
            val value = (row.opt(field) as? String)?.trim().orEmpty()
            if (value.isNotEmpty()) parts.add(if (label.isEmpty()) value else "$label $value")
        }
        for ((field, label) in listOf("dueAtMs" to "截止", "reminderAtMs" to "提醒")) {
            if (field == "reminderAtMs" && row.optString("reminderStatus") != "scheduled") continue
            val at = row.optLong(field)
            if (at > 0) parts.add(label + " " + format.format(Instant.ofEpochMilli(at).atZone(zone)))
        }
        return parts.joinToString("\n")
    }

    fun saved(output: String): String = runCatching {
        val receipt = JSONObject(output)
        val row = receipt.getJSONObject("item")
        if (!receipt.optBoolean("saved") || !usable(row) || row.getString("id") != receipt.getString("id")) return "{}"
        JSONObject().put("saved", true).put("title", row.getString("title")).put("details", details(row))
            .put("notificationScheduled", receipt.optBoolean("notificationScheduled")).toString()
    }.getOrDefault("{}")

    /** No sourceSession, revisions, ids or operations are needed in the personal model's reading list. */
    fun toolResult(output: String, add: (SourceRef) -> Unit): String {
        val data = runCatching { JSONObject(output) }.getOrNull() ?: return "{}"
        val rows = data.optJSONArray("items") ?: return "{}"
        val items = JSONArray()
        for (i in 0 until minOf(rows.length(), 20)) {
            val task = rows.optJSONObject(i) ?: continue
            if (!usable(task)) continue
            val ref = SourceRef.from("tasks", task) ?: continue
            val item = JSONObject().put("title", task.getString("title")).put("state", "open")
            val details = details(task)
            if (details.isNotEmpty()) item.put("details", details)
            items.put(item)
            add(ref)
        }
        return JSONObject().put("items", items).apply {
            if (!data.isNull("nextOffset")) put("more", true)
        }.toString()
    }
}
