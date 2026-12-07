package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 打扰指标的本机存储。按自然日滚动，旧的一天留在上一行里，不删历史键以外的数据。 */
internal object QuietMetricsStore {
    private const val PREFS = "whale_quiet_metrics_v1"
    private const val KEY_DAY = "day"
    private const val KEY_JSON = "json"

    fun today(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

    fun read(context: Context, nowMs: Long = System.currentTimeMillis()): QuietMetricsPolicy.Day {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = today(nowMs)
        val storedDay = prefs.getString(KEY_DAY, "").orEmpty()
        val parsed = parse(prefs.getString(KEY_JSON, null), storedDay.ifBlank { today })
        return QuietMetricsPolicy.roll(storedDay.ifBlank { today }, today, parsed)
    }

    fun nonUrgentSent(context: Context, nowMs: Long = System.currentTimeMillis()): Int =
        read(context, nowMs).nonUrgentSent

    fun recordNotification(context: Context, source: String, countsAgainstCap: Boolean, nowMs: Long = System.currentTimeMillis()) {
        update(context, nowMs) { day ->
            val next = QuietMetricsPolicy.bumpSource(day, source)
            if (countsAgainstCap) next.copy(nonUrgentSent = next.nonUrgentSent + 1) else next
        }
    }

    fun recordDismiss(context: Context, nowMs: Long = System.currentTimeMillis()) {
        update(context, nowMs) { it.copy(dismissed = it.dismissed + 1) }
    }

    fun recordOpened(context: Context, nowMs: Long = System.currentTimeMillis()) {
        update(context, nowMs) { it.copy(opened = it.opened + 1) }
    }

    fun bumpUnsolicited(context: Context, nowMs: Long = System.currentTimeMillis()) {
        update(context, nowMs) { it.copy(unsolicited = it.unsolicited + 1) }
    }

    fun recordAck(context: Context, latencyMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (latencyMs < 0L || latencyMs > 10L * 60L * 1000L) return
        update(context, nowMs) { day ->
            day.copy(ackSamples = (day.ackSamples + latencyMs).takeLast(40))
        }
    }

    fun bumpTasks(context: Context, started: Int = 0, succeeded: Int = 0, recovered: Int = 0, lost: Int = 0) {
        update(context) { day ->
            day.copy(
                tasksStarted = day.tasksStarted + started,
                tasksSucceeded = day.tasksSucceeded + succeeded,
                tasksRecovered = day.tasksRecovered + recovered,
                tasksLost = day.tasksLost + lost,
            )
        }
    }

    fun bumpApprovals(context: Context, shown: Int = 0, declined: Int = 0) {
        update(context) { it.copy(approvalsShown = it.approvalsShown + shown, approvalsDeclined = it.approvalsDeclined + declined) }
    }

    fun addTokens(context: Context, tokens: Long, microYuan: Long) {
        if (tokens <= 0L && microYuan <= 0L) return
        update(context) { it.copy(tokens = it.tokens + tokens.coerceAtLeast(0L), estCostMicroYuan = it.estCostMicroYuan + microYuan.coerceAtLeast(0L)) }
    }

    fun snapshotJson(context: Context, nowMs: Long = System.currentTimeMillis()): JSONObject =
        read(context, nowMs).json()

    private fun update(context: Context, nowMs: Long = System.currentTimeMillis(), block: (QuietMetricsPolicy.Day) -> QuietMetricsPolicy.Day) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = today(nowMs)
        val current = read(app, nowMs)
        val next = block(current)
        prefs.edit().putString(KEY_DAY, today).putString(KEY_JSON, encode(next)).apply()
    }

    internal fun encode(day: QuietMetricsPolicy.Day): String = day.json().put("ackSamples", JSONArray().apply {
        day.ackSamples.forEach { put(it) }
    }).toString()

    internal fun parse(raw: String?, day: String): QuietMetricsPolicy.Day {
        val obj = runCatching { JSONObject(raw ?: return QuietMetricsPolicy.empty(day)) }.getOrNull()
            ?: return QuietMetricsPolicy.empty(day)
        val notes = obj.optJSONObject("notifications")
        val bySource = mutableMapOf<String, Int>()
        if (notes != null) {
            val keys = notes.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                bySource[key] = notes.optInt(key, 0).coerceAtLeast(0)
            }
        }
        val samples = mutableListOf<Long>()
        val arr = obj.optJSONArray("ackSamples")
        if (arr != null) {
            for (i in 0 until arr.length()) samples += arr.optLong(i, 0L)
        }
        return QuietMetricsPolicy.Day(
            day = obj.optString("day", day),
            bySource = bySource,
            dismissed = obj.optInt("notificationsDismissed", 0).coerceAtLeast(0),
            opened = obj.optInt("notificationsOpened", 0).coerceAtLeast(0),
            unsolicited = obj.optInt("unsolicitedMessages", 0).coerceAtLeast(0),
            ackSamples = samples,
            tasksStarted = obj.optInt("tasksStarted", 0).coerceAtLeast(0),
            tasksSucceeded = obj.optInt("tasksSucceeded", 0).coerceAtLeast(0),
            tasksRecovered = obj.optInt("tasksRecovered", 0).coerceAtLeast(0),
            tasksLost = obj.optInt("tasksLost", 0).coerceAtLeast(0),
            approvalsShown = obj.optInt("approvalsShown", 0).coerceAtLeast(0),
            approvalsDeclined = obj.optInt("approvalsDeclined", 0).coerceAtLeast(0),
            tokens = obj.optLong("tokens", 0L).coerceAtLeast(0L),
            estCostMicroYuan = kotlin.math.round(obj.optDouble("estCostYuan", 0.0) * 1_000_000.0).toLong().coerceAtLeast(0L),
            nonUrgentSent = obj.optInt("nonUrgentSent", 0).coerceAtLeast(0),
        )
    }
}
