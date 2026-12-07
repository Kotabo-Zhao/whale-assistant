package io.deepseekharness.mobile.companion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 纯原生定时与延迟自主任务调度器（基于 Android AlarmManager + SharedPreferences，零外部依赖）。
 *
 * 到点自动唤醒 [WhaleScheduledTaskReceiver]，将任务投递至 [WorkerRuntimeWake.submit] 执行并回传 Router。
 */
internal object WhaleScheduledTaskManager {
    private const val PREFS = "whale_scheduled_tasks_v1"
    private const val KEY_ITEMS = "items"
    const val ACTION_TRIGGER = "io.deepseekharness.mobile.ACTION_WHALE_SCHEDULED_TASK"
    const val EXTRA_TASK_ID = "task_id"

    @Synchronized
    fun create(
        context: Context,
        title: String,
        task: String,
        delayMinutes: Long,
        repeatDaily: Boolean = false,
        cadence: String = "",
        intervalMinutes: Long = 0L,
        monitorUrl: String = "",
        monitorOp: String = "",
        monitorValue: String = "",
    ): JSONObject {
        val app = context.applicationContext
        val cleanTask = task.trim()
        require(cleanTask.isNotEmpty() && cleanTask.length <= 2000) { "定时任务内容不能为空且不超过 2000 字" }
        val cleanTitle = title.trim().ifBlank { cleanTask.take(32) }
        val clampedDelay = delayMinutes.coerceIn(1L, 10_080L)
        val now = System.currentTimeMillis()
        val triggerAtMs = now + clampedDelay * 60_000L
        val id = UUID.randomUUID().toString()

        val normalized = WhaleConversationExperience.normalizeCadence(cadence, repeatDaily)
        val row = JSONObject()
            .put("id", id)
            .put("title", cleanTitle)
            .put("task", cleanTask)
            .put("triggerAtMs", triggerAtMs)
            .put("repeatDaily", normalized == "daily")
            .put("cadence", normalized)
            .put("intervalMinutes", intervalMinutes.coerceAtLeast(0L))
            .put("createdAtMs", now)
        if (monitorUrl.isNotBlank()) {
            row.put("monitorUrl", monitorUrl.trim())
                .put("monitorOp", monitorOp.trim().ifBlank { "contains" })
                .put("monitorValue", monitorValue.trim())
        }

        val arr = loadRaw(app)
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") != id) next.put(item)
        }
        next.put(row)
        saveRaw(app, next)
        scheduleAlarm(app, id, triggerAtMs)
        return row
    }

    @Synchronized
    fun list(context: Context): JSONArray = loadRaw(context.applicationContext)

    @Synchronized
    fun cancel(context: Context, id: String): Boolean {
        val app = context.applicationContext
        val arr = loadRaw(app)
        val next = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") == id) {
                removed = true
            } else {
                next.put(item)
            }
        }
        if (removed) {
            saveRaw(app, next)
            cancelAlarm(app, id)
        }
        return removed
    }

    @Synchronized
    fun onAlarmFired(context: Context, id: String) {
        val app = context.applicationContext
        val arr = loadRaw(app)
        var matched: JSONObject? = null
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") == id) {
                matched = item
                val cadence = item.optString("cadence", if (item.optBoolean("repeatDaily", false)) "daily" else "once")
                if (cadence != "once") {
                    val nextTrigger = WhaleConversationExperience.nextTriggerMs(
                        System.currentTimeMillis(),
                        cadence,
                        item.optLong("intervalMinutes", 0L),
                    )
                    item.put("triggerAtMs", nextTrigger)
                    item.put("repeatDaily", cadence == "daily")
                    next.put(item)
                    scheduleAlarm(app, id, nextTrigger)
                }
            } else {
                next.put(item)
            }
        }
        saveRaw(app, next)
        val target = matched ?: return
        val baseTask = target.optString("task")
        val monitorUrl = target.optString("monitorUrl")
        val task = if (monitorUrl.isNotBlank()) {
            WhaleConversationExperience.monitorTaskPrompt(
                baseTask,
                monitorUrl,
                target.optString("monitorOp", "contains"),
                target.optString("monitorValue"),
            )
        } else {
            baseTask
        }
        val titlePrefix = if (monitorUrl.isNotBlank()) "监控：" else "定时任务："
        runCatching {
            WhaleBackgroundRecovery.onWorkerArmed(app)
            WorkerRuntimeWake.submit(
                context = app,
                task = task,
                mode = "create",
                title = titlePrefix + target.optString("title"),
                needs = "none",
                sourceSession = null,
            )
        }
    }

    @Synchronized
    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val arr = loadRaw(app)
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty()) continue
            var trigger = item.optLong("triggerAtMs", 0L)
            if (trigger <= now) {
                if (item.optBoolean("repeatDaily", false)) {
                    trigger = now + 60_000L
                    item.put("triggerAtMs", trigger)
                } else {
                    trigger = now + 15_000L
                    item.put("triggerAtMs", trigger)
                }
            }
            next.put(item)
            scheduleAlarm(app, id, trigger)
        }
        saveRaw(app, next)
    }

    private fun scheduleAlarm(app: Context, id: String, triggerAtMs: Long) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(app, id)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        }.onFailure {
            runCatching { am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi) }
        }
    }

    private fun cancelAlarm(app: Context, id: String) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pendingIntent(app, id)) }
    }

    private fun pendingIntent(app: Context, id: String): PendingIntent {
        val intent = Intent(app, WhaleScheduledTaskReceiver::class.java).apply {
            action = ACTION_TRIGGER
            putExtra(EXTRA_TASK_ID, id)
        }
        return PendingIntent.getBroadcast(
            app,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun loadRaw(app: Context): JSONArray {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ITEMS, "[]") ?: "[]"
        return runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    }

    private fun saveRaw(app: Context, arr: JSONArray) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }
}
