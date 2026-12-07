package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 高危工具的待确认草稿。进程内缓存，并写入 SharedPreferences，进程被杀后仍能批准。批准按范围过期，不再永久记住。 */
internal object WhaleApprovalGate {
    private const val PREFS = "whale_tool_approvals_v1"
    private const val KEY_PENDING = "pending"
    private const val KEY_APPROVED = "approved"
    private const val KEY_APPROVED_TIMED = "approved_timed"
    private const val KEY_MIGRATED = "approved_migrated_v2"

    data class Pending(
        val id: String,
        val sessionId: String,
        val tool: String,
        val argsJson: String,
        val summary: String,
        val createdAtMs: Long,
    )

    private val pending = ConcurrentHashMap<String, Pending>()
    private val approvedUntil = ConcurrentHashMap<String, Long>()
    private val loaded = AtomicBoolean(false)

    fun fingerprint(sessionId: String, tool: String, argsJson: String): String =
        "$sessionId|$tool|${argsJson.trim()}"

    fun isApproved(context: Context, sessionId: String, tool: String, argsJson: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        load(context)
        if (WhaleConversationExperience.approvalRetention(tool, argsJson) == WhaleConversationExperience.ApprovalRetention.NEVER) {
            return false
        }
        val fp = fingerprint(sessionId, tool, argsJson)
        val expires = approvedUntil[fp] ?: return false
        if (!ApprovalCache.isLive(expires, nowMs)) {
            approvedUntil.remove(fp)
            save(context)
            return false
        }
        return true
    }

    fun park(context: Context, sessionId: String, tool: String, argsJson: String, summary: String): String {
        load(context)
        val id = "ap-${UUID.randomUUID().toString().take(8)}"
        pending[id] = Pending(id, sessionId, tool, argsJson, summary, System.currentTimeMillis())
        save(context)
        QuietMetricsStore.bumpApprovals(context, shown = 1)
        return id
    }

    fun take(context: Context, id: String): Pending? {
        load(context)
        val row = pending.remove(id.trim()) ?: return null
        save(context)
        return row
    }

    fun markApproved(context: Context, row: Pending, nowMs: Long = System.currentTimeMillis()) {
        load(context)
        if (WhaleConversationExperience.approvalRetention(row.tool, row.argsJson) != WhaleConversationExperience.ApprovalRetention.TIMED) {
            return
        }
        approvedUntil[fingerprint(row.sessionId, row.tool, row.argsJson)] = nowMs + WhaleConversationExperience.APPROVAL_TTL_MS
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
        if (!loaded.compareAndSet(false, true)) return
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
        val timed = prefs.getString(KEY_APPROVED_TIMED, null)
        if (timed != null) {
            val stored = runCatching { JSONArray(timed) }.getOrElse { JSONArray() }
            for (i in 0 until stored.length()) {
                val o = stored.optJSONObject(i) ?: continue
                val fp = o.optString("fp").trim()
                if (fp.isNotEmpty()) approvedUntil[fp] = o.optLong("expiresAtMs", 0L)
            }
        } else if (!prefs.getBoolean(KEY_MIGRATED, false)) {
            val legacy = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty()
            ApprovalCache.migrateLegacy(legacy, System.currentTimeMillis()).forEach { entry ->
                approvedUntil[entry.fingerprint] = entry.expiresAtMs
            }
            prefs.edit().putBoolean(KEY_MIGRATED, true).apply()
            save(context)
        }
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
        val timed = JSONArray()
        approvedUntil.forEach { (fp, expires) ->
            timed.put(JSONObject().put("fp", fp).put("expiresAtMs", expires))
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING, arr.toString())
            .putString(KEY_APPROVED_TIMED, timed.toString())
            .putBoolean(KEY_MIGRATED, true)
            .apply()
    }
}
