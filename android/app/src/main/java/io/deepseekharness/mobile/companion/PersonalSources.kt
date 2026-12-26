package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The app and the desktop companion share stores but may have different read permissions. */
internal data class RecallAccess(val memory: Boolean, val knowledge: Boolean) {
    companion object {
        fun read(context: Context, session: String = "whale-main"): RecallAccess {
            val settings = CompanionStore(context)
            val bubble = session == "whale-pet" || session.startsWith("pet-direct-") || session.startsWith("whale-overlay-") ||
                (!settings.bubbleMemoryAccess && BubbleSessionRegistry.valid(session) && BubbleSessionRegistry(context).contains(session))
            return RecallAccess(CompanionMemoryStore(context).enabled && (!bubble || settings.bubbleMemoryAccess),
                settings.knowledgeModelAccess)
        }
    }
}

/** Keep only opaque, versioned pointers on chat messages. Read the original when the user opens it. */
internal data class SourceRef(val kind: String, val id: String, val revision: String) {
    fun json() = JSONObject().put("kind", kind).put("id", id).put("revision", revision)
    companion object {
        private val idPattern = Regex("[a-zA-Z0-9_.:-]{1,160}")
        private val revisionPattern = Regex("[a-f0-9]{64}")
        fun from(kind: String, row: JSONObject): SourceRef? {
            if (kind !in setOf("memory", "knowledge", "reminders", "routines", "tasks")) return null
            val id = row.optString("id").takeIf(idPattern::matches) ?: return null
            val revision = row.optString("revision").takeIf(revisionPattern::matches) ?: return null
            return SourceRef(kind, id, revision)
        }
    }
}

internal object PersonalSources {
    // Keep the indexed and in-memory readers on exactly the same half-open interval.
    internal data class Window(val allowed: Boolean, val from: Long, val until: Long)
    internal fun window(row: JSONObject): Window {
        val allowed = CompanionMemoryConfirmation.isConfirmed(row) && row.optString("text").isNotBlank() &&
            !WhaleMemoryTaxonomy.isExpiredOrSuperseded(row, 0L)
        fun end(key: String) = row.optLong(key).takeIf { it > 0 } ?: Long.MAX_VALUE
        return Window(allowed, row.optLong("validFrom"), minOf(end("validUntil"), end("validUntilMs"), end("expiresAt"), end("expiresAtMs")))
    }

    fun usableMemory(row: JSONObject, now: Long = System.currentTimeMillis()): Boolean {
        val window = window(row)
        return window.allowed && now >= window.from && now < window.until
    }

    fun usableNote(row: JSONObject) = row.optString("source") != "original" && row.optString("text").isNotBlank()

    fun memoryRevision(row: JSONObject): String = CompanionMemoryRevision.of(row)
    fun noteRevision(row: JSONObject): String = CompanionKnowledgeWrite.revision(row.getString("text"))

    fun inspect(context: Context, request: JSONObject): JSONObject {
        val refs = request.optJSONArray("sources") ?: return JSONObject().put("items", JSONArray())
        val allowed = RecallAccess.read(context)
        val memory by lazy { CompanionMemoryStore(context).listForUser() }
        val library by lazy { CompanionKnowledgeStore(context) }
        val reminders by lazy { CompanionReminder(context).list() }
        val routines by lazy { CompanionRecurringReminder(context).list() }
        val rows = JSONArray()
        for (i in 0 until minOf(refs.length(), 6)) {
            val input = refs.optJSONObject(i) ?: continue
            val ref = SourceRef.from(input.optString("kind"), input) ?: continue
            val result = ref.json()
            val row = when {
                ref.kind == "memory" && allowed.memory -> (0 until memory.length()).asSequence()
                    .mapNotNull(memory::optJSONObject).firstOrNull { it.optString("id") == ref.id && usableMemory(it) }
                ref.kind == "knowledge" && allowed.knowledge -> library.findById(ref.id)?.takeIf(::usableNote)
                ref.kind == "tasks" && allowed.memory -> runCatching {
                    UnifiedUnderstandingStore.open(context).use { it.queue.secretary.public(ref.id) }
                }.getOrNull()
                ref.kind == "reminders" || ref.kind == "routines" -> {
                    val schedule = if (ref.kind == "reminders") reminders else routines
                    (0 until schedule.length()).asSequence().mapNotNull(schedule::optJSONObject)
                        .firstOrNull { it.optString("id") == ref.id && PersonalQuery.usable(it) }
                }
                else -> null
            }
            rows.put(if (row == null) result.put("state", "unavailable") else describe(ref, row))
        }
        return JSONObject().put("items", rows)
    }

    internal fun describe(ref: SourceRef, row: JSONObject): JSONObject {
        val result = ref.json()
        if (ref.kind == "tasks") {
            if (!PersonalTasks.usable(row) || row.optString("id") != ref.id) return result.put("state", "unavailable")
            if (row.optString("revision") != ref.revision) return result.put("state", "changed")
            val title = row.getString("title")
            return result.put("state", "current").put("title", title)
                .put("text", PersonalTasks.details(row).ifBlank { title }).put("updatedAt", row.optLong("updatedAt"))
        }
        if (ref.kind == "reminders" || ref.kind == "routines") {
            if (!PersonalQuery.usable(row) || row.optString("id") != ref.id) return result.put("state", "unavailable")
            if (PersonalQuery.revision(row) != ref.revision) return result.put("state", "changed")
            return result.put("state", "current").put("text", row.optString("text").take(200))
                .put("at", row.optLong(if (ref.kind == "reminders") "at" else "nextAt"))
        }
        val memory = ref.kind == "memory"
        if (row.optString("id") != ref.id || !(if (memory) usableMemory(row) else usableNote(row))) {
            return result.put("state", "unavailable")
        }
        val revision = if (memory) memoryRevision(row) else noteRevision(row)
        if (revision != ref.revision) return result.put("state", "changed")
        if (!memory) result.put("title", UnifiedRecallEngine.parseKnowledgeMeta(row).title.take(100))
        val text = row.getString("text")
        return result.put("state", "current").put("text", if (memory) text else UnifiedRecallEngine.noteBody(text).take(8000))
            .put("updatedAt", row.optLong("updatedAt", row.optLong("createdAt")))
    }
}
