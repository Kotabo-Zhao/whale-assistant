package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.companion.CompanionKnowledgeWrite
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject

/** Read stability is separate from approval. Never normalize a button, field, price or arbitrary number. */
internal object PageContinuity {
    private val ticker = Regex(
        """(?:\d{1,2}:\d{2}:\d{2}|(?:倒计时|剩余时间|已用时|播放进度|Elapsed|Remaining)\s*[:：]?\s*(?:\d{1,3}:\d{2}(?::\d{2})?|\d{1,5}\s*(?:秒|s))|\d{1,5}\s*秒后刷新)""",
        RegexOption.IGNORE_CASE,
    )

    fun passive(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.length <= 40 && ticker.matches(trimmed)) trimmed.replace(digits, "#") else value
    }

    private val digits = Regex("""\d+""")

    /** Tokens are generated locally, not supplied by the planner. Keep both revisions.
     * 'seal' remains the only acceptable proof for submission, approval and commit. */
    fun inspect(page: JSONObject): JSONObject {
        val exact = CompanionKnowledgeWrite.revision(page.toString())
        val items = page.getJSONArray("items")
        var copy: JSONObject? = null
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            if (item.getString("kind") != "text" || item.optBoolean("interactive")) continue
            val value = item.getString("value")
            val stable = passive(value)
            if (value == stable) continue
            val projected = copy ?: JSONObject(page.toString()).also { copy = it }
            projected.getJSONArray("items").getJSONObject(i).put("value", JSONObject().put("timer", stable))
        }
        val key = copy?.let { CompanionKnowledgeWrite.revision(it.toString()) } ?: exact
        return page.put("seal", exact).put("readSeal", key)
    }

    fun key(page: JSONObject): String = page.optString("readSeal").ifBlank { page.getString("seal") }

    class ReadFailure(val reason: String) : Exception()

    // Read-only. Never wrap an action or retry a dispatch whose outcome is unknown.
    fun awaitStable(guard: () -> Unit, pause: (Long) -> Unit = Thread::sleep,
                    read: () -> DeviceCommandResult): JSONObject {
        var previous: String? = null
        var reason = "FORM_UNSTABLE"
        repeat(10) { attempt ->
            if (attempt > 0) pause(145)
            guard()
            val result = read()
            guard()
            if (!result.ok) {
                previous = null
                reason = when (val code = result.errorCode) {
                    "ACCESSIBILITY_WINDOW_INCOMPLETE", "ACCESSIBILITY_WINDOW_UNAVAILABLE" -> code
                    "FORM_STALE" -> "FORM_UNSTABLE"
                    else -> throw ReadFailure(code ?: "FORM_STEP")
                }
            } else {
                val page = JSONObject(result.text)
                val key = key(page)
                if (key.isBlank() || page.getString("seal").isBlank()) throw ReadFailure("FORM_STEP")
                if (key == previous) return page
                previous = key
                reason = "FORM_UNSTABLE"
            }
        }
        throw ReadFailure(reason)
    }

    fun accepts(page: JSONObject, request: JSONObject, operation: String): Boolean {
        if (page.getString("seal") == request.getString("seal")) return true
        return operation == "formWrite" && request.optString("readSeal").isNotBlank() &&
            page.optString("readSeal") == request.getString("readSeal")
    }

    // Keep the owner's identity, every entry, direction and position, and the ordered text.
    // Only non-action timing strings may differ. A ticking clock does not prove a scroll.
    fun browseKey(raw: String): String {
        val page = JSONObject(raw)
        fun normalize(lines: JSONArray?) {
            if (lines == null) return
            for (i in 0 until lines.length()) {
                val value = lines.getString(i)
                val stable = passive(value)
                if (value != stable) lines.put(i, JSONObject().put("timer", stable))
            }
        }
        normalize(page.optJSONArray("lines"))
        val items = page.getJSONArray("items")
        for (i in 0 until items.length()) normalize(items.getJSONObject(i).optJSONArray("regionLines"))
        return page.toString()
    }

    fun sameBrowse(first: String?, second: String?): Boolean = first != null && second != null &&
        (first == second || runCatching { browseKey(first) == browseKey(second) }.getOrDefault(false))
}
