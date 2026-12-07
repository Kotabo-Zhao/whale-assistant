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
        val target = matched
        if (target != null && target.optString("monitorUrl").isNotBlank()) {
            runLocalMonitor(app, target, System.currentTimeMillis())
            saveRaw(app, next)
            return
        }
        saveRaw(app, next)
        if (target == null) return
        WhaleBackgroundRecovery.onWorkerArmed(app)
        WorkerRuntimeWake.submit(
            context = app,
            task = target.optString("task"),
            mode = "create",
            title = "定时任务：" + target.optString("title"),
            needs = "none",
            sourceSession = null,
        )
    }

    private fun runLocalMonitor(app: Context, item: JSONObject, now: Long) {
        val title = item.optString("title").ifBlank { "监控" }
        val conditions = DeviceConditions.read(app)
        if (HeavyWorkPolicy.monitorPaused(conditions.batteryPercent, conditions.powerSave)) {
            ActivityLogStore.append(
                app,
                ActivityLogPolicy.Entry(
                    id = "monitor-pause-${item.optString("id")}-$now",
                    at = now,
                    actor = "monitor",
                    what = "电量低或正在省电，这次先不检查「$title」",
                ),
            )
            return
        }
        val fetched = runCatching { WhaleWebFetcher.fetch(item.optString("monitorUrl"), context = app) }.getOrNull()
        val page = fetched?.content.orEmpty()
        val tick = MonitorEdge.onTick(
            page = page,
            op = item.optString("monitorOp", "contains"),
            threshold = item.optString("monitorValue"),
            previous = MonitorEdge.readState(item),
            nowMs = now,
            fetchFailed = fetched == null || !fetched.ok || page.isBlank(),
            allowModel = HeavyWorkPolicy.modelAllowed(conditions.charging, conditions.wifi),
        )
        MonitorEdge.writeState(item, tick.next)
        if (tick.digestNote != null) {
            InterruptionBroker.submit(
                app,
                InterruptionPolicy.Request(
                    source = "monitor",
                    dedupeKey = "monitor-fail:${item.optString("id")}:${tick.next.failures}",
                    urgency = InterruptionPolicy.Urgency.DIGEST,
                    eventValue = 20,
                    title = title,
                    body = tick.digestNote,
                ),
            )
        }
        if (tick.alert) {
            InterruptionBroker.submit(
                app,
                InterruptionPolicy.Request(
                    source = "monitor",
                    dedupeKey = "monitor-edge:${item.optString("id")}:${tick.next.lastCheckAt}",
                    urgency = InterruptionPolicy.Urgency.NORMAL,
                    eventValue = 80,
                    title = "监控到了变化",
                    body = "$title：${tick.next.lastValue.take(80)}",
                ),
            )
            WhaleSuperagentRelay.enqueueRelay(
                app,
                "monitor:${item.optString("id")}:${tick.next.lastCheckAt}",
                "monitor",
                title,
                "监控条件刚刚满足。页面摘要：${tick.next.lastValue.take(400)}",
            )
        }
        if (tick.runModel) {
            WhaleBackgroundRecovery.onWorkerArmed(app)
            WorkerRuntimeWake.submit(
                context = app,
                task = WhaleConversationExperience.monitorTaskPrompt(
                    item.optString("task"),
                    item.optString("monitorUrl"),
                    item.optString("monitorOp", "contains"),
                    item.optString("monitorValue"),
                ),
                mode = "create",
                title = "监控：$title",
                needs = "none",
                sourceSession = null,
            )
        }
        ActivityLogStore.append(
            app,
            ActivityLogPolicy.Entry(
                id = "monitor-${item.optString("id")}-$now",
                at = now,
                actor = "monitor",
                what = when {
                    tick.alert -> "监控「$title」刚满足条件，已提醒一次"
                    tick.runModel -> "监控「$title」页面太薄，这次才请模型看一眼"
                    tick.digestNote != null -> "监控「$title」抓取失败，记进摘要，没有单独响铃"
                    else -> "检查了监控「$title」，没有新的变化"
                },
            ),
        )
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
