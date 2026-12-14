package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

/** Dependencies are scoped to one journal. Only priorities are compared across journals. */
internal object EntrustQueue {
    private val JSONObject.id get() = getString("id")
    private fun edges(row: JSONObject): List<JSONObject> {
        val refs = row.optJSONArray("requires") ?: return emptyList()
        return List(refs.length()) { refs.getJSONObject(it) }
    }

    fun bind(inputs: JSONArray, items: List<JSONObject>, additions: List<JSONObject>, existing: List<JSONObject>, user: String) {
        fun evidence(quote: String) = require(quote.isNotBlank() && user.contains(quote))
        items.forEachIndexed { index, row ->
            val input = inputs.getJSONObject(index)
            if (row !in additions) {
                // Repeating a batch must never add permissions or edges to an existing item.
                return@forEachIndexed
            }
            for (flag in listOf("urgent","charging","unmetered")) {
                if (!input.has(flag+"Quote")) continue
                evidence(input.getString(flag+"Quote"))
                row.put(flag,true)
                if (flag != "urgent") row.put("review",true)
            }
            if (input.has("lookups")) {
                require(!row.has("research"))
                val requests = EntrustMaterials.requests(input.getJSONArray("lookups"),user)
                for (i in 0 until requests.length()) require(row.getString("source").contains(requests.getJSONObject(i).getString("quote")))
                row.put("lookups",requests).put("review",true)
            }
            if (!input.has("after")) return@forEachIndexed
            require(!row.has("research"))
            val refs = input.getJSONArray("after")
            require(refs.length() in 1..items.size+existing.size)
            val seen = mutableSetOf<String>()
            val requires = JSONArray()
            for (i in 0 until refs.length()) {
                val ref = refs.getJSONObject(i)
                evidence(ref.getString("quote"))
                require(ref.has("entry") xor ref.has("id"))
                val parent = if (ref.has("entry")) items[ref.get("entry") as Int]
                    else existing.single { it.id.take(8) == ref.getString("id") }
                val whenReady = ref.getString("when")
                require(parent !== row && seen.add(parent.id) && whenReady in setOf("ready","done"))
                if (whenReady == "ready") {
                    if (parent in additions) parent.put("review",true)
                    else require(parent.optBoolean("review") || parent.optJSONObject("work")?.optString("state") == "ready")
                }
                requires.put(JSONObject().put("id",parent.id).put("when",whenReady))
            }
            row.put("requires",requires).put("review",true)
        }
        topological(additions)
    }

    private fun topological(rows: List<JSONObject>): List<JSONObject> {
        val index = rows.associateBy { it.id }
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        val sorted = mutableListOf<JSONObject>()
        fun visit(row: JSONObject) {
            if (row.id in visited) return
            require(visiting.add(row.id))
            edges(row).forEach { index[it.id]?.let(::visit) }
            visiting.remove(row.id)
            visited.add(row.id)
            sorted.add(row)
        }
        rows.forEach(::visit)
        return sorted
    }

    data class Conditions(val charging: Boolean, val unmetered: Boolean)
    data class Turn(val row: JSONObject, var due: Long, var urgent: Boolean, val wait: String?,
                    val inputs: JSONArray, val versions: JSONArray, var unlocks: Int = 0)

    fun order(rows: List<JSONObject>, now: Long, device: Conditions): List<Turn> {
        val index = rows.associateBy { it.id }
        val turns = linkedMapOf<String,Turn>()
        for (row in topological(rows.filter { it.optString("state") == "open" })) {
            val work = row.optJSONObject("work")
            val inputs = JSONArray()
            val versions = JSONArray()
            var reason: String? = null
            val refs = edges(row)
            for (ref in refs) {
                val parent = index[ref.id]?.takeIf { it.optString("session") == row.optString("session") }
                val done = parent?.optString("state") == "done"
                val result = parent?.optJSONObject("work")
                val text = if (done) parent?.optString("finalDraft").orEmpty()
                    else result?.takeIf { it.optString("state") == "ready" }?.optString("text").orEmpty()
                val title = parent?.optString("title").orEmpty()
                if (parent == null || parent.optString("state") !in setOf("open","done")) reason = "前置事项已取消或不可用"
                else if (!done && ref.getString("when") == "done") reason = "等「$title」办完"
                else if (ref.getString("when") == "ready" && text.isBlank()) reason = "等「$title」的材料"
                else {
                    versions.put(JSONArray().put(parent.id).put(parent.optLong("touched")).put(result?.optString("token") ?: "done"))
                    val input = JSONObject().put("title",title).put("done",done)
                    if (ref.getString("when") == "ready") input.put("material",text.take(6000 / refs.size))
                    inputs.put(input)
                }
            }
            val wait = reason ?: row.optString("blockedBy").takeIf { it.isNotBlank() } ?: when {
                row.optJSONObject("execution")?.optString("state") == "approval" -> "等待确认"
                !row.optJSONObject("link")?.optString("question").isNullOrBlank() -> "等待补充信息"
                work?.optString("state") == "approval" -> "等待确认"
                work?.optString("state") == "uncertain" -> "结果待核实"
                work?.optString("state") == "paused" -> "已暂停"
                work?.optString("state") == "failed" -> "等待重试"
                row.optBoolean("charging") && !device.charging -> "充电后继续"
                row.optBoolean("unmetered") && !device.unmetered -> "连上非计费网络后继续"
                (work?.optLong("scheduledAt") ?: 0L) > now -> "已安排复核"
                (work?.optLong("retryAt") ?: 0L) > now -> "稍后自动重试"
                else -> null
            }
            turns[row.id] = Turn(row,row.optLong("due").takeIf { it > 0 } ?: Long.MAX_VALUE,
                row.optBoolean("urgent"),wait,inputs,versions)
        }
        for (child in turns.values.reversed()) {
            if (child.row.optJSONObject("work")?.optString("state") in setOf("paused","ready","failed")) continue
            for (ref in edges(child.row)) {
                val parent = turns[ref.id] ?: continue
                if (parent.row.optString("session") != child.row.optString("session")) continue
                parent.due = minOf(parent.due,child.due)
                parent.urgent = parent.urgent || child.urgent
                parent.unlocks++
            }
        }
        return turns.values.sortedWith(compareBy<Turn> { it.wait != null }.thenBy { it.due > now }
            .thenByDescending { it.urgent }.thenBy { it.due }.thenByDescending { it.unlocks }
            .thenBy { it.row.optLong("touched") }.thenBy { it.row.id })
    }
}
