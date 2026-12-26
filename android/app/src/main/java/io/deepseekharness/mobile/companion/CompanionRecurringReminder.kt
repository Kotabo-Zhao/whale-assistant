package io.deepseekharness.mobile.companion

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import io.deepseekharness.mobile.R
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Daily or weekly local-time reminders. No missed occurrences are replayed after restart. */
internal object CompanionRecurringPolicy {
    /** Only remove the exact record the user reviewed. The input array is never mutated. */
    fun removeReviewed(rows: JSONArray, id: String, expected: String): JSONArray? {
        val found = (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optString("id") == id }.singleOrNull() ?: return null
        if (found.toString() != expected) return null
        val kept = JSONArray()
        for (index in 0 until rows.length()) if (rows.getJSONObject(index).optString("id") != id) kept.put(rows.getJSONObject(index))
        return kept
    }
    fun next(now: Long, hour: Int, minute: Int, weekday: Int, zone: ZoneId): Long {
        require(hour in 0..23 && minute in 0..59 && weekday in 0..7)
        val localNow = Instant.ofEpochMilli(now).atZone(zone)
        var date = localNow.toLocalDate()
        repeat(9) {
            if (weekday == 0 || date.dayOfWeek.value == weekday) {
                val instant = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
                if (instant > now) return instant
            }
            date = date.plusDays(1)
        }
        error("无法计算下次提醒")
    }
    /** Require the whole record to match the reviewed snapshot before preparing a new schedule. */
    fun edit(row: JSONObject, expected: String, text: String, hour: Int, minute: Int, weekday: Int, now: Long, zone: ZoneId): JSONObject? {
        if (row.toString() != expected) return null
        val content = text.trim()
        require(content.isNotBlank() && content.length <= 200 && !CompanionStore.sensitive(content)) { "内容为空、过长或可能含敏感信息" }
        val following = next(now, hour, minute, weekday, zone)
        return JSONObject(row.toString()).put("text", content).put("hour", hour).put("minute", minute).put("weekday", weekday)
            .put("nextAt", following).put("state", "scheduled").put("schedulePending", true)
    }
    /** Only a due, scheduled occurrence may be claimed; the next time makes duplicate delivery a no-op. */
    fun claim(row: JSONObject, now: Long, zone: ZoneId): Boolean {
        if (row.optString("state") != "scheduled" || row.getLong("nextAt") > now) return false
        val following = next(now, row.getInt("hour"), row.getInt("minute"), row.getInt("weekday"), zone)
        row.put("nextAt", following).put("last", "pending").put("schedulePending", true)
        return true
    }
    fun prepareRecovery(row: JSONObject, now: Long, zone: ZoneId): Boolean {
        if (row.optString("state") != "scheduled" || !row.optBoolean("schedulePending", false)) return false
        if (row.getLong("nextAt") <= now) {
            row.put("nextAt", next(now, row.getInt("hour"), row.getInt("minute"), row.getInt("weekday"), zone)).put("last", "missed")
        }
        return true
    }
}

