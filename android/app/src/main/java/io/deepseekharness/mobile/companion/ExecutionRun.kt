package io.deepseekharness.mobile.companion

import org.json.JSONObject
import java.util.UUID

/** The model chooses capabilities. Arguments, verification and retry policy stay local. */
internal class ExecutionRun(
    private val invoke: (String, JSONObject) -> WhaleNativeToolRegistry.ToolOutcome,
    private val stopped: () -> Boolean,
    private val progress: (String) -> Unit,
    private val infer: (String) -> String,
    private val warm: Boolean = false,
    private val remember: (Boolean) -> Unit = {},
    private val returnHome: () -> Boolean = { false },
    private val delay: (Long) -> Unit = { Thread.sleep(it) },
    private val screenRoute: (() -> String) -> String = { it() },
) {
    private class Blocked(val reason: String) : Exception()

    private enum class QuickMode { QUICK, REPORT }

    private enum class QuickScope(val actions: List<String>, val reportGoal: String) {
        STATUS(listOf("status"), "检查手机电量、充电状态和媒体音量，并生成报告"),
        BATTERY(listOf("status"), ""),
        VOLUME(listOf("status"), ""),
        SETTINGS(listOf("settings"), "检查当前应用风格、主题和语言设置，并生成报告"),
        BOTH(listOf("status", "settings"), "检查手机电量、充电状态、媒体音量以及当前应用风格、主题和语言设置，并生成报告"),
    }

    private val verified = linkedMapOf<String, String>()
    private val failures = linkedMapOf<String, String>()
    private var destination = ""

    private fun checkActive() {
        if (stopped() || Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    private fun request(prompt: String): String {
        checkActive()
        val text = infer(prompt).trim()
        checkActive()
        check(text.isNotEmpty() && text.length <= 12000)
        return text
    }

    private fun tool(name: String, args: JSONObject = JSONObject()): JSONObject? {
        checkActive()
        val raw = args.toString()
        val tier = WhaleConversationExperience.riskTier(name, raw)
        if (WhaleConversationExperience.requiresApproval(tier, name, raw)) {
            throw Blocked("需要另行确认，未执行")
        }
        val result = invoke(name, args)
        checkActive()
        if (!result.ok) {
            if (name.startsWith("whale_phone_") && result.label in setOf("系统时钟未加入白名单", "无障碍服务未连接")) {
                throw Blocked(result.label)
            }
            return null
        }
        return runCatching { JSONObject(result.payload) }.getOrNull()
    }

    private fun observe(action: String, silent: Boolean = false): String {
        repeat(2) { attempt ->
            if (attempt > 0) {
                if (!silent) progress("读数无效，重试一次 · $action")
                delay(250)
            }
            if (action == "status") {
                val data = tool("whale_device_status")
                if (data != null && data.optInt("batteryPercent", -1) in 0..100 &&
                    data.optInt("volumePercent", -1) in 0..100 && data.opt("charging") is Boolean) {
                    val power = if (data.getBoolean("charging")) "充电中" else "未充电"
                    val battery = data.getInt("batteryPercent")
                    val volume = data.getInt("volumePercent")
                    return "设备 · 电量 $battery% · $power · 媒体音量 $volume%"
                }
            } else {
                val data = tool("whale_app_settings_get")
                val keys = arrayOf("style", "theme", "language")
                if (data != null && keys.all { (data.opt(it) as? String)?.isNotBlank() == true }) {
                    return listOf("应用", "风格 " + data.getString("style"), "主题 " + data.getString("theme"),
                        "语言 " + data.getString("language")).joinToString(" · ")
                }
            }
        }
        throw Blocked("两次读取均无有效数据")
    }

    private fun clock(target: String): String {
        val pkg = "com.android.deskclock"
        val launched = tool("whale_phone_launch", JSONObject().put("packageName", pkg))
        if (launched?.optString("launched") != pkg) throw Blocked("无法启动系统时钟")
        fun tab(target: String, click: Boolean): JSONObject? {
            val args = JSONObject().put("action", if (click) "clock_select" else "clock_check").put("tab", target)
            return tool("whale_phone_action", args)?.takeIf {
                it.optString("packageName") == pkg && it.optString("tab") == target
            }
        }
        val route = target.split("+")
        progress(if (warm) "复用上次成功的快速观察策略" else "等待时钟界面稳定")
        remember(false)
        val done = ClockRoute.follow(route, warm, { step ->
            val selected = tab(step, false)?.opt("selected") as? Boolean
            if (selected == null) progress("等待目标控件 · $step")
            selected
        }, { step ->
            progress("切换标签 · $step")
            tab(step, true)
        }, delay)
        val trace = done.joinToString(" → ").ifEmpty { "无" }
        if (done != route) throw Blocked("已验证 $trace，无法确认 " + route[done.size])
        checkActive()
        if (route.size > 1 && !returnHome()) throw Blocked("已验证 $trace，未确认返回鲸鱼")
        remember(true)
        return "时钟 · $trace（连续两次确认选中）" + if (route.size > 1) " · 已返回鲸鱼" else ""
    }

    private fun archive(goal: String, facts: String): String {
        val evidence = JSONObject().put("verified", JSONObject(verified)).put("failed", JSONObject(failures))
        val storageClaim = Regex("保存|写入|存档|归档|落盘|草稿|文件|报告状态|回读|sav(ed|ing|e)|archiv|writ(ten|e)|file", RegexOption.IGNORE_CASE)
        val draft = request(ExecutionPlanner.reportPrompt(goal, facts, evidence.toString()))
            .replace("\r\n", "\n").replace('\r', '\n')
            .lineSequence().filterNot { storageClaim.containsMatchIn(it) }
            .joinToString("\n").trim().ifBlank { "详见原生执行记录。" }
        if (draft.length > 2400 || draft.count { it == '\n' } > 270 || '\u0000' in draft) {
            throw Blocked("报告格式或篇幅异常，未写入")
        }
        val report = draft + "\n\n### 原生执行记录\n" + receipt()
        val path = "run-${UUID.randomUUID()}.md"
        val args = JSONObject().put("project", "WhaleReports").put("path", path)
        destination = "WhaleReports/$path"
        tool("whale_code_write", JSONObject(args.toString()).put("content", report))
        val numbered = report.lines().mapIndexed { index, line -> "${index + 1}: $line" }.joinToString("\n")
        repeat(2) {
            if (it > 0) delay(200)
            val read = tool("whale_code_read", args.put("endLine", 300))
            if (read != null && read.optString("path") == path && read.optString("project") == "WhaleReports" &&
                read.optInt("totalLines") == report.lines().size && read.optString("content") == numbered) return draft
        }
        throw Blocked("报告回读不一致，未重复写入")
    }

    private fun receipt() = buildString {
        verified.values.forEach { appendLine("- $it") }
        failures.forEach { (key, value) -> appendLine("- $key 未完成 · $value") }
    }.trimEnd()

    private fun parseQuickDirective(raw: String): Pair<QuickMode, QuickScope>? = when (raw.trim()) {
        "~quick:status" -> QuickMode.QUICK to QuickScope.STATUS
        "~quick:battery" -> QuickMode.QUICK to QuickScope.BATTERY
        "~quick:volume" -> QuickMode.QUICK to QuickScope.VOLUME
        "~quick:settings" -> QuickMode.QUICK to QuickScope.SETTINGS
        "~quick:both" -> QuickMode.QUICK to QuickScope.BOTH
        "~report:status" -> QuickMode.REPORT to QuickScope.STATUS
        "~report:settings" -> QuickMode.REPORT to QuickScope.SETTINGS
        "~report:both" -> QuickMode.REPORT to QuickScope.BOTH
        else -> null
    }

    private fun formatQuickStatus(scope: QuickScope, raw: String): String {
        val match = Regex("""电量 (\d+)% · (充电中|未充电) · 媒体音量 (\d+)%""").find(raw)
        return when (scope) {
            QuickScope.BATTERY -> if (match != null) {
                val pct = match.groupValues[1]
                val state = if (match.groupValues[2] == "充电中") "正在充电" else "未充电"
                "还剩 $pct% 电量，$state。"
            } else {
                "当前手机：${raw.removePrefix("设备 · ").replace(" · ", "，")}。"
            }
            QuickScope.VOLUME -> if (match != null) {
                "媒体音量为 ${match.groupValues[3]}%。"
            } else {
                "当前手机：${raw.removePrefix("设备 · ").replace(" · ", "，")}。"
            }
            else -> "当前手机：${raw.removePrefix("设备 · ").replace(" · ", "，")}。"
        }
    }

    private fun runQuick(scope: QuickScope): String {
        try {
            for (action in scope.actions) {
                try {
                    verified[action] = observe(action, silent = true)
                } catch (e: Blocked) {
                    failures[action] = e.reason
                }
            }
        } catch (_: InterruptedException) {
            return "已停止。"
        } catch (_: Exception) {
            return "暂时无法读取本机信息，请稍后再试。"
        }
        val lines = mutableListOf<String>()
        if ("status" in scope.actions) {
            val ok = verified["status"]
            if (ok != null) {
                lines.add(formatQuickStatus(scope, ok))
            } else {
                lines.add("设备状态暂时没读到有效数据（${failures["status"] ?: "读取失败"}）。")
            }
        }
        if ("settings" in scope.actions) {
            val ok = verified["settings"]
            if (ok != null) {
                lines.add("当前应用设置：${ok.removePrefix("应用 · ").replace(" · ", "，")}。")
            } else {
                lines.add("应用设置暂时没读到有效数据（${failures["settings"] ?: "读取失败"}）。")
            }
        }
        return lines.joinToString("\n")
    }

    fun run(body: String, facts: String): String {
        val directive = parseQuickDirective(body)
        if (directive?.first == QuickMode.QUICK) {
            return runQuick(directive.second)
        }
        val reportScope = directive?.takeIf { it.first == QuickMode.REPORT }?.second
        val effectiveBody = reportScope?.reportGoal ?: body
        val effectiveFacts = if (reportScope != null) "" else facts
        val selector = if (reportScope == null) body.substringBefore(' ') else ""
        val target = if (reportScope == null) {
            selector.removePrefix("@").takeIf { path ->
                val steps = path.split("+")
                selector.startsWith("@") && steps.size in 1..3 &&
                    steps.all { it == "timer" || it == "stopwatch" } && steps.zipWithNext().none { it.first == it.second }
            }
        } else {
            null
        }
        if (reportScope == null && (body.isBlank() || body.length > 4000 || (selector.startsWith("@") && (target == null || selector == body)))) {
            return "用法：/execute 项目名 [@timer 或 @stopwatch] 设备或设置检查目标"
        }
        val allowed = if (reportScope != null) {
            linkedSetOf<String>().apply { addAll(reportScope.actions); add("save") }
        } else {
            linkedSetOf("status", "settings", "save").apply { if (target != null) add("clock") }
        }
        val required = if (reportScope != null) {
            linkedSetOf<String>().apply { addAll(reportScope.actions); add("save") }
        } else {
            linkedSetOf("save").apply { if (target != null) add("clock") }
        }
        var reason = ""
        var draft = ""
        try {
            for (round in 0..2) {
                checkActive()
                progress(if (round == 0) "规划原生操作" else "重新规划 $round/2 · $reason")
                val plan = try {
                    val prompt = ExecutionPlanner.prompt(effectiveBody, effectiveFacts, allowed, required, verified.keys.toList(), reason)
                    ExecutionPlanner.parse(request(prompt), allowed, required).also {
                        require(it.size > 1 || verified.isNotEmpty() || failures.isNotEmpty())
                    }
                } catch (_: IllegalArgumentException) {
                    reason = "计划无效，至少选一个可用的观测动作，再归档"
                    continue
                }
                required.addAll(plan)
                for (action in plan) {
                    checkActive()
                    val label = when (action) {
                        "status" -> "设备读数"
                        "settings" -> "应用设置"
                        "clock" -> "时钟标签"
                        else -> "生成并回读报告"
                    }
                    progress("执行 · $label")
                    allowed.remove(action)
                    required.remove(action)
                    try {
                        when (action) {
                            "clock" -> verified[action] = screenRoute { clock(checkNotNull(target)) }
                            "save" -> draft = archive(effectiveBody, effectiveFacts)
                            else -> verified[action] = observe(action)
                        }
                        progress("已验证 · $label")
                    } catch (e: Blocked) {
                        failures[action] = e.reason
                        reason = "$label · ${e.reason}"
                        progress("未完成 · $reason")
                        break
                    }
                }
                if ("save" !in allowed) break
            }
        } catch (_: InterruptedException) {
            reason = "已停止"
        } catch (_: Exception) {
            reason = "请求或执行中断，请检查模型配置与设备状态"
        }
        return buildString {
            appendLine(if (draft.isEmpty()) "执行未完成 · $reason" else if (failures.isEmpty()) "已执行并验证" else "部分完成，报告已验证")
            appendLine("\n" + receipt())
            if (destination.isNotEmpty()) appendLine("\n${if (draft.isEmpty()) "待核对路径" else "已回读文件"}：`$destination`")
            if (reportScope == null && draft.isNotBlank()) append("\n---\n\n$draft")
        }.trim()
    }
}
