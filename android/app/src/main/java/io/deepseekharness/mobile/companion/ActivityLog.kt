package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 「它默默做了什么」的只读时间线。新字段追加在条目上，旧条目缺字段时按默认值读。 */
internal object ActivityLogPolicy {
    const val CAP = 80

    data class Entry(
        val id: String,
        val at: Long,
        val actor: String,
        val what: String,
        val scope: String = "local",
        val interrupted: Boolean = false,
        val undoToken: String = "",
        val undoKind: String = "",
    ) {
        fun json(): JSONObject = JSONObject()
            .put("id", id)
            .put("at", at)
            .put("actor", actor)
            .put("what", what)
            .put("scope", scope)
            .put("interrupted", interrupted)
            .put("undoToken", undoToken)
            .put("undoKind", undoKind)
    }

    fun append(existing: List<Entry>, entry: Entry, cap: Int = CAP): List<Entry> =
        (existing + entry).takeLast(cap)
}

internal object ActivityLogStore {
    private const val PREFS = "whale_activity_log_v1"
    private const val KEY = "items"

    fun append(context: Context, entry: ActivityLogPolicy.Entry) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = ActivityLogPolicy.append(read(app), entry)
        val arr = JSONArray()
        next.forEach { arr.put(it.json()) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    fun read(context: Context): List<ActivityLogPolicy.Entry> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<ActivityLogPolicy.Entry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val what = o.optString("what").trim()
            if (id.isEmpty() || what.isEmpty()) continue
            out += ActivityLogPolicy.Entry(
                id = id,
                at = o.optLong("at", 0L),
                actor = o.optString("actor", "agent"),
                what = what,
                scope = o.optString("scope", "local"),
                interrupted = o.optBoolean("interrupted", false),
                undoToken = o.optString("undoToken"),
                undoKind = o.optString("undoKind"),
            )
        }
        return out
    }

    fun listJson(context: Context): JSONArray {
        val arr = JSONArray()
        read(context).asReversed().forEach { arr.put(it.json()) }
        return arr
    }
}
