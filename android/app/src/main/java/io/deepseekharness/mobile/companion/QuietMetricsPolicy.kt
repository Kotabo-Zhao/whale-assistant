package io.deepseekharness.mobile.companion

import org.json.JSONObject

/** 本地每日打扰指标。只在这台手机上汇总，不上传。 */
internal object QuietMetricsPolicy {
    val SOURCES = listOf("worker_done", "worker_question", "monitor", "reminder", "candidate", "proactive", "digest")

    data class Day(
        val day: String,
        val bySource: Map<String, Int> = emptyMap(),
        val dismissed: Int = 0,
        val opened: Int = 0,
        val unsolicited: Int = 0,
        val ackSamples: List<Long> = emptyList(),
        val tasksStarted: Int = 0,
        val tasksSucceeded: Int = 0,
        val tasksRecovered: Int = 0,
        val tasksLost: Int = 0,
        val approvalsShown: Int = 0,
        val approvalsDeclined: Int = 0,
        val tokens: Long = 0,
        val estCostMicroYuan: Long = 0,
        val nonUrgentSent: Int = 0,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("day", day)
            .put("notifications", JSONObject().apply { bySource.forEach { (k, v) -> put(k, v) } })
            .put("notificationsDismissed", dismissed)
            .put("notificationsOpened", opened)
            .put("unsolicitedMessages", unsolicited)
            .put("firstAckP50Ms", percentile(ackSamples, 50.0))
            .put("firstAckP90Ms", percentile(ackSamples, 90.0))
            .put("tasksStarted", tasksStarted)
            .put("tasksSucceeded", tasksSucceeded)
            .put("tasksRecovered", tasksRecovered)
            .put("tasksLost", tasksLost)
            .put("approvalsShown", approvalsShown)
            .put("approvalsDeclined", approvalsDeclined)
            .put("tokens", tokens)
            .put("estCostYuan", estCostMicroYuan / 1_000_000.0)
            .put("nonUrgentSent", nonUrgentSent)
    }

    fun empty(day: String): Day = Day(day)

    fun roll(storedDay: String, today: String, current: Day): Day =
        if (storedDay == today) current else empty(today)

    fun percentile(samples: List<Long>, p: Double): Long {
        if (samples.isEmpty()) return 0L
        val sorted = samples.map { it.coerceAtLeast(0L) }.sorted()
        val rank = kotlin.math.round((p / 100.0) * (sorted.lastIndex)).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[rank]
    }

    fun bumpSource(day: Day, source: String): Day {
        val key = if (source in SOURCES) source else "proactive"
        return day.copy(bySource = day.bySource + (key to (day.bySource[key] ?: 0) + 1))
    }
}
