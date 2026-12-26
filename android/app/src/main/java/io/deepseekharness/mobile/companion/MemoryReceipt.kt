package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONObject

/** Review the actual stored wording, including after a chat has been reopened. */
internal object MemoryReceipt {
    fun from(payload: String): JSONObject? = runCatching {
        val data = JSONObject(payload)
        val signature = data.getString("textRevision").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
        JSONObject().put("revision", signature).put("pending", data.getBoolean("pending"))
            .put("existing", data.getBoolean("alreadyExists"))
    }.getOrNull()

    fun review(context: Context, input: JSONObject): JSONObject {
        val memory = CompanionMemoryStore(context)
        val unavailable = JSONObject().put("state", "unavailable")
        if (!memory.enabled) return unavailable
        val id = input.optString("id").takeIf { it.matches(Regex("[a-f0-9-]{36}")) } ?: return unavailable
        val rows = memory.listForUser()
        val row = (0 until rows.length()).asSequence().mapNotNull(rows::optJSONObject)
            .singleOrNull { it.optString("id") == id } ?: return unavailable
        val text = row.getString("text")
        val expected = input.optString("revision")
        val current = CompanionKnowledgeWrite.revision(text)
        if (current != expected) {
            if (input.optString("action") == "read" && expected.isNotBlank() && expected == row.optString("reviewedDraft") &&
                current == row.optString("approvedText") && PersonalSources.usableMemory(row)) {
                return JSONObject().put("state", "confirmed")
            }
            return unavailable
        }
        val pending = CompanionMemoryConfirmation.requiresConfirmation(row)
        if (!pending && !PersonalSources.usableMemory(row)) return unavailable
        if (pending && row.optString("source") != "assistant_tool") return unavailable
        val result = JSONObject()
        if (pending) {
            result.put("text", text)
            if (row.has("replacementFor")) {
                val previous = MemoryReplacement.previous(rows, row) ?: return unavailable
                result.put("previous", previous.getString("text"))
            }
        }
        return when (input.optString("action")) {
            "read" -> result.put("state", if (pending) "pending" else "confirmed")
            "approve" -> {
                if (pending) {
                    val corrected = (input.opt("text") as? String)?.trim()
                    val approved = if (corrected == null || corrected == text) {
                        memory.approveForUser(id, text, rows.toString())
                    } else memory.approveEditedForUser(id, text, corrected, rows.toString())
                    if (!approved) return unavailable
                    WhaleKvPrefixCacheGuard.invalidateAllSessionPrefixes(WhaleSessionTranscript.forContext(context))
                }
                JSONObject().put("state", "confirmed")
            }
            "dismiss" -> {
                if (!pending || !memory.deleteForUser(id, row.toString())) return unavailable
                JSONObject().put("state", "dismissed")
            }
            else -> unavailable
        }
    }
}
