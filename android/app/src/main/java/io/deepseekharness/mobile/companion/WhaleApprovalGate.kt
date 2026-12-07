package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 高危工具的待确认草稿。进程内缓存，并写入 SharedPreferences，进程被杀后仍能批准。 */
internal object WhaleApprovalGate {
    private const val PREFS = "whale_tool_approvals_v1"
    private const val KEY_PENDING = "pending"
    private const val KEY_APPROVED = "approved"

    data class Pending(
        val id: String,
        val sessionId: String,
        val tool: String,
        val argsJson: String,
        val summary: String,
        val createdAtMs: Long,
    )

    private val pending = ConcurrentHashMap<String, Pending>()
    private val approvedFingerprints = ConcurrentHashMap.newKeySet<String>()

    fun fingerprint(sessionId: String, tool: String, argsJson: String): String =
        "$sessionId|$tool|${argsJson.trim()}"

    fun isApproved(context: Context, sessionId: String, tool: String, argsJson: String): Boolean {
        load(context)
        return fingerprint(sessionId, tool, argsJson) in approvedFingerprints
    }

    fun park(context: Context, sessionId: String, tool: String, argsJson: String, summary: String): String {
        load(context)
        val id = "ap-${UUID.randomUUID().toString().take(8)}"
        pending[id] = Pending(id, sessionId, tool, argsJson, summary, System.currentTimeMillis())
        save(context)
        return id
    }

    fun take(context: Context, id: String): Pending? {
        load(context)
        val row = pending.remove(id.trim()) ?: return null
        save(context)
        return row
    }

    fun markApproved(context: Context, row: Pending) {
        load(context)
        approvedFingerprints.add(fingerprint(row.sessionId, row.tool, row.argsJson))
        save(context)
    }

    fun list(context: Context, sessionId: String): JSONArray {
        load(context)
        val arr = JSONArray()
        pending.values.filter { it.sessionId == sessionId }.sortedBy { it.createdAtMs }.forEach { row ->
            arr.put(
                JSONObject()
                    .put("id", row.id)
                    .put("tool", row.tool)
                    .put("summary", row.summary)
                    .put("argsJson", row.argsJson)
                    .put("createdAtMs", row.createdAtMs),
            )
        }
        return arr
    }

    private fun load(context: Context) {
        if (pending.isNotEmpty() || approvedFingerprints.isNotEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PENDING, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty()) continue
            pending[id] = Pending(
                id = id,
                sessionId = o.optString("sessionId"),
                tool = o.optString("tool"),
                argsJson = o.optString("argsJson"),
                summary = o.optString("summary"),
                createdAtMs = o.optLong("createdAtMs"),
            )
        }
        val approved = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty()
        approvedFingerprints.addAll(approved)
    }

    private fun save(context: Context) {
        val arr = JSONArray()
        pending.values.forEach { row ->
            arr.put(
                JSONObject()
                    .put("id", row.id)
                    .put("sessionId", row.sessionId)
                    .put("tool", row.tool)
                    .put("argsJson", row.argsJson)
                    .put("summary", row.summary)
                    .put("createdAtMs", row.createdAtMs),
            )
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING, arr.toString())
            .putStringSet(KEY_APPROVED, approvedFingerprints.toSet())
            .apply()
    }
}
