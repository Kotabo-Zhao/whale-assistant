package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

/** A correction only retires the exact confirmed fact that was reviewed. Never infer it by text similarity. */
internal object MemoryReplacement {
    private const val TARGET = "replacementFor"
    private const val REVISION = "replacementRevision"

    private fun target(rows: JSONArray, id: String, now: Long): JSONObject? {
        if (id.isBlank()) return null
        return (0 until rows.length()).asSequence().mapNotNull(rows::optJSONObject)
            .singleOrNull { it.optString("id") == id && !it.has("profileKey") && PersonalSources.usableMemory(it, now) }
    }

    fun stage(rows: JSONArray, proposed: JSONObject, id: String?, now: Long, revision: String? = null) {
        if (id.isNullOrBlank()) return
        val old = target(rows, id, now) ?: error("原记忆已变化，请重新查询后再修改")
        val current = CompanionMemoryRevision.of(old)
        check(revision == null || current == revision) { "原记忆已变化，请重新查询后再修改" }
        proposed.put(TARGET, id).put(REVISION, current)
    }

    fun previous(rows: JSONArray, proposed: JSONObject, now: Long = System.currentTimeMillis()): JSONObject? {
        if (proposed.optString("source") != "assistant_tool") return null
        val old = target(rows, proposed.optString(TARGET), now) ?: return null
        return old.takeIf { CompanionMemoryRevision.of(it) == proposed.optString(REVISION) }
    }

    /** Called inside the same store transaction as the new version. A stale edit cannot overwrite another one. */
    fun commit(rows: JSONArray, proposed: JSONObject, now: Long): Boolean {
        if (!proposed.has(TARGET)) return true
        val old = previous(rows, proposed, now) ?: return false
        old.put("supersededBy", proposed.getString("id")).put("updatedAt", now)
        proposed.remove(TARGET)
        proposed.remove(REVISION)
        return true
    }

    fun review(rows: JSONArray, id: String?, review: MemorySimilarityReview): MemorySimilarityReview {
        if (id.isNullOrBlank()) return review
        val row = (0 until rows.length()).asSequence().mapNotNull(rows::optJSONObject)
            .firstOrNull { it.optString("id") == id && it.has(TARGET) } ?: return review
        val text = previous(rows, row)?.optString("text") ?: return review
        val others = review.candidates.filterNot { it.second == text }
        return review.copy(candidates = listOf("确认后替换这条记忆" to text) + others)
    }
}
