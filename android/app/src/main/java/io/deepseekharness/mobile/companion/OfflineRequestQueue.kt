package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object OfflineRequestQueue {
    private const val PREFS = "whale_offline_queue_v1"
    private const val KEY = "items"
    private val flushing = java.util.concurrent.atomic.AtomicBoolean(false)

    fun enqueue(context: Context, text: String, nowMs: Long = System.currentTimeMillis()): OfflineQueuePolicy.Item {
        val app = context.applicationContext
        val item = OfflineQueuePolicy.Item("oq-${UUID.randomUUID().toString().take(8)}", text.trim(), nowMs)
        val next = OfflineQueuePolicy.enqueue(read(app), item.text, nowMs, item.id)
        write(app, next)
        ActivityLogStore.append(
            app,
            ActivityLogPolicy.Entry(
                id = item.id,
                at = nowMs,
                actor = "agent",
                what = "离线时先记下了一件事，联网后会接着做",
                scope = "local",
            ),
        )
        return next.last()
    }

    fun onAppForeground(context: Context) {
        val app = context.applicationContext
        if (!DeviceConditions.isOnline(app)) return
        if (!flushing.compareAndSet(false, true)) return
        Thread({
            try {
                val (item, rest) = OfflineQueuePolicy.poll(read(app))
                if (item == null) return@Thread
                write(app, rest)
                val engine = WhaleNativeAgentEngine(app)
                val result = runCatching {
                    engine.send(item.text, sessionId = WhalePromptLayout.offlineSessionId(item.id))
                }.getOrNull()
                val ok = result != null && result.reply.isNotBlank() && !result.reply.startsWith("还没配好")
                InterruptionBroker.submit(
                    app,
                    InterruptionPolicy.Request(
                        source = "worker_done",
                        dedupeKey = "offline:${item.id}",
                        urgency = InterruptionPolicy.Urgency.NORMAL,
                        eventValue = 70,
                        title = if (ok) "联网后做完了" else "联网后没能做完",
                        body = item.text.take(48),
                    ),
                )
                if (ok) {
                    WhaleSuperagentRelay.enqueueRelay(app, "offline:${item.id}", "offline_queue", "联网后做完了", result!!.reply.take(900))
                }
            } finally {
                flushing.set(false)
            }
        }, "whale-offline-flush").apply { isDaemon = true }.start()
    }

    private fun read(app: Context): List<OfflineQueuePolicy.Item> {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<OfflineQueuePolicy.Item>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val text = o.optString("text")
            if (id.isBlank() || text.isBlank()) continue
            out += OfflineQueuePolicy.Item(id, text, o.optLong("enqueuedAt"))
        }
        return out
    }

    private fun write(app: Context, items: List<OfflineQueuePolicy.Item>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(JSONObject().put("id", item.id).put("text", item.text).put("enqueuedAt", item.enqueuedAt))
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
