package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Shared status and controls for the chat indicator, task list and task detail. */
internal object WorkerDesk {
    private val active = setOf("queued", "running", "verifying")
    private val guestActive = setOf("queued", "starting", "running", "waiting", "blocked")

    private fun card(row: JSONObject, live: Boolean): JSONObject {
        val state = row.optString("state", row.optString("status"))
        val native = live || row.has("nativeRunId")
        val guest = !native && !row.optBoolean("missingLedger") && row.has("writeSeq") &&
            !row.optBoolean("recoveryRequired") && state in guestActive
        val attention = state in active && (row.optString("attention").isNotBlank() ||
            row.optString("stage") == "person/answer")
        if (!live && native) row.put("runId", row.optString("nativeRunId"))
        val status = when {
            !live && native && state in active -> "interrupted"
            attention -> "attention"
            else -> state
        }
        return row.put("status", status)
            .put("canStop", (live && state in active) || guest)
            .put("canReply", (live && state in setOf("queued", "running")) || guest)
    }

    fun list(context: Context): JSONObject {
        val base = WorkerDashboardStore(context).list(cardsOnly = true)
        val byId = LinkedHashMap<String, JSONObject>()
        fun collect(rows: JSONArray, live: Boolean) {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.optString("id").trim()
                if (id.isBlank()) continue
                // No prompt, internal handoff text or progress history in the polling response.
                row.remove("health")
                byId[id] = card(row, live)
            }
        }
        collect(base.getJSONArray("items"), false)
        collect(WhaleNativeWorkerPool.snapshot(), true)
        val submissions = base.getJSONArray("submissions")
        for (i in 0 until submissions.length()) {
            val pending = submissions.getJSONObject(i)
            val id = pending.optString("commandId")
            if (id.isBlank() || byId.containsKey(id)) continue
            val title = pending.optString("title").ifBlank { pending.optString("task").take(80) }
            byId[id] = JSONObject().put("id", id).put("title", title)
                .put("state", "queued").put("status", "queued").put("pending", true)
                .put("createdAt", pending.optLong("createdAt"))
        }
        val merged = JSONArray()
        byId.values.forEach { merged.put(it) }
        return base.put("items", merged).put("workers", merged)
    }

    fun detail(context: Context, id: String, offset: Int): JSONObject {
        require(id.isNotBlank() && offset >= 0)
        val live = WhaleNativeWorkerPool.detail(id)
        val row = card(live ?: WorkerDashboardStore(context).detail(id, offset), live != null)
        if (row.optString("state") == "paused" && row.optString("runId").isNotBlank()) {
            row.put("canResume", WhaleLongTaskStore.read(context, id)?.state == "paused")
        }
        if (live == null && row.has("nativeRunId")) row.put("output", row.optString("summary"))
        return row
    }

    fun control(context: Context, request: JSONObject): JSONObject {
        val id = request.getString("id").trim()
        require(id.isNotBlank())
        if (!request.has("runId")) {
            return WorkerDashboardStore(context).command(request).put("queued", true)
        }
        val runId = request.getString("runId")
        require(runId.isNotBlank())
        val action = request.getString("action")
        val message = request.optString("task").trim()
        if (action != "cancel") require(message.length in 1..600)
        val accepted = when (action) {
            "cancel" -> stop(context, id, runId)
            "add" -> {
                val (delivered, inputId) = WhaleNativeWorkerPool.deliverFollowup(id, message, runId)
                if (delivered) WhaleLongTaskStore.appendDeliveredInput(context, id, inputId, message)
                delivered
            }
            "resume" -> WorkerRuntimeWake.resumePaused(context, id, runId, message)
            else -> false
        }
        return JSONObject().put("ok", accepted).put("id", id)
    }

    /** Exact live task only. Deleting a saved task is a different command. */
    fun stop(context: Context, id: String, expectedRun: String? = null): Boolean {
        if (id.isBlank() || !WhaleNativeWorkerPool.cancel(id, expectedRun)) return false
        try {
            val stopped = WhaleNativeWorkerPool.detail(id)
            if (stopped != null && stopped.optString("state") == "cancelled") {
                WorkerDashboardStore(context).recordStop(stopped)
            }
        } finally {
            WorkerRuntimeWake.reapSettledWorker(context.applicationContext, id, "cancelled")
        }
        return true
    }

    fun stopAll(context: Context): Int = WhaleNativeWorkerPool.runningJobs().count { (id, runId) ->
        stop(context, id, runId)
    }
}
