package io.deepseekharness.mobile.companion

import android.content.Context
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.AccessibilityAutomationStore
import io.deepseekharness.mobile.accessibility.DeepSeekAccessibilityService
import io.deepseekharness.mobile.virtualscreen.VirtualScreenService
import org.json.JSONArray
import org.json.JSONObject

/** Freeze capabilities before any app content or dependency is observed. One checkpoint per application. */
internal object EntrustDispatch {
    fun resolve(app: Context,label: String): String? {
        val pm = app.packageManager
        return AccessibilityAutomationStore.allowedPackages(app).singleOrNull { pkg ->
            pkg != app.packageName && runCatching {
                pm.getLaunchIntentForPackage(pkg)?.resolveActivityInfo(pm,0)?.loadLabel(pm)?.toString() == label
            }.getOrDefault(false)
        }
    }

    fun bind(input: JSONObject,row: JSONObject,user: String,resolve: (String) -> String?) {
        if (!input.has("operations")) return
        require(!row.has("research"))
        val ops = input.getJSONArray("operations")
        require(ops.length() in 1..8)
        val frozen = JSONArray()
        for (i in 0 until ops.length()) {
            val item = ops.getJSONObject(i)
            val quote = item.getString("quote").trim()
            require(quote.isNotBlank() && user.contains(quote) && row.getString("source").contains(quote))
            val op = JSONObject()
            when (val action = item.getString("action")) {
                "read" -> {
                    val reader = when (item.getString("scope")) {
                        "battery" -> "whale_device_battery"
                        "status" -> "whale_device_status"
                        else -> error("Unsupported read")
                    }
                    op.put("deviceReader",reader)
                }
                "form" -> {
                    val form = EntrustQueuedForm.freeze(item,quote,frozen)
                    val name = form.getString("app")
                    op.put("form",form).put("watch",JSONObject().put("packages",JSONObject().put(name,requireNotNull(resolve(name)))))
                }
                "explore","inspect" -> {
                    val plan = JSONObject().put("action",action).put("surface","virtual").put("readQuote",quote)
                    val label = if (action == "inspect") {
                        val steps = AdaptiveNavigation.parseSteps(item,quote)
                        plan.put("steps",JSONArray(steps.map { (name,goal) ->
                            JSONObject().put("appQuote",name).put("goalQuote",goal)
                        }))
                        steps.map { it.first }.distinct().single()
                    } else {
                        val path = DeepBrowse.Plan.parse(item,quote)
                        plan.put("appQuote",path.app).put("via",JSONArray(path.via))
                            .put("targets",JSONArray(path.targets)).put("inside",JSONArray(path.inside))
                        path.app
                    }
                    val pkg = requireNotNull(resolve(label))
                    op.put("watch",JSONObject().put("plan",plan).put("question",quote)
                        .put("packages",JSONObject().put(label,pkg)))
                }
                else -> error("Unsupported background operation")
            }
            frozen.put(op)
        }
        row.put("operations",frozen).put("review",true)
        if (hasForms(row)) require(!input.has("lookups"))
        if (input.optString("delivery") == "observations" || hasForms(row)) row.put("observationsOnly",true)
    }

    fun hasForms(row: JSONObject): Boolean {
        val steps = row.optJSONArray("operations") ?: return false
        return (0 until steps.length()).any { steps.getJSONObject(it).has("form") }
    }

    fun direct(row: JSONObject): Boolean {
        if (hasForms(row)) return true
        if (!row.optBoolean("observationsOnly") || row.has("lookups") || !row.has("operations")) return false
        val refs = row.optJSONArray("requires") ?: return true
        return (0 until refs.length()).all { refs.getJSONObject(it).getString("when") == "done" }
    }

    fun offline(row: JSONObject): Boolean {
        if (!direct(row) || row.optBoolean("unmetered")) return false
        val ops = row.getJSONArray("operations")
        return (0 until ops.length()).all { ops.getJSONObject(it).has("deviceReader") || ops.getJSONObject(it).has("form") }
    }

    fun delivery(row: JSONObject,work: JSONObject): String {
        require(direct(row))
        val ops = row.getJSONArray("operations")
        val results = work.getJSONArray("observations")
        require(ops.length() > 0 && results.length() == ops.length())
        return (0 until ops.length()).joinToString("\n\n") { i ->
            val result = results.getJSONObject(i)
            val title = ops.getJSONObject(i).optJSONObject("watch")?.getJSONObject("packages")?.keys()?.next()
            val report = result.getString("report")
            require(result.getLong("checkedAt") > 0 && report.isNotBlank())
            val line = if (title == null) report else "$title · $report"
            val limit = 9900 / ops.length()
            if (hasForms(row) && line.length > limit) line.take(limit)+"…" else line
        }.also { require(it.length <= 10000) }
    }

    fun next(row: JSONObject,work: JSONObject?): JSONObject? =
        row.optJSONArray("operations")?.optJSONObject(work?.optInt("completed") ?: 0)

    fun blocked(app: Context,op: JSONObject?): String? {
        val watch = op?.optJSONObject("watch") ?: return null
        val service = DeepSeekAccessibilityService.current() ?: return "等无障碍服务恢复"
        if (service.isLockedOrScreenOff() || CompanionStore(app).inQuietHours()) return "等设备方便时继续"
        if (runCatching { DeviceControlState.checkRoute(DeviceControlState.admissionVersion()) }.isFailure)
            return "等手机空闲后继续"
        val packages = watch.getJSONObject("packages")
        val name = packages.keys().next()
        val pkg = packages.getString(name)
        if (resolve(app,name) != pkg) return "等原应用恢复可用"
        val foreground = service.primaryAppPackage()
        if (foreground == null || foreground == pkg) return "等应用空闲后继续"
        val screen = VirtualScreenService.current
        if (!io.deepseekharness.mobile.shizuku.DeviceShellAccess.enabled(app)) return "等副屏权限恢复"
        if (screen == null) {
            if (foreground != app.packageName || !WhaleAutoHealBridge.isShizukuReady()) return "等副屏就绪"
        } else if (!screen.availableForQueue(pkg)) return "等副屏空闲后继续"
        return null
    }

    fun execute(app: Context,op: JSONObject,control: WhaleNativeAgentEngine.RunControl,valid: () -> Boolean): JSONObject {
        check(valid())
        require(!op.has("form"))
        val result = if (op.has("watch")) {
            val evidence = EntrustOperations.phone(app,op,control,true,valid,queued=true)
            evidence.receipt.put("report",evidence.report)
        } else {
            val text = EntrustOperations.device(app,op,valid)
            JSONObject().put("report",text).put("checkedAt",System.currentTimeMillis())
        }
        check(valid())
        return result
    }

    fun checkpoint(work: JSONObject,index: Int,result: JSONObject) {
        val results = work.optJSONArray("observations") ?: JSONArray()
        require(index == results.length() && index == work.optInt("completed"))
        require(result.getString("report").isNotBlank() && result.getLong("checkedAt") > 0)
        work.put("observations",results.put(result)).put("completed",index+1)
        work.remove("attempts")
        work.remove("retryAt")
    }
}
