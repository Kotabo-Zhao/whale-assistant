package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A read model, not a second task store. No model calls, acknowledgements or notification writes. */
internal object PersonalOverview {
    /** A task's own note can be displayed without loading the source document or event. */
    fun taskNote(item: UnderstandingQueue.Item): String? = item.secretary?.let { body ->
        runCatching { JSONObject(body).opt("note") as? String }.getOrNull()
            ?.trim()?.take(400)?.takeIf { it.isNotEmpty() && it != item.title }
    }

    private val sessionPattern = Regex("[A-Za-z0-9_.-]{1,200}")

    fun read(context: Context, request: JSONObject): JSONObject {
        val result = JSONObject()
        val issues = JSONArray()
        fun readPart(name: String, block: () -> JSONArray) {
            try {
                result.put(name, block())
            } catch (_: Exception) {
                issues.put(name)
            }
        }
        readPart("reminders") { reminders(CompanionReminder(context).list(), false) }
        readPart("routines") { reminders(CompanionRecurringReminder(context).list(), true) }
        readPart("tasks") {
            UnifiedUnderstandingStore.open(context).use { data ->
                val requested = request.optString("taskId")
                val page = if (requested.isEmpty()) data.queue.listActionableItems(101) else {
                    listOfNotNull(data.queue.item(requested)?.takeIf { it.state in setOf("open", "candidate") })
                }
                result.put("moreTasks", page.size > 100)
                JSONArray().also { array ->
                    page.take(100).forEach {
                        array.put(JSONObject().put("id", it.id).put("title", it.title.take(240))
                            .put("note", taskNote(it))
                            .put("state", it.state).put("at", if (it.reminderStatus == 1) it.reminderAtMs ?: 0L else 0L)
                            .put("revision", CompanionTaskModel.revision(it)))
                    }
                }
            }
        }
        readPart("errands") {
            val ids = request.optJSONArray("sessions") ?: JSONArray()
            val sessions = (0 until minOf(24, ids.length())).mapNotNull {
                (ids.opt(it) as? String)?.takeIf(sessionPattern::matches)
            }.distinct()
            errands(EntrustTimeline.desk(context, JSONArray(sessions)).getJSONArray("items"))
        }
        readPart("updates") {
            val rows = WorkerReportInbox(context).briefings().asReversed()
                .filter { it.optString("kind") == "coordination" }.take(6)
            JSONArray(rows.map {
                JSONObject().put("id", it.optString("id")).put("title", it.optString("text").take(240))
                    .put("session", it.optString("owner")).put("at", it.optLong("at"))
            })
        }
        val preferences = CompanionStore(context)
        return result.put("issues", issues).put("notifications", CompanionReminderHealth.read(context).name)
            .put("quietStart", preferences.quietHoursStart).put("quietEnd", preferences.quietHoursEnd)
    }

    /** Keep the original review snapshot for optimistic concurrency. Never expose task internals. */
    internal fun reminders(source: JSONArray, recurring: Boolean) = JSONArray().apply {
        for (index in 0 until source.length()) {
            val row = source.getJSONObject(index)
            if (row.optBoolean("entrust") || row.optBoolean("linkedItem") || row.optString("state") == "cancelled") continue
            put(JSONObject().put("id", row.getString("id")).put("title", row.getString("text"))
                .put("at", row.optLong(if (recurring) "nextAt" else "at"))
                .put("state", row.optString("state")).put("weekday", row.optInt("weekday"))
                .put("hour", row.optInt("hour")).put("minute", row.optInt("minute"))
                .put("review", row.toString()))
        }
    }

    internal fun errands(source: JSONArray) = JSONArray().apply {
        for (index in 0 until source.length()) {
            val row = source.getJSONObject(index)
            if (row.optString("state") != "open") continue
            val work = row.optJSONObject("work")
            val link = row.optJSONObject("link")
            val execution = row.optJSONObject("execution")
            val state = when {
                work?.optString("state") == "approval" || execution?.optString("state") == "approval" -> "approval"
                work?.optString("state") == "uncertain" -> "uncertain"
                link?.optBoolean("unread") == true && !link.optString("question").isNullOrBlank() -> "question"
                row.optBoolean("conflict") -> "conflict"
                work?.optBoolean("unread") == true || link?.optBoolean("unread") == true -> "result"
                !row.optString("waitingFor").isNullOrBlank() -> "waiting"
                execution?.optString("state") == "paused" || work?.optString("state") == "paused" -> "paused"
                work?.optString("state") == "failed" -> "failed"
                work?.optString("state") == "ready" -> "ready"
                execution?.optString("state") == "running" || work?.optString("state") == "pending" -> "running"
                else -> "open"
            }
            put(JSONObject().put("id", row.getString("id")).put("session", row.getString("session"))
                .put("title", row.getString("title").take(180)).put("state", state)
                .put("at", row.optLong("due")).put("rank", row.optInt("rank", Int.MAX_VALUE))
                .put("hint", when (state) {
                    "question" -> link?.optString("question")
                    "waiting" -> row.optString("waitingFor")
                    else -> row.optString("place")
                }?.take(110).orEmpty()))
        }
    }
}