internal class CompanionRecurringReminder(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("companion_recurring_v1", Context.MODE_PRIVATE)
    private val alarm = app.getSystemService(AlarmManager::class.java)
    fun list(): JSONArray = synchronized(lock) { read() }
    fun add(text: String, hour: Int, minute: Int, weekday: Int) = synchronized(lock) {
        val content = text.trim()
        require(content.isNotBlank() && content.length <= 200 && !CompanionStore.sensitive(content)) { "内容为空、过长或可能含敏感信息" }
        val next = CompanionRecurringPolicy.next(System.currentTimeMillis(), hour, minute, weekday, ZoneId.systemDefault())
        val rows = read(); require(rows.length() < 50) { "重复提醒已满，请先删除" }
        val row = JSONObject().put("id", UUID.randomUUID().toString()).put("text", content).put("hour", hour)
            .put("minute", minute).put("weekday", weekday).put("nextAt", next).put("state", "scheduled").put("last", "none").put("schedulePending", true)
        rows.put(row); save(rows)
        try { schedule(row); row.put("schedulePending", false); save(rows) }
        catch (e: Exception) { row.put("state", "failed").put("schedulePending", false); save(rows); throw e }
        row
    }
    fun edit(id: String, expected: String, text: String, hour: Int, minute: Int, weekday: Int): Boolean = synchronized(lock) {
        val rows = read()
        val index = (0 until rows.length()).firstOrNull { rows.getJSONObject(it).getString("id") == id } ?: return@synchronized false
        val updated = CompanionRecurringPolicy.edit(rows.getJSONObject(index), expected, text, hour, minute, weekday,
            System.currentTimeMillis(), ZoneId.systemDefault()) ?: return@synchronized false
        rows.put(index, updated)
        // A crash before scheduling leaves an explicit marker for the existing recovery path.
        save(rows)
        try { schedule(updated); updated.put("schedulePending", false); save(rows) }
        catch (e: Exception) { updated.put("state", "failed").put("schedulePending", false); save(rows); throw e }
        true
    }
    fun remove(id: String) = synchronized(lock) {
        val rows = read(); val kept = JSONArray(); var found = false
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.getString("id") == id) found = true else kept.put(row)
        }
        if (found) { save(kept); alarm?.cancel(pending(id)) }
    }
    fun removeReviewed(id: String, expected: String): Boolean = synchronized(lock) {
        val kept = CompanionRecurringPolicy.removeReviewed(read(), id, expected) ?: return@synchronized false
        save(kept)
        alarm?.cancel(pending(id))
        true
    }
    fun retry(id: String) = synchronized(lock) {
        val rows = read()
        val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.getString("id") == id } ?: error("提醒已不存在")
        require(row.optString("state") == "failed") { "提醒仍在安排中" }
        row.put("nextAt", next(row, System.currentTimeMillis())).put("state", "scheduled").put("schedulePending", true)
        save(rows)
        try { schedule(row); row.put("schedulePending", false); save(rows) }
        catch (e: Exception) { row.put("state", "failed").put("schedulePending", false); save(rows); throw e }
    }
    fun recoverPending(now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (!CompanionRecurringPolicy.prepareRecovery(row, now, ZoneId.systemDefault())) continue
            // Commit the future occurrence first, then use the same PendingIntent to safely replace any existing alarm.
            save(rows)
            try { schedule(row); row.put("schedulePending", false) }
            catch (_: Exception) { row.put("state", "failed").put("schedulePending", false) }
            save(rows)
        }
    }
    fun restore(recalculate: Boolean = false, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val rows = read(); var changed = false
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optString("state") != "scheduled") continue
            row.put("schedulePending", true); changed = true
            val overdue = row.getLong("nextAt") <= now
            if (overdue || recalculate) {
                row.put("nextAt", next(row, now)); if (overdue) row.put("last", "missed")
                changed = true
            }
        }
        if (changed) save(rows)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optString("state") == "scheduled") {
                try { schedule(row); row.put("schedulePending", false) }
                catch (_: Exception) { row.put("state", "failed").put("schedulePending", false) }
                changed = true
            }
        }
        if (changed) save(rows)
    }
    fun deliver(id: String, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val rows = read()
        val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.getString("id") == id } ?: return
        if (!CompanionRecurringPolicy.claim(row, now, ZoneId.systemDefault())) return
        // Persist the next occurrence before notification, so duplicate broadcasts do not replay this one.
        save(rows)
        try { schedule(row); row.put("schedulePending", false) }
        catch (_: Exception) { row.put("state", "failed").put("schedulePending", false) }
        save(rows)
        val result = runCatching {
            val manager = app.getSystemService(NotificationManager::class.java) ?: error("notification unavailable")
            manager.createNotificationChannel(NotificationChannel(CompanionReminderHealth.CHANNEL, "鲸鱼娘提醒", NotificationManager.IMPORTANCE_DEFAULT))
            check(CompanionReminderHealth.read(app) == CompanionReminderHealth.State.READY)
            val decision = InterruptionBroker.submit(
                app,
                InterruptionPolicy.Request(
                    source = "reminder",
                    dedupeKey = "recurring:$id:${row.optLong("nextAt", now)}",
                    urgency = InterruptionPolicy.Urgency.URGENT,
                    eventValue = 96,
                    title = "鲸鱼娘重复提醒",
                    body = row.getString("text"),
                ),
            ) { gate ->
                val openIntent = Intent(app, CompanionActivity::class.java)
                    .setAction("io.deepseekharness.mobile.SHOW_RECURRING")
                    .setData(Uri.parse("whale-reminder-view://local/$id"))
                    .putExtra("open_recurring_reminders", true)
                val open = PendingIntent.getActivity(app, gate.notificationId, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val notification = NotificationCompat.Builder(app, CompanionReminderHealth.CHANNEL).setSmallIcon(R.drawable.ic_overlay_ball)
                    .setContentTitle("鲸鱼娘重复提醒").setContentText(row.getString("text")).setContentIntent(open).setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
                manager.notify("whale-recurring:$id", gate.notificationId, notification)
            }
            check(decision.kind == InterruptionPolicy.Kind.NOTIFY || decision.kind == InterruptionPolicy.Kind.IN_APP_ONLY)
        }
        row.put("last", if (result.isSuccess) "submitted" else "failed")
        save(rows)
    }
    private fun next(row: JSONObject, now: Long) = CompanionRecurringPolicy.next(now, row.getInt("hour"), row.getInt("minute"), row.getInt("weekday"), ZoneId.systemDefault())
    private fun schedule(row: JSONObject) {
        val manager = alarm ?: error("系统提醒服务不可用")
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, row.getLong("nextAt"), pending(row.getString("id")))
    }
    private fun pending(id: String): PendingIntent {
        val intent = Intent(app, CompanionRecurringReceiver::class.java).setAction(ACTION_DELIVER).setData(Uri.parse("whale-repeat://local/$id"))
        return PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private fun read(): JSONArray {
        val raw = prefs.getString("items", "[]") ?: error("重复提醒数据不可用")
        require(raw.length <= 100_000)
        val rows = JSONArray(raw); require(rows.length() <= 50)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i); UUID.fromString(row.getString("id"))
            require(row.getString("text").length in 1..200 && row.getInt("hour") in 0..23 && row.getInt("minute") in 0..59 && row.getInt("weekday") in 0..7 && row.getLong("nextAt") > 0)
            require(row.getString("state") in setOf("scheduled", "failed"))
            require(!row.has("schedulePending") || row.opt("schedulePending") is Boolean)
        }
        return rows
    }
    private fun save(rows: JSONArray) { check(prefs.edit().putString("items", rows.toString()).commit()) { "无法保存重复提醒" } }
    companion object {
        private val lock = Any()
        const val ACTION_DELIVER = "io.deepseekharness.mobile.RECURRING_REMINDER"
        private val recoveryExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { work -> Thread(work, "recurring-recovery").apply { isDaemon = true } }
        fun requestRecovery(context: Context) {
            val app = context.applicationContext
            recoveryExecutor.execute { runCatching { CompanionRecurringReminder(app).recoverPending() } }
        }
    }
}

class CompanionRecurringReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != CompanionRecurringReminder.ACTION_DELIVER || intent.data?.scheme != "whale-repeat" || intent.data?.host != "local") return
        val id = intent.data?.lastPathSegment ?: return
        runCatching { UUID.fromString(id); CompanionRecurringReminder(context).deliver(id) }
    }
}

class CompanionRecurringClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in setOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        runCatching { CompanionRecurringReminder(context).restore(recalculate = true) }
    }
}
