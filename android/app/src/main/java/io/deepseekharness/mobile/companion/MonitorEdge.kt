package io.deepseekharness.mobile.companion

import org.json.JSONObject

/**
 * 监控只在「没满足 → 满足」的边上提醒一次。
 * 条件持续满足不再每个周期都跑模型、也不再响铃。
 */
internal object MonitorEdge {
    data class State(
        val lastMet: Boolean? = null,
        val lastValue: String = "",
        val lastCheckAt: Long = 0L,
        val failures: Int = 0,
        val modelTried: Boolean = false,
    )

    data class Tick(
        val next: State,
        val alert: Boolean,
        val runModel: Boolean,
        val digestNote: String?,
    )

    fun readState(item: JSONObject): State = State(
        lastMet = if (item.has("monitorLastMet") && !item.isNull("monitorLastMet")) item.optBoolean("monitorLastMet") else null,
        lastValue = item.optString("monitorLastValue"),
        lastCheckAt = item.optLong("monitorLastCheckAt", 0L),
        failures = item.optInt("monitorFailures", 0),
        modelTried = item.optBoolean("monitorModelTried", false),
    )

    fun writeState(item: JSONObject, state: State) {
        if (state.lastMet == null) item.remove("monitorLastMet") else item.put("monitorLastMet", state.lastMet)
        item.put("monitorLastValue", state.lastValue.take(200))
        item.put("monitorLastCheckAt", state.lastCheckAt)
        item.put("monitorFailures", state.failures)
        item.put("monitorModelTried", state.modelTried)
    }

    fun onTick(
        page: String,
        op: String,
        threshold: String,
        previous: State,
        nowMs: Long,
        fetchFailed: Boolean,
        allowModel: Boolean,
    ): Tick {
        if (fetchFailed || page.isBlank()) {
            val failures = previous.failures + 1
            val note = if (failures >= 3 && failures % 3 == 0) "监控抓取已连续失败 $failures 次" else null
            return Tick(
                previous.copy(failures = failures, lastCheckAt = nowMs),
                alert = false,
                runModel = false,
                digestNote = note,
            )
        }
        val met = WhaleConversationExperience.monitorConditionMet(page, op, threshold)
        val edge = met && previous.lastMet != true
        val thin = page.length < 40 && page.contains("javascript", ignoreCase = true)
        val runModel = !met && thin && !previous.modelTried && allowModel && !edge
        return Tick(
            next = State(
                lastMet = met,
                lastValue = page.take(200),
                lastCheckAt = nowMs,
                failures = 0,
                modelTried = previous.modelTried || runModel,
            ),
            alert = edge,
            runModel = runModel,
            digestNote = null,
        )
    }
}
