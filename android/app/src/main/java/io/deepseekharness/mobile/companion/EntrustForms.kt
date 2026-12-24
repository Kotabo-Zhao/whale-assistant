package io.deepseekharness.mobile.companion

import io.deepseekharness.mobile.accessibility.PageContinuity
import io.deepseekharness.mobile.accessibility.PageContinuity.ReadFailure
import android.content.Context
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.AccessibilityAutomationPolicy
import io.deepseekharness.mobile.accessibility.AccessibilityAutomationStore
import io.deepseekharness.mobile.accessibility.DeepSeekAccessibilityService
import io.deepseekharness.mobile.virtualscreen.VirtualScreenService
import io.deepseekharness.mobile.runtime.RuntimeFailure
import org.json.JSONArray
import org.json.JSONObject

/** One foreground run owns the page handles and source references. Never use the system clipboard. */
internal class EntrustForms(private val app: Context, private val run: EntrustExecution,
                            private val choose: (String,List<String>,Boolean) -> Int?,
                            private val cancelled: () -> Boolean) {
    private val transfer = run.transfer?.let { ForegroundTransfer(app,run,it,::guard) }
    fun transferHint() = transfer?.hint().orEmpty()
    private val experience = run.experience(app)
    private val trail = mutableListOf<List<EntrustExperience.Choice>>()
    private val provenance = mutableMapOf<String,List<EntrustExperience.Choice>>()
    private val used = mutableSetOf<EntrustExperience.Choice>()
    private var binding: Pair<String,String>? = null
    private var surface = ""
    fun preferences() = experience.profile()
    fun available(): List<String> = buildList {
        if (run.lookups != null) add("collect")
        addAll(listOf("organize","draft"))
        if ((run.formApps?.length() ?: 0) > 0) addAll(listOf("inspect","seek","enter","forward","backward","return"))
        if (run.hasDestination()) addAll(listOf("fill","append","apply"))
    }

    private fun promote(choices: List<EntrustExperience.Choice>) {
        experience.recordAll(choices)
        used.addAll(choices)
    }

    private fun routeChoice(raw: String,entry: String) =
        experience.choice("entry",JSONArray(listOf(surface,entries(raw).sorted())).toString(),entry)

    private fun resolve(goal: String,labels: List<String>): Int? {
        val choices = labels.map { experience.choice("seek",surface+goal,it) }
        val learned = experience.scores(choices)
        val candidate = learned.indices.singleOrNull { learned[it].trusted }
        return candidate ?: choose(goal,labels,false)
    }

    private val ticket = DeviceControlState.admissionVersion()
    private val values = mutableMapOf<String,String>()
    private var collected: JSONArray? = null
    private var revision = 0
    private var page: JSONObject? = null
    private var navigation: String? = null
    private var active = app.packageName
    private var label = ""
    private val apps = mutableMapOf<String,String>()
    private val visited = mutableSetOf<Pair<String,String>>()
    private val parents = mutableListOf<Pair<String,Set<String>>>()

    private fun seek(goal: String): String = DeepBrowse({ args ->
        guard()
        val command = if (args.has("ref")) "navigationSelect" else "navigationRead"
        service().fastControl(command,args.put("packageName",active).toString()).takeIf { it.ok }?.text
    }, ::resolve,::guard,
        chooseRegion = { labels -> choose(goal,labels,true) }).seek(goal)

    private fun entries(raw: String): Set<String> {
        val items = JSONObject(raw).getJSONArray("items")
        return (0 until items.length()).map { items.getJSONObject(it) }
            .filter { it.optString("kind") == "entry" }.map { it.getString("label") }.toSet()
    }

    private fun guard() {
        check(!cancelled())
        DeviceControlState.checkRoute(ticket)
    }

    private fun inspect(name: String) {
        val names = requireNotNull(run.formApps)
        if ((0 until names.length()).none { names.getString(it) == name }) throw ReadFailure("FORM_SCOPE")
        val pkg = apps.getOrPut(name) {
            val pm = app.packageManager
            AccessibilityAutomationStore.allowedPackages(app).singleOrNull { candidate ->
                candidate != app.packageName && candidate != AccessibilityAutomationPolicy.SELF_PACKAGE &&
                    pm.getLaunchIntentForPackage(candidate)?.resolveActivityInfo(pm,0)?.loadLabel(pm)?.toString() == name
            } ?: throw ReadFailure("FORM_APP_DENIED")
        }
        guard()
        switch(app,active,pkg,::guard)
        if (active != pkg) {
            parents.clear()
            trail.clear()
            binding = null
        }
        val version = app.packageManager.getPackageInfo(pkg,0).lastUpdateTime
        surface = "$pkg/$version/"
        active = pkg
        label = name
    }

    private fun show(snapshot: JSONObject,status: String): JSONObject {
        page = snapshot
        revision++
        val controls = JSONArray()
        val items = snapshot.getJSONArray("items")
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val value = item.getString("value")
            val view = JSONObject().put("ref",i).put("kind",item.getString("kind"))
                .put("label",item.getString("label").ifBlank { item.getString("id").substringAfterLast('/') })
            if (value.isNotBlank() && !CompanionStore.sensitive(value)) {
                view.put("value",value.take(160))
                if (item.getString("kind") != "button") {
                    val key = "$revision.$i"
                    values[key] = value
                    provenance[key] = trail.flatten()
                    view.put("source",key)
                }
            }
            controls.put(view)
        }
        val nav = JSONArray()
        navigation = service().fastControl("navigationRead",
            JSONObject().put("packageName",active).put("browse","read").toString()).takeIf { it.ok }?.text
        navigation?.let {
            val nodes = JSONObject(it).getJSONArray("items")
            val names = (0 until nodes.length()).map { i -> nodes.getJSONObject(i).optString("label") }
            val context = JSONArray(listOf(surface,entries(it).sorted())).toString()
            val scores = experience.scores(names.map { name -> experience.choice("entry",context,name) })
            val ranked = names.indices.sortedByDescending { i -> if (scores[i].reason.isNotEmpty()) -1.0 else scores[i].value }
            for (i in ranked) {
                val item = nodes.getJSONObject(i)
                val score = scores[i]
                val unique = item.optString("kind") == "entry" && names.count { name -> name == names[i] } == 1
                nav.put(JSONObject().apply {
                    if (unique && score.trusted) put("recommended",true)
                    if (unique && score.reason.isNotBlank()) put("failed",score.reason)
                }.put("ref","n$i").put("kind",item.getString("kind"))
                    .put("tried",PageContinuity.key(snapshot) to item.optString("label") in visited)
                    .put("label",item.optString("label")).put("forward",item.optBoolean("forward"))
                    .put("backward",item.optBoolean("backward")))
            }
        }
        val suggested = experience.recommendations(experience.mappings(surface,items,run.fieldLabels()))
        for ((source,index) in suggested) {
            if (items.getJSONObject(index).getString("value").isBlank() && run.writable(label))
                controls.getJSONObject(index).put("recommendedSource",source)
        }
        val verified = run.reconcile(snapshot)
        return JSONObject().put("status",status).put("page",revision).put("app",label)
            .put("verifiedRefs",verified).put("unverifiedWrite",run.uncertain)
            .put("canReturn",parents.lastOrNull()?.first == PageContinuity.key(snapshot) && !run.uncertain)
            .put("controls",controls).put("navigation",nav)
    }

    private fun value(a: JSONObject): String {
        require(a.optString("source").isNotBlank() xor a.optString("text").isNotBlank())
        val v = if (a.optString("source").isNotBlank()) (values + run.preparedValues()).getValue(a.getString("source")) else a.getString("text")
        require(!CompanionStore.sensitive(v) && !AccessibilityAutomationPolicy.containsSensitiveText(v))
        return v
    }

    fun perform(args: String,park: (JSONObject,String) -> String): WhaleNativeToolRegistry.ToolOutcome {
        fun outcome(label: String,ok: Boolean,data: JSONObject) =
            WhaleNativeToolRegistry.ToolOutcome(TOOL,label,ok,data.toString(),true)
        return try {
            val a = JSONObject(args)
            val op = a.getString("action")
            guard()
            if (run.importState == "pending" && op != "importLocal")
                return outcome("导入待核实，未进行其他操作",false,JSONObject().put("status","verify_previous")
                    .put("hint","只可用原 importLocal 检查列表一次，不能重新写入或搜索其他页面。"))
            val requests = run.lookups
            if (requests != null && !EntrustMaterials.enabled(app,requests))
                return outcome("资料访问已关闭",false,JSONObject().put("status","source_disabled"))
            if (op == "importLocal" && transfer?.canImport == true) {
                val ok = DeviceControlState.foregroundRoute(ticket) { transfer.importLocal(a.getString("title").trim()) }
                return outcome(if (ok) "已从目标列表读回完整正文" else "导入待核实",ok,
                    JSONObject().put("status",if (ok) "verified" else "verify_previous"))
            }
            if (op == "collect") {
                if (requests == null) return outcome("未指定检索来源",false,JSONObject().put("status","no_scope"))
                val results = collected ?: (if (transfer?.hasPages == true) DeviceControlState.foregroundRoute(ticket) {
                    transfer.collect().also { active = requireNotNull(service().rootInActiveWindow).packageName.toString() }
                }.also { screens ->
                    // Supplement short viewports with public snippets, using only the frozen lookup.
                    val extra = EntrustMaterials.collect(app,requests,experience,::guard)
                    val hits = screens.getJSONObject(0).getJSONArray("hits")
                    val snippets = extra.getJSONObject(0).getJSONArray("hits")
                    for (index in 0 until snippets.length()) hits.put(snippets.getJSONObject(index))
                } else EntrustMaterials.collect(app,requests,experience,::guard)).also { collected = it }
                val refs = EntrustMaterials.values(results)
                values.putAll(refs)
                val missing = EntrustMaterials.missing(results)
                val status = if (refs.isEmpty()) "no_evidence" else if (missing.length() > 0) "partial" else "collected"
                return outcome("已取得 ${refs.size} 条资料",refs.isNotEmpty(),
                    JSONObject().put("status",status).put("missing",missing).put("results",results))
            }
            if (op == "organize") {
                val inputs = a.getJSONArray("parts")
                val arranged = if (a.opt("flexibleOrder") == true) experience.ordered(inputs) else inputs
                val parts = EntrustMaterials.organize(arranged,values + run.preparedValues())
                run.saveDraft(EntrustMaterials.draft(parts),parts)
                promote((0 until inputs.length()).flatMap { provenance[inputs.getJSONObject(it).optString("source")].orEmpty() })
                return outcome("已整理并保存 ${parts.length()} 项内容",true,
                    JSONObject().put("status","prepared").put("fields",parts))
            }
            if (op == "export") {
                val file = run.exportDraft(app)
                return outcome("已保存并核对文件",true,JSONObject().put("status","exported").put("fileName",file))
            }
            if (op == "draft") {
                run.saveDraft(value(a))
                promote(provenance[a.optString("source")].orEmpty())
                return outcome("已保存到原托付",true,JSONObject().put("status","draft_saved"))
            }
            DeviceControlState.foregroundRoute(ticket) {
                guard()
                if (op == "inspect") {
                    inspect(a.getString("app"))
                    return@foregroundRoute outcome("已查看$label",true,show(stable(active,::guard),"observed"))
                }
                val before = page ?: run {
                    if (label.isBlank() || active == app.packageName || op == "commit") throw ReadFailure("FORM_NO_PAGE")
                    return@foregroundRoute outcome("页面已重新读取，请按最新内容定位",false,show(stable(active,::guard),"replan"))
                }
                val current = stable(active,::guard)
                if (a.optInt("page",-1) != revision ||
                    (op == "commit" && before.getString("seal") != current.getString("seal")) ||
                    (op !in setOf("apply","fill","append","commit") && PageContinuity.key(before) != PageContinuity.key(current)))
                    return@foregroundRoute outcome("页面已更新，重新定位",false,show(current,"replan"))
                val ref = a.optString("ref")
                guard()
                if (op == "seek") {
                    val found = try { seek(a.getString("goal")) } catch (_: DeepBrowse.Incomplete) { null }
                    val after = stable(active,::guard)
                    val report = show(after,if (found == null) "alternate_needed" else "located")
                    val hit = found != null && navigation?.let { found in entries(it) } == true
                    binding = found?.takeIf { hit }?.let { a.getString("goal") to it }
                    return@foregroundRoute outcome(if (hit) "已定位入口" else "需换入口查找",hit,report.put("located",found))
                }
                if (op in setOf("enter","forward","backward","return")) {
                    fun relocate() = outcome("入口已更新，重新定位",false,show(current,"replan"))
                    val raw = navigation ?: return@foregroundRoute relocate()
                    val back = op == "return"
                    val parent = parents.lastOrNull()
                    val index = if (back) {
                        check(!run.uncertain && parent?.first == PageContinuity.key(before))
                        -1
                    } else {
                        val i = ref.takeIf { it.startsWith("n") }?.drop(1)?.toIntOrNull()
                            ?: return@foregroundRoute relocate()
                        val item = JSONObject(raw).getJSONArray("items").optJSONObject(i)
                            ?: return@foregroundRoute relocate()
                        if (if (op == "enter") item.optString("kind") != "entry" else !item.optBoolean(op))
                            return@foregroundRoute relocate()
                        i
                    }
                    val seal = PageContinuity.key(before)
                    val command = JSONObject().put("packageName",active).put("expected",raw)
                        .put("browse",when (op) { "enter" -> "open"; "return" -> "back"; else -> op }).put("ref",index)
                    if (op == "enter") {
                        val entry = JSONObject(raw).getJSONArray("items").getJSONObject(index)
                        if (!visited.add(seal to entry.getString("label")))
                            return@foregroundRoute outcome("已尝试过这个入口",false,show(before,"alternate_needed"))
                    }
                    val edge = if (op == "enter") {
                        val name = JSONObject(raw).getJSONArray("items").getJSONObject(index).getString("label")
                        listOfNotNull(routeChoice(raw,name),binding?.takeIf { it.second == name }?.let {
                            experience.choice("seek",surface+it.first,name)
                        })
                    } else emptyList()
                    binding = null
                    if (back) parents.removeAt(parents.lastIndex)
                    val result = service().fastControl("navigationSelect",command.toString())
                    val after = stable(active,::guard)
                    var moved = result.ok && PageContinuity.key(after) != PageContinuity.key(before)
                    if (moved && op == "enter") {
                        parents.add(PageContinuity.key(after) to entries(raw))
                        trail.add(edge)
                    } else if (!moved && result.ok) experience.recordAll(edge,"no_change")
                    if (back && moved && trail.isNotEmpty()) {
                        val abandoned = trail.removeAt(trail.lastIndex)
                        if (abandoned.none { it in used })
                            experience.recordAll(abandoned,"returned")
                    }
                    val report = show(after,if (moved) "observed" else "replan")
                    if (back && moved) {
                        moved = navigation?.let { entries(it).intersect(requireNotNull(parent).second).isNotEmpty() } == true
                        if (!moved) { parents.clear(); trail.clear(); report.put("status","replan").put("canReturn",false) }
                    }
                    return@foregroundRoute outcome(if (moved) "已核对新页面" else "未确认页面变化",moved,report)
                }
                require(run.writable(label))
                if (run.uncertain) {
                    run.reconcile(current)
                    if (run.uncertain) return@foregroundRoute outcome("上一项写入未能核实",false,show(current,"verify_previous"))
                }
                if (op == "commit") {
                    val field = before.getJSONArray("items").getJSONObject(ref.toInt())
                    val command = JSONObject().put("packageName",active).put("seal",before.getString("seal")).put("ref",ref.toInt())
                    require(field.getString("kind") == "button" && run.canCommit(before.getString("seal")))
                    val button = field.getString("value").ifBlank { field.getString("label") }
                    require(button.length in 1..80 && !CompanionStore.sensitive(button))
                    val preview = fields(before).filterNot { CompanionStore.sensitive(it) }.joinToString(" · ").take(90)
                    val summary = "在「$label」点击「$button」" + if (preview.isBlank()) "" else " · $preview"
                    val remaining = a.optString("remaining").trim()
                    if (remaining.length in 2..300 && !CompanionStore.sensitive(remaining))
                        command.put("remaining",remaining)
                    command.put("task",run.id).put("attempt",run.attempt).put("ticket",ticket)
                    switch(app,active,app.packageName,::guard)
                    val id = park(command,summary)
                    return@foregroundRoute outcome("等待确认",true,JSONObject().put("status","awaiting_approval")
                        .put("approvalId",id).put("summary",summary))
                }
                require(op in setOf("fill","append","apply"))
                val assignments = if (op == "apply") a.getJSONArray("assignments") else JSONArray().put(a)
                val prepared = run.preparedValues()
                val items = before.getJSONArray("items")
                val options = experience.mappings(surface,items,run.fieldLabels())
                val recommended = experience.recommendations(options)
                val learned = mutableMapOf<Int,EntrustExperience.Choice>()
                for (i in 0 until assignments.length()) {
                    val request = assignments.getJSONObject(i)
                    val source = request.optString("source")
                    if (op == "apply" && request.optString("ref").isBlank()) {
                        val auto = recommended[source]
                        if (auto == null || items.getJSONObject(auto).getString("value").isNotBlank())
                            return@foregroundRoute outcome("需根据当前页面重新匹配字段",false,show(current,"explicit_ref_needed"))
                        request.put("ref",auto)
                    }
                    val index = request.optInt("ref",-1)
                    if (op != "append") options[source to index]?.let { learned[index] = it }
                }
                val targets = targets(before,assignments,op == "append") { item ->
                    if (op == "apply") prepared.getValue(item.getString("source")) else value(item)
                }
                var snapshot = current
                var complete = 0
                for ((index,target) in targets) {
                    val mapped = EntrustRecovery.bind(before,snapshot,targets,complete)?.get(index) ?: break
                    val old = snapshot.getJSONArray("items").getJSONObject(mapped).getString("value")
                    if (old != target) {
                        val command = JSONObject().put("packageName",active).put("seal",snapshot.getString("seal"))
                            .put("readSeal",PageContinuity.key(snapshot)).put("ref",mapped).put("text",target)
                        val mark = EntrustRecovery.mark(snapshot,mapped,target,label)
                        guard()
                        parents.clear()
                        run.beforeWrite(mark)
                        for (attempt in 0..1) {
                            guard()
                            val result = service().fastControl("formWrite",command.toString())
                            val rejected = result.ok && !JSONObject(result.text).getBoolean("accepted")
                            if (!result.ok || rejected) run.rejected()
                            val after = stable(active,::guard)
                            val unchanged = after.getString("seal") == snapshot.getString("seal")
                            snapshot = after
                            run.reconcile(after)
                            if (!rejected || !unchanged || attempt == 1) break
                            run.beforeWrite(mark)
                        }
                        if (run.uncertain || EntrustRecovery.observed(snapshot,mark) == null) break
                    }
                    complete++
                }
                val ok = complete == targets.size && EntrustRecovery.bind(before,snapshot,targets,complete) != null
                for ((index,choice) in learned) {
                    val mark = EntrustRecovery.mark(before,index,targets.getValue(index),label)
                    if (EntrustRecovery.observed(snapshot,mark) != null) experience.record(choice)
                    else if (index == targets.keys.elementAtOrNull(complete))
                        experience.record(choice,if (run.uncertain) "readback_mismatch" else "field_changed")
                }
                if (ok) {
                    promote(trail.flatten())
                    promote((0 until assignments.length()).flatMap { provenance[assignments.getJSONObject(it).optString("source")].orEmpty() })
                }
                val matched = targets.count { (index,target) ->
                    EntrustRecovery.observed(snapshot,EntrustRecovery.mark(before,index,target,label)) != null
                }
                outcome(if (ok) "已核对 $matched 项填写内容" else "已核对 $matched 项，需重新定位其余字段",ok,
                    show(snapshot,if (ok) "verified" else "replan").put("matched",matched).put("requested",targets.size))
            }
        } catch (error: Exception) {
            if (transfer != null && app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                android.util.Log.d("TransferTrace","${error.javaClass.simpleName} ${error.stackTrace.take(3)}")
            page = null
            navigation = null
            val code = when (error) {
                is ReadFailure -> error.reason
                is RuntimeFailure -> error.code
                else -> "FORM_STEP"
            }
            val reason = if (run.uncertain) "VERIFY_WRITE" else code
            val message = failureMessage(reason)
            outcome(message,false,JSONObject().put("status",if (run.uncertain) "verify_previous" else "inspect_again")
                .put("reason",reason).put("hint",message + " 不得重放未核实的写入、改用坐标或重复相同请求。"))
        }
    }

    companion object {
        fun failureMessage(reason: String) = when (reason) {
            "DEVICE_CONTROL_BUSY" -> "另一项任务正在操作手机，请等它结束。"
            "DEVICE_CONTROL_PAUSED" -> "手机操作已暂停，请先恢复。"
            "FORM_PERMISSION" -> "请在系统无障碍设置中开启鲸鱼助手。"
            "FORM_LOCKED" -> "请先点亮屏幕并解锁。"
            "FORM_SCOPE" -> "这次托付没有指定该应用，请说明应用全名。"
            "FORM_APP_DENIED" -> "请在允许的应用中选中目标应用，并核对应用全名。"
            "FORM_FOREGROUND" -> "目标应用不在前台，请切回要操作的页面。"
            "FORM_LAUNCH" -> "没能打开目标应用，请手动打开后继续。"
            "FORM_NO_PAGE" -> "还没有可用的页面，请先查看目标应用。"
            "FORM_TOO_LARGE" -> "当前页面内容太多，请先打开具体的填写页。"
            "ACCESSIBILITY_SENSITIVE_WINDOW", "FORM_RESTRICTED" -> "这页有受保护的内容，请手动完成这一步。"
            "ACCESSIBILITY_WINDOW_UNAVAILABLE" -> "暂时读不到当前窗口，请确认应用已打开。"
            "ACCESSIBILITY_WINDOW_INCOMPLETE" -> "页面没有读完整，请等加载结束后继续。"
            "FORM_UNSTABLE" -> "页面还在变化，请等加载完成或关闭弹窗后继续。"
            "VERIFY_WRITE" -> "上一项填写结果还没确认，请检查原页面，我不会重复填写。"
            else -> "这一步没完成，请核对当前页面和要操作的项目。"
        }

        const val TOOL = "whale_form"
        fun targetsAllowed(names: JSONArray,targets: JSONArray): Boolean {
            val allowed = (0 until names.length()).map { names.opt(it) as? String }.filterNotNull()
            return targets.length() <= names.length() &&
                (0 until targets.length()).all { targets.opt(it) is String && targets.getString(it) in allowed }
        }

        fun authorized(names: JSONArray,message: String) = names.length() in 1..8 &&
            (0 until names.length()).all { i -> (names.opt(i) as? String)?.let {
                it.isNotBlank() && it.length <= 60 && message.contains(it)
            } == true }

        fun targets(page: JSONObject,inputs: JSONArray,append: Boolean,
                    resolve: (JSONObject) -> String): Map<Int,String> {
            require(inputs.length() in 1..16)
            val targets = linkedMapOf<Int,String>()
            for (i in 0 until inputs.length()) {
                val item = inputs.getJSONObject(i)
                val index = item.optString("ref").toInt()
                val field = page.getJSONArray("items").getJSONObject(index)
                require(field.getString("kind") == "field" && index !in targets)
                val old = field.getString("value")
                val input = resolve(item)
                val value = if (!append) input else if (old.endsWith(input)) old else old + input
                require(input.isNotBlank() && value.length in 1..AccessibilityAutomationPolicy.MAX_INPUT_CHARS &&
                    !AccessibilityAutomationPolicy.containsSensitiveText(value) && !CompanionStore.sensitive(value))
                targets[index] = value
            }
            return targets
        }

        // Earlier edits may rebuild the form or populate dependent fields. Stop before overwriting them.
        fun compatible(before: JSONObject,after: JSONObject,targets: Map<Int,String>,completed: Int): Boolean {
            val original = before.getJSONArray("items")
            val current = after.getJSONArray("items")
            return targets.entries.withIndex().all { (i,entry) ->
                val field = original.getJSONObject(entry.key)
                val now = current.optJSONObject(entry.key) ?: return@all false
                val expected = if (i < completed) entry.value else field.getString("value")
                field.getString("path") == now.optString("path") && field.optString("label") == now.optString("label") &&
                    verified(before,after,entry.key,expected)
            }
        }

        fun verified(before: JSONObject,after: JSONObject,ref: Int,target: String): Boolean {
            if (before.getString("packageName") != after.getString("packageName") ||
                before.getInt("window") != after.getInt("window")) return false
            val field = before.getJSONArray("items").getJSONObject(ref)
            val items = after.getJSONArray("items")
            val match = (0 until items.length()).map { items.getJSONObject(it) }.singleOrNull { item ->
                item.getString("kind") == "field" && listOf("id","path","class").all { item.getString(it) == field.getString(it) }
            }
            return match?.getString("value") == target
        }

        private fun fields(page: JSONObject): List<String> = items(page).filter { it.getString("kind") == "field" }
            .map { it.getString("value") }.filter(String::isNotBlank)

        private fun items(page: JSONObject): List<JSONObject> {
            val a = page.getJSONArray("items")
            return (0 until a.length()).map { a.getJSONObject(it) }
        }

        // This proves a visible transition only. It does not attest server-side delivery.
        fun reflected(before: JSONObject,after: JSONObject): Boolean {
            if (before.getString("packageName") != after.getString("packageName")) return false
            fun visible(page: JSONObject) = items(page).filter { it.getString("kind") == "text" }
                .map { it.getString("value") }.toSet()
            val values = fields(before)
            val added = visible(after) - visible(before)
            return values.isNotEmpty() && values.all { it in added } && fields(after).none { it in values }
        }

        fun approve(app: Context,pending: WhaleApprovalGate.Pending): WhaleNativeToolRegistry.ToolOutcome {
            val failure = "原表单已变化或不可用，未点击。"
            var dispatched = false
            var confirmed = false
            var checkedFields = emptyList<String>()
            var resume = false
            var continuation: String? = null
            val command = JSONObject(pending.argsJson)
            if (command.has("queuedTask")) return EntrustWork.authorize(app,pending)
            val pkg = command.getString("packageName")
            val ticket = command.getLong("ticket")
            val prefs = app.getSharedPreferences("whale_entrust_v1",0)
            fun task(rows: JSONArray): JSONObject {
                val row = (0 until rows.length()).map { rows.getJSONObject(it) }.single {
                    it.optString("id") == command.getString("task") && it.optString("state") == "open"
                }
                val run = row.getJSONObject("execution")
                check(run.getString("state") == "approval" && run.optString("formApproval") == pending.id &&
                    run.getInt("attempt") == command.getInt("attempt"))
                return run
            }
            fun guard() {
                DeviceControlState.checkRoute(ticket)
                task(JSONArray(prefs.getString(pending.sessionId,"[]")))
            }
            runCatching {
                DeviceControlState.foregroundRoute(ticket) {
                    switch(app,app.packageName,pkg,::guard)
                    val before = stable(pkg,::guard)
                    check(before.getString("seal") == command.getString("seal"))
                    guard()
                    dispatched = true
                    val receipt = service().fastControl("formApprovedClick",command.toString())
                    if (receipt.ok && JSONObject(receipt.text).getBoolean("accepted")) {
                        repeat(3) {
                            val after = stable(pkg,::guard)
                            if (reflected(before,after)) {
                                confirmed = true
                                checkedFields = fields(before)
                                if (command.has("remaining")) {
                                    switch(app,pkg,app.packageName,::guard)
                                    resume = true
                                }
                                return@foregroundRoute
                            }
                        }
                    }
                }
            }
            val message = when {
                confirmed -> "已按确认操作，页面已显示填写的内容。"
                dispatched -> "已尝试操作，但没有取得充分的结果证据，未重复点击。"
                else -> failure
            }
            synchronized(EntrustEngine.busy) {
                runCatching {
                    val rows = JSONArray(prefs.getString(pending.sessionId,"[]"))
                    val run = task(rows)
                    run.put("state",if (confirmed) "reported" else "waiting").put("result",message)
                    if (dispatched) run.put("lastFormSubmission",command.getString("seal"))
                    if (confirmed && command.has("remaining")) {
                        run.put("remaining",command.getString("remaining")).put("state","waiting")
                        if (resume) run.put("continuation",pending.id)
                    }
                    run.remove("formApproval")
                    run.getJSONArray("steps").put(JSONObject().put("tool",TOOL).put("label",message).put("ok",confirmed))
                    check(prefs.edit().putString(pending.sessionId,rows.toString()).commit())
                    if (resume) continuation = command.getString("task").take(8)+" "+pending.id
                    if (confirmed) {
                        val row = (0 until rows.length()).map { rows.getJSONObject(it) }
                            .single { it.getString("id") == command.getString("task") }
                        val organized = run.optJSONArray("fields") ?: JSONArray()
                        EntrustExperience.approvedLayout(organized,checkedFields)?.let {
                            EntrustExperience.forRow(app,row).layoutFeedback(it,true)
                        }
                    }
                }
            }
            return WhaleNativeToolRegistry.ToolOutcome(TOOL,message,confirmed,
                JSONObject().put("dispatched",dispatched).put("reflected",confirmed)
                    .put("continuation",continuation).toString(),dispatched)
        }

        private fun service() = DeepSeekAccessibilityService.current() ?: throw ReadFailure("FORM_PERMISSION")
        private fun switch(app: Context,from: String,to: String,guard: () -> Unit) {
            guard()
            var foreground = service().rootInActiveWindow?.packageName?.toString()
            // A missing root during an activity transition is not evidence of another app.
            for (attempt in 1..4) {
                if (foreground != null || service().isLockedOrScreenOff()) break
                Thread.sleep(100)
                guard()
                foreground = service().rootInActiveWindow?.packageName?.toString()
            }
            if (service().isLockedOrScreenOff()) throw ReadFailure("FORM_LOCKED")
            if (foreground !in setOf(from,to)) throw ReadFailure("FORM_FOREGROUND")
            check(to == app.packageName || to in AccessibilityAutomationStore.allowedPackages(app) &&
                VirtualScreenService.current?.state()?.optString("packageName") != to)
            if (foreground == to) return
            val args = JSONObject().put("packageName",to).toString()
            if (!WhaleNativeToolRegistry(app).execute("whale_phone_launch",args).ok) throw ReadFailure("FORM_LAUNCH")
            repeat(20) {
                Thread.sleep(125)
                guard()
                val now = service().rootInActiveWindow?.packageName?.toString()
                if (now == to) return
                if (now != null && now != from) throw ReadFailure("FORM_FOREGROUND")
            }
            throw ReadFailure("FORM_LAUNCH")
        }

        private fun stable(pkg: String,guard: () -> Unit): JSONObject {
            val args = JSONObject().put("packageName",pkg).toString()
            return PageContinuity.awaitStable(guard) { service().fastControl("formRead",args) }
        }
    }
}
