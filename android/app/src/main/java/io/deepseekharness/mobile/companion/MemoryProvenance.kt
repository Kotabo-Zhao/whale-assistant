package io.deepseekharness.mobile.companion

import org.json.JSONObject

/**
 * 记忆从哪来、能不能拿去对外做事。展示字段只挂在返回给界面的副本上，
 * 不写回存储，这样删除时的 _review 快照仍然对得上原文。
 */
internal object MemoryProvenance {
    data class View(
        val origin: String,
        val confidence: String,
        val evidence: String,
        val why: String,
        val expiresAt: Long,
        val isExpired: Boolean,
        val allowsExternalAction: Boolean,
    )

    fun explain(row: JSONObject, nowMs: Long): View {
        val source = row.optString("source")
        val origin = when (source) {
            "user_edit", "user_notification", "assistant_tool", "user_understanding" -> "user_said"
            "auto_understanding", "shared_understanding" -> "inferred"
            "auto_notification", "auto_usage", "auto_notification_group" -> "captured"
            else -> "inferred"
        }
        val confirmedAt = row.optLong("confirmedAt", 0L)
        val pending = row.optString("status") == "pending"
        val confidence = if (pending || (origin == "inferred" && confirmedAt <= 0L)) "unverified" else "confirmed"
        val evidence = row.optString("evidenceSource").ifBlank { row.optString("sourceRecordId") }
        val why = when (origin) {
            "user_said" -> "因为你说过或改过这条"
            "captured" -> "自动收藏或通知整理时留下的"
            else -> "这是从对话或资料里推断的，还没当事实用"
        }
        val expiresAt = when {
            row.has("expiresAt") && !row.isNull("expiresAt") -> row.optLong("expiresAt")
            row.has("validUntil") && !row.isNull("validUntil") -> row.optLong("validUntil")
            else -> 0L
        }
        val expired = expiresAt in 1..nowMs
        return View(
            origin = origin,
            confidence = confidence,
            evidence = evidence,
            why = why,
            expiresAt = expiresAt,
            isExpired = expired,
            allowsExternalAction = origin == "user_said" && confidence == "confirmed" && !expired,
        )
    }

    fun attachView(row: JSONObject, nowMs: Long) {
        val view = explain(row, nowMs)
        row.put("provenance", view.origin)
        row.put("confidence", view.confidence)
        row.put("why", view.why)
        row.put("evidence", view.evidence)
        row.put("expired", view.isExpired)
        row.put("allowsExternalAction", view.allowsExternalAction)
        if (!row.has("usedCount")) row.put("usedCount", 0)
    }

    /** 推断出来、还没被你确认的记忆，不能拿去发消息或付款。 */
    fun allowsExternalAction(row: JSONObject, nowMs: Long = System.currentTimeMillis()): Boolean =
        explain(row, nowMs).allowsExternalAction
}
