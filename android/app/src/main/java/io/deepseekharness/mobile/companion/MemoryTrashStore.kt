package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 忘掉之后的短时撤销缓冲。和记忆正文分开存，避免改动记忆文件的版本格式。 */
internal object MemoryTrashStore {
    private const val PREFS = "whale_memory_trash_v1"
    private const val KEY = "items"

    fun put(context: Context, entry: MemoryTrashPolicy.Entry) {
        val app = context.applicationContext
        val current = read(app).filter { it.token != entry.token }
        write(app, (current + entry).takeLast(8))
    }

    fun take(context: Context, token: String, nowMs: Long): MemoryTrashPolicy.Entry? {
        val app = context.applicationContext
        val (match, rest) = MemoryTrashPolicy.take(read(app), token, nowMs)
        write(app, rest)
        return match
    }

    private fun read(app: Context): List<MemoryTrashPolicy.Entry> {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<MemoryTrashPolicy.Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val token = o.optString("token")
            val row = o.optString("row")
            if (token.isBlank() || row.isBlank()) continue
            out += MemoryTrashPolicy.Entry(token, row, o.optLong("expiresAtMs"))
        }
        return out
    }

    private fun write(app: Context, entries: List<MemoryTrashPolicy.Entry>) {
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(JSONObject().put("token", entry.token).put("row", entry.rowJson).put("expiresAtMs", entry.expiresAtMs))
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
