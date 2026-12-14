package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONObject

/** Reuse only a successful read capability. A link can request fresh facts, never name a tool or a target. */
internal object EntrustOperations {
    val readers = setOf("whale_device_battery","whale_device_status")

    private fun reader(row: JSONObject): String? {
        row.optString("deviceReader").takeIf { it in readers }?.let { return it }
        val execution = row.optJSONObject("execution") ?: return null
        if (execution.optString("state") !in setOf("reported","waiting")) return null
        val steps = execution.optJSONArray("steps") ?: return null
        return (steps.length()-1 downTo 0).firstNotNullOfOrNull { i ->
            val step = steps.getJSONObject(i)
            step.optString("reader",step.optString("tool")).takeIf {
                it in readers && step.optBoolean("ok") && !step.has("effect")
            }
        }
    }

    fun scope(row: JSONObject): String {
        if (row.has("research")) return ""
        if (row.has("lookups")) return "materials"
        val plan = row.optJSONObject("watch")?.optJSONObject("plan")
        if (plan != null) return plan.optString("surface").takeIf {
            it in setOf("main","virtual") && plan.optString("action") in setOf("inspect","explore")
        }.orEmpty()
        return reader(row).orEmpty()
    }

    fun readings(name: String,data: JSONObject): String {
        require(name in readers)
        val level = data.get("batteryPercent") as Int
        require(level in 0..100)
        val charging = data.get("charging") as Boolean
        val battery = "电量 $level% · " + if (charging) "正在充电" else "未充电"
        if (name == "whale_device_battery") return battery
        val volume = data.get("volumePercent") as Int
        require(volume in 0..100)
        return "$battery · 媒体音量 $volume%"
    }

    fun device(app: Context,row: JSONObject,valid: () -> Boolean): String {
        val name = requireNotNull(reader(row))
        val tier = WhaleConversationExperience.riskTier(name,"{}")
        check(!WhaleConversationExperience.requiresApproval(tier,name,"{}") && valid())
        val result = WhaleNativeToolRegistry(app).execute(name,"{}")
        check(valid() && result.ok && !result.mutating)
        return readings(name,JSONObject(result.payload))
    }

    fun route(row: JSONObject,background: Boolean): JSONObject {
        val mode = scope(row)
        require(mode == "virtual" || (!background && mode == "main"))
        val source = row.getJSONObject("watch").getJSONObject("plan")
        val plan = JSONObject().put("surface",mode).put("returnHome",mode == "main")
        for (key in listOf("action","steps","routes","appQuote","via","targets","inside","readQuote"))
            if (source.has(key)) plan.put(key,source.get(key))
        return plan
    }

    data class Evidence(val report: String,val receipt: JSONObject)

    fun phone(app: Context,row: JSONObject,control: WhaleNativeAgentEngine.RunControl,
              background: Boolean,valid: () -> Boolean,queued: Boolean = false): Evidence {
        val watch = row.getJSONObject("watch")
        val plan = route(row,background)
        val expected = watch.getJSONObject("packages")
        val runner = WhaleNativeAgentEngine(app).navigator(control,valid)
        check(valid())
        runner.run(plan,watch.getString("question"),expected,row.optJSONObject("link")?.optString("quote").orEmpty(),background,queued)
        val report = requireNotNull(runner.verifiedReport)
        val binding = requireNotNull(runner.binding)
        val actual = binding.getJSONObject("packages")
        check(valid() && binding.getString("displayMode") == plan.getString("surface"))
        check(actual.length() > 0 && actual.length() == expected.length() &&
            actual.keys().asSequence().all { actual.getString(it) == expected.getString(it) })
        check(report.length in 1..10000 && !CompanionStore.sensitive(report))
        return Evidence(report,JSONObject().put("apps",actual.keys().asSequence().map { actual.getString(it) }.distinct().count())
            .put("checkedAt",System.currentTimeMillis()))
    }
}
