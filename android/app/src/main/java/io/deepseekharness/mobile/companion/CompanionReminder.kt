package io.deepseekharness.mobile.companion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 用户明确建立的一次性提醒；系统可能因省电而延迟投递。 */
internal class CompanionReminder(private val context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("companion_reminders_v1", Context.MODE_PRIVATE)
    private val alarm = context.getSystemService(AlarmManager::class.java)

    fun list(): JSONArray = synchronized(lock) { read() }

    fun entrust(id: String, at: Long) = synchronized(lock) {
        require(CompanionReminderPolicy.isFuture(at, System.currentTimeMillis()))
        val rows = read()
        val old = (0 until rows.length()).map { rows.getJSONObject(it) }.find { it.optString("id") == id }
        require(old == null || old.optBoolean("entrust"))
        require(old != null || rows.length() < 100)
        val item = old ?: JSONObject().put("id", id).put("entrust", true).also { rows.put(it) }
        item.put("text", "托付的事项将在 10 分钟后开始，打开原对话查看准备材料。")
            .put("at", at).put("state", "scheduled")
        save(rows)
        try { schedule(item) } catch (e: Exception) { item.put("state","failed"); save(rows); throw e }
    }

    fun add(text: String, whenMillis: Long) = synchronized(lock) {
        require(text.isNotBlank() && text.length <= 200 && !CompanionStore.sensitive(text)) { "内容为空、过长或可能含敏感信息" }
        require(CompanionReminderPolicy.isFuture(whenMillis, System.currentTimeMillis())) { "请选择未来时间" }
        val rows = read()
        require(rows.length() < 100) { "提醒已满，请先删除" }
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("text", text.trim()).put("at", whenMillis).put("state", "scheduled")
        rows.put(row); save(rows)
        try { schedule(row) } catch (e: Exception) {
            row.put("state", "failed"); save(rows); throw e
        }
        row
    }

    /** Stable item ID makes retries and rescheduling idempotent. */
    fun upsertLinked(id: String, text: String, whenMillis: Long, revision: Int) = synchronized(lock) {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        require(text.isNotBlank() && text.length <= 200 && !CompanionStore.sensitive(text))
        require(CompanionReminderPolicy.isFuture(whenMillis, System.currentTimeMillis()))
        require(revision > 0)
        check(UnifiedUnderstandingStore.open(context).use { it.queue.itemReminderCurrent(id, whenMillis, revision) }) { "事项提醒已变化" }
        val rows = read()
        val existing = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        require(existing == null || existing.optBoolean("linkedItem", false)) { "提醒标识冲突" }
        if (existing == null) require(rows.length() < 100) { "提醒已满，请先删除" }
        val row = existing ?: JSONObject().put("id", id).put("linkedItem", true).also { rows.put(it) }
        row.put("text", text.trim()).put("at", whenMillis).put("linkedItemRevision", revision).put("state", "scheduled")
        save(rows)
        try { schedule(row) } catch (e: Exception) { row.put("state", "failed"); save(rows); throw e }
    }

    fun editReviewed(id: String, expected: String, text: String, at: Long) = synchronized(lock) {
        val rows = read()
        val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        requireNotNull(row)
        require(row.toString() == expected && !row.optBoolean("linkedItem") && !row.optBoolean("entrust"))
        require(text.isNotBlank() && text.length <= 200 && !CompanionStore.sensitive(text))
        require(CompanionReminderPolicy.isFuture(at, System.currentTimeMillis()))
        val original = rows.toString()
        row.put("at", at).put("text", text.trim()).put("state", "scheduled")
        save(rows)
        try {
            schedule(row)
        } catch (e: Exception) {
            save(JSONArray(original))
            throw e
        }
    }

    fun removeReviewed(id: String, expected: String) = synchronized(lock) {
        val rows = read()
        require((0 until rows.length()).any {
            val row = rows.getJSONObject(it)
            row.optString("id") == id && row.toString() == expected
        }) { "提醒已变化，请刷新" }
        remove(id)
    }

    fun remove(id: String) = synchronized(lock) {
        val rows = read(); val kept = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.getString("id") != id) kept.put(row)
            else if (row.optBoolean("linkedItem", false)) UnifiedUnderstandingStore.open(context).use { it.queue.disableItemReminder(id, row.getLong("at"), row.optInt("linkedItemRevision")) }
        }
        save(kept)
        ReminderClock.cancel(alarm, pending(id))
    }

    fun removeLinked(id: String) = synchronized(lock) {
        val rows = read()
        val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        if (row?.optBoolean("linkedItem", false) == true) remove(id)
    }

    // Standalone reminders and to-dos are both shown in the day book. Linked rows
    // still validate their task and revision at delivery, including after a restart.
    private fun personal(row: JSONObject) = !row.optBoolean("entrust")

    /** Also re-arm after process recreation, without resubmitting the durable alarms. */
    fun resumePersonal(now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optString("state") != "scheduled" || !personal(row)) continue
            val at = row.getLong("at")
            if (at > now || CompanionReminderPolicy.justDue(at, now)) {
                ReminderClock.arm(pending(row.getString("id")), at)
            }
        }
    }

    fun restore(afterBoot: Boolean = false) = synchronized(lock) {
        val rows = read(); var changed = false
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optString("state") != "scheduled") continue
            val at = row.getLong("at")
            val now = System.currentTimeMillis()
            val id = row.getString("id")
            when {
                row.optBoolean("linkedItem") && !linkedCurrent(row) -> {
                    row.put("state", "cancelled")
                    ReminderClock.cancel(alarm, pending(id))
                    changed = true
                }
                !afterBoot && personal(row) && CompanionReminderPolicy.justDue(at, now) ->
                    ReminderClock.arm(pending(id), at)
                CompanionReminderPolicy.isMissed(at, now) -> {
                    row.put("state", "missed")
                    ReminderClock.cancel(alarm, pending(id))
                    changed = true
                }
                else -> try { schedule(row) } catch (_: Exception) { row.put("state", "failed"); changed = true }
            }
        }
        if (changed) save(rows)
        val desired = runCatching { UnifiedUnderstandingStore.open(context).use { it.queue.desiredItemReminders() } }.getOrNull().orEmpty()
        for (desiredReminder in desired) if (CompanionReminderPolicy.isFuture(desiredReminder.dueAtMs, System.currentTimeMillis())) {
            val current = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == desiredReminder.itemId }
            if (current == null || current.optLong("at") != desiredReminder.dueAtMs || current.optInt("linkedItemRevision") != desiredReminder.revision || current.optString("state") != "scheduled")
                runCatching { upsertLinked(desiredReminder.itemId, desiredReminder.title, desiredReminder.dueAtMs, desiredReminder.revision) }
        }
    }

    fun deliver(id: String) = synchronized(lock) {
        val rows = read()
        val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == id } ?: return
        if (row.optString("state") != "scheduled") return
        val linked = row.optBoolean("linkedItem")
        if (linked && !linkedCurrent(row)) { restore(); return }
        // A broadcast for the previous time may already be in flight when the user moves an alarm.
        if (row.optLong("at") > System.currentTimeMillis()) return
        ReminderClock.cancel(alarm, pending(id))
        val notification = ReminderNotification.prepare(context, recurring = false)
        if (notification == null) { row.put("state", "failed"); save(rows); return }
        val decision = InterruptionBroker.submit(
            context,
            InterruptionPolicy.Request(
                source = "reminder",
                dedupeKey = "reminder:$id:${row.getLong("at")}",
                urgency = InterruptionPolicy.Urgency.URGENT,
                eventValue = 96,
                title = notification.title,
                body = row.getString("text"),
            ),
        ) { gate ->
            notification.post(gate.notificationId, id.takeIf { personal(row) }, row.getString("text"), linked)
        }
        try {
            if (decision.kind == InterruptionPolicy.Kind.IN_APP_ONLY) {
                val prefix = if (linked) "todo-reminder" else "reminder"
                WhaleSuperagentRelay.enqueueRelay(context, "$prefix:$id:${row.getLong("at")}", "reminder", notification.title, row.getString("text"))
            }
            if (decision.kind == InterruptionPolicy.Kind.NOTIFY || decision.kind == InterruptionPolicy.Kind.IN_APP_ONLY) {
                row.put("state", "delivered"); save(rows)
            } else {
                row.put("state", "failed"); save(rows)
            }
        } catch (_: Exception) { row.put("state", "failed"); save(rows) }
    }

    private fun schedule(row: JSONObject) {
        val manager = alarm ?: error("系统提醒服务不可用")
        ReminderClock.schedule(manager, pending(row.getString("id")), row.getLong("at"), personal(row))
    }
    private fun linkedCurrent(row: JSONObject): Boolean = runCatching {
        UnifiedUnderstandingStore.open(context).use { it.queue.itemReminderCurrent(row.getString("id"), row.getLong("at"), row.optInt("linkedItemRevision")) }
    }.getOrDefault(false)
    private fun pending(id: String): PendingIntent {
        val intent = Intent(context, CompanionReminderReceiver::class.java).setData(Uri.parse("dsh-reminder://local/$id"))
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private fun read(): JSONArray = JSONArray(prefs.getString("items", "[]"))
    private fun save(rows: JSONArray) { check(prefs.edit().putString("items", rows.toString()).commit()) { "无法保存提醒" } }
    companion object { private val lock = Any() }
}

internal object CompanionReminderPolicy {
    fun isFuture(at: Long, now: Long) = at > now && at - now > 10_000
    fun isMissed(at: Long, now: Long) = at <= now
    // A refresh while the OS is batching this alarm should not turn it into a missed reminder.
    fun justDue(at: Long, now: Long) = at > 0L && now - at in 0L..120_000L
}

class CompanionReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.data?.lastPathSegment ?: return
        runCatching { CompanionReminder(context).deliver(id) }
    }
}
