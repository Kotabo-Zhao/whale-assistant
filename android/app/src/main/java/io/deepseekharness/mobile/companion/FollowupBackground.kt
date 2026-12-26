package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A follow-up already has a conversation and a new document. Select a small amount of
 * personal context to tailor the next step. No extra remote model, reports or embeddings.
 * Only the stamp and versioned pointers survive until the question is displayed.
 */
internal object FollowupBackground {
    data class Selection(val prompt: JSONObject, val proof: JSONObject?)
    private val style = setOf("preferred_name", "language", "communication")
    private fun rows(items: JSONArray?) = (0 until (items?.length() ?: 0)).mapNotNull { items?.optJSONObject(it) }

    fun read(context: Context, evidence: PetContextFollowup.Evidence): Selection {
        val owner = OwnerContext(context).read(includeBriefings = false)
        if (!owner.optBoolean("memoryAllowed")) return Selection(JSONObject(), null)
        val user = evidence.chat.turns.filter { it.role == "user" }.takeLast(2).asReversed()
            .joinToString(" ") { it.text.take(100) }
        val recall = if (PersonalQuery.terms(user).isNotEmpty()) runCatching {
            UnifiedRecallEngine.recall(context, user, scope = "memory", session = "whale-pet", limit = 5,
                timeoutMs = 300, allowSemantic = false)
        }.getOrDefault(JSONObject()) else JSONObject()
        return select(user, owner, recall)
    }

    private fun ownerStamp(owner: JSONObject) = CompanionMemorySuppression.digest(
        JSONObject(owner.toString()).apply { remove("clock"); remove("briefings") }.toString())

    internal fun select(user: String, owner: JSONObject, recall: JSONObject): Selection {
        val prompt = JSONObject()
        if (!owner.optBoolean("memoryAllowed")) return Selection(prompt, null)
        val hints = PersonalQuery.terms(user)
        fun useful(text: String): Boolean {
            if (text.isBlank() || CompanionStore.sensitive(text) || text.contains("://")) return false
            val hits = PersonalQuery.matched(hints, text)
            return hits.size >= 2 || hits.any { it.length >= 5 }
        }
        val preferences = JSONObject()
        val profile = rows(owner.optJSONObject("profile")?.optJSONArray("fields"))
        for (row in profile) {
            if (row.optString("state") != "confirmed" || row.optString("field") !in style) continue
            val value = row.optString("value").trim()
            if (value.isNotEmpty() && !CompanionStore.sensitive(value) && !value.contains("://")) {
                preferences.put(row.getString("field"), value.take(120))
            }
        }
        if (preferences.length() > 0) prompt.put("style", preferences)

        val refs = JSONArray()
        val facts = JSONArray()
        val seen = mutableSetOf<String>()
        for (row in rows(recall.optJSONArray("memories"))) {
            if (row.optString("status") != "confirmed" || !PersonalSources.usableMemory(row)) continue
            val ref = SourceRef.from("memory", row) ?: continue
            val text = row.optString("text").trim()
            if (text.length > 200 || !useful(text) || !seen.add(text)) continue
            refs.put(ref.json())
            facts.put(text)
            if (facts.length() == 2) break
        }
        if (facts.length() > 0) prompt.put("confirmed", facts)
        if (owner.optBoolean("tasksAllowed")) {
            val secretary = owner.optJSONObject("secretary")
            val tasks = rows(secretary?.optJSONArray("items")).filter { PersonalTasks.usable(it) && useful(it.optString("title")) }
                .take(2).map { it.getString("title") }
            val closed = rows(secretary?.optJSONArray("closedMatters")).filter {
                it.optString("state") in setOf("done", "cancelled") && useful(it.optString("title"))
            }.take(4).map { it.getString("title") }
            if (tasks.isNotEmpty()) prompt.put("openMatters", JSONArray(tasks))
            if (closed.isNotEmpty()) prompt.put("closedMatters", JSONArray(closed))
        }
        return Selection(prompt, JSONObject().put("owner", ownerStamp(owner)).put("memories", refs))
    }

    fun current(context: Context, proof: JSONObject): Boolean {
        if (!RecallAccess.read(context, "whale-pet").memory) return false
        val owner = OwnerContext(context).read(includeBriefings = false)
        if (!owner.optBoolean("memoryAllowed") || proof.optString("owner") != ownerStamp(owner)) return false
        val saved = proof.optJSONArray("memories") ?: return false
        if (saved.length() > 2) return false
        if (saved.length() == 0) return true
        val refs = rows(saved).mapNotNull { SourceRef.from("memory", it) }
        if (refs.size != saved.length()) return false
        val current = CompanionMemoryStore(context).semanticRecords(refs.map { it.id })
        return refs.all { ref -> current[ref.id]?.let(PersonalSources::memoryRevision) == ref.revision }
    }
}
