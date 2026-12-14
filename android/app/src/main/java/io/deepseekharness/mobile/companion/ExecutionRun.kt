package io.deepseekharness.mobile.companion

import org.json.JSONObject
import java.util.UUID

/** The model chooses capabilities. Arguments, verification and retry policy stay local. */
internal class ExecutionRun(
    private val invoke: (String, JSONObject) -> WhaleNativeToolRegistry.ToolOutcome,
    private val stopped: () -> Boolean,
    private val progress: (String) -> Unit,
    private val infer: (String) -> String,
    private val delay: (Long) -> Unit = { Thread.sleep(it) },
) {
    private class Blocked(val reason: String) : Exception()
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

    private fun observe(action: String): String {
        repeat(2) { attempt ->
            if (attempt > 0) {
                progress("读数无效，重试一次 · $action")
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
        fun tab(click: Boolean): JSONObject? {
            val args = JSONObject().put("action", if (click) "clock_select" else "clock_check").put("tab", target)
            return tool("whale_phone_action", args)?.takeIf {
                it.optString("packageName") == pkg && it.optString("tab") == target
            }
        }
        var clicked = false
        repeat(6) {
            delay(if (it == 0) 450 else 300)
            val screen = tab(false) ?: return@repeat
            if (screen.optBoolean("selected")) return "时钟 · $target 已选中（已回读前台控件状态）"
            if (!clicked) {
                clicked = true
                tab(true) // A lost acknowledgement is not permission to tap again.
            }
        }
        throw Blocked("未能确认时钟标签，已停止点击")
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

    fun run(body: String, facts: String): String {
        val selector = body.substringBefore(' ')
        val target = when (selector) {
            "@timer" -> "timer"
            "@stopwatch" -> "stopwatch"
            else -> null
        }
        if (body.isBlank() || body.length > 4000 || (selector.startsWith("@") && (target == null || selector == body))) {
            return "用法：/execute 项目名 [@timer 或 @stopwatch] 设备或设置检查目标"
        }
        val allowed = linkedSetOf("status", "settings", "save")
        if (target != null) allowed.add("clock")
        val required = linkedSetOf("save")
        if (target != null) required.add("clock")
        var reason = ""
        var draft = ""
        try {
            for (round in 0..2) {
                checkActive()
                progress(if (round == 0) "规划原生操作" else "重新规划 $round/2 · $reason")
                val plan = try {
                    val prompt = ExecutionPlanner.prompt(body, facts, allowed, required, verified.keys.toList(), reason)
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
                            "clock" -> verified[action] = clock(checkNotNull(target))
                            "save" -> draft = archive(body, facts)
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
            if (draft.isNotBlank()) append("\n---\n\n$draft")
        }.trim()
    }
}
