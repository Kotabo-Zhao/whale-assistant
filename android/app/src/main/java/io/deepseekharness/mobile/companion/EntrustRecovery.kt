package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

/** Page numbers and accessibility refs are ephemeral. Persist only field and value digests. */
internal object EntrustRecovery {
    private fun digest(text: String) = CompanionKnowledgeWrite.revision(text)
    private fun identity(item: JSONObject) = JSONArray(listOf("kind","class","id","label").map { item.optString(it) }).toString()
    private fun controls(page: JSONObject): List<JSONObject> {
        val a = page.getJSONArray("items")
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    /** Rebind only uniquely identifiable fields in the same window. Never rebind buttons. */
    fun bind(before: JSONObject, now: JSONObject, targets: Map<Int,String>, done: Int): Map<Int,Int>? {
        if (before.getString("packageName") != now.getString("packageName") ||
            before.getInt("window") != now.getInt("window")) return null
        val old = controls(before)
        val fresh = controls(now)
        val result = linkedMapOf<Int,Int>()
        val fixedLayout = done > 0 && old.size == fresh.size && old.indices.all { i ->
            val a = old[i]
            val b = fresh[i]
            identity(a) == identity(b) && a.optString("path") == b.optString("path") &&
                (i in targets || a.optString("value") == b.optString("value"))
        }
        val unchanged = before.optString("seal").isNotEmpty() && before.optString("seal") == now.optString("seal")
        for ((position,pair) in targets.entries.withIndex()) {
            val item = old.getOrNull(pair.key) ?: return null
            if (item.getString("kind") != "field") return null
            val key = identity(item)
            val index = if (unchanged || fixedLayout) pair.key else {
                if (item.optString("id").isBlank() && item.optString("label").isBlank()) return null
                if (old.count { identity(it) == key } != 1) return null
                fresh.indices.singleOrNull { identity(fresh[it]) == key } ?: return null
            }
            val current = fresh[index].getString("value")
            if (current != pair.value && (position < done || current != item.getString("value"))) return null
            result[pair.key] = index
        }
        return result
    }

    fun mark(page: JSONObject,index: Int,target: String,app: String): JSONObject {
        val items = controls(page)
        val field = items[index]
        val unique = items.count { identity(it) == identity(field) } == 1 &&
            (field.optString("id").isNotBlank() || field.optString("label").isNotBlank())
        return JSONObject().put("app",app).put("pkg",page.getString("packageName"))
            .put("identity",digest(identity(field))).put("unique",unique)
            .put("path",digest(field.optString("path"))).put("value",digest(target))
    }

    fun observed(page: JSONObject,mark: JSONObject): Int? {
        if (page.getString("packageName") != mark.getString("pkg")) return null
        val entries = controls(page)
        val index = entries.indices.singleOrNull {
            val field = entries[it]
            field.getString("kind") == "field" && digest(identity(field)) == mark.getString("identity") &&
                (mark.getBoolean("unique") || digest(field.optString("path")) == mark.getString("path"))
        } ?: return null
        return index.takeIf { digest(entries[it].getString("value")) == mark.getString("value") }
    }

    fun resumeToken(row: JSONObject,now: Long): String? {
        val record = row.optJSONObject("execution") ?: return null
        val resumable = record.optString("state") == "running" ||
            (record.optString("state") == "paused" && record.has("retryAfter") && now >= record.getLong("retryAfter"))
        if (row.optString("state") != "open" || !row.has("formApps") || !resumable || record.has("formApproval") ||
            record.optBoolean("recovered") || record.has("exporting") ||
            now - record.optLong("checkpointAt") !in 0L..900_000L ||
            record.optInt("updateCount") != (row.optJSONArray("updates")?.length() ?: 0)) return null
        return record.optString("recoveryId").takeIf { it.isNotBlank() }
    }
}
