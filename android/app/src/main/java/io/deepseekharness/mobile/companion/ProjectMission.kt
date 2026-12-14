package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Text-only project workspace. No tool schema, background dispatch or implicit memory writes. */
internal class ProjectMission(
    context: Context,
    private val execute: ((String, String) -> String)? = null,
) {
    companion object {
        private val busy = AtomicBoolean()
        private val word = Regex("""[\p{L}\p{N}_-]{1,32}""")
        private val command = Regex("""^/(mission|execute|pin|facts|unpin|resume|discard)(?:\s|$)""")
        fun accepts(text: String) = command.containsMatchIn(text)
        const val HELP = "用法：/execute 项目名 检查目标，/mission 项目名 目标，/pin 项目名 字段=值，/facts 项目名，/unpin 项目名 字段，/resume 项目名，/discard 项目名。名称限 1–32 个字母、汉字、数字、下划线或短横线。"
    }

    private val memory = CompanionMemoryStore(context)
    private val checkpoints = context.getSharedPreferences("project_missions_v1", Context.MODE_PRIVATE)

    private fun entries(name: String): Map<String, JSONObject> {
        if (!memory.enabled) return emptyMap()
        val prefix = "[项目:$name] "
        val rows = memory.listForUser()
        val found = sortedMapOf<String, JSONObject>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val text = row.optString("text")
            if (row.optString("source") != "user_edit" || row.optString("status") != "confirmed" ||
                !text.startsWith(prefix) || CompanionStore.sensitive(text)) continue
            val key = text.removePrefix(prefix).substringBefore('=', "")
            if (word.matches(key)) {
                check(found.put(key, row) == null) { "项目字段重复，请先在记忆库中合并" }
            }
        }
        return found
    }

    private fun snapshot(name: String): String {
        val facts = JSONObject()
        entries(name).forEach { (key, row) -> facts.put(key, row.getString("text").substringAfter('=')) }
        return facts.toString()
    }

    fun run(
        message: String,
        stopped: () -> Boolean,
        report: (String) -> Unit,
        infer: (String) -> String,
    ): String {
        val args = message.split(Regex("""\s+"""), limit = 3)
        val action = args.first()
        val name = args.getOrNull(1)?.takeIf(word::matches) ?: return HELP
        val body = args.getOrNull(2).orEmpty().trim()
        if (!busy.compareAndSet(false, true)) return "已有项目推演在运行，请等待完成或先停止。"
        try {
            if (action !in listOf("/pin", "/unpin", "/mission", "/execute") && body.isNotEmpty()) return HELP
            if (action == "/discard") {
                check(checkpoints.edit().remove(name).commit())
                return "已清除「$name」的推演进度，项目记忆不变。"
            }
            if (action in listOf("/pin", "/unpin", "/facts")) {
                if (!memory.enabled) return "长期记忆已关闭。请先在设置中开启。"
                val rows = entries(name)
                if (action == "/facts") return rows.values.joinToString("\n") { it.getString("text") }
                    .ifBlank { "「$name」尚无项目记忆。" }
                val key = body.substringBefore('=')
                if (!word.matches(key)) return HELP
                val row = rows[key]
                if (action == "/unpin") {
                    if (body != key) return HELP
                    if (row == null) return "没有这个字段。"
                    check(memory.deleteForUser(row.getString("id"), row.toString()))
                    return "已从长期记忆删除「$name · $key」。"
                }
                val value = body.substringAfter('=', "").trim()
                if (value.isBlank() || value.length > 240 || value.any { it.isISOControl() }) return HELP
                val text = "[项目:$name] $key=$value"
                if (CompanionStore.sensitive(text)) return "内容可能包含敏感信息，未写入记忆。"
                if (row == null) {
                    if (rows.size >= 12) return "每个项目最多 12 个字段，请先移除旧字段。"
                    check(memory.addForUser(text, "user_edit") == UserMemoryResult.ADDED)
                } else if (row.getString("text") != text) {
                    check(memory.updateForUser(row.getString("id"), row.toString(), text))
                }
                return "已保存「$name · $key」。用 /facts $name 可查看当前约束。"
            }

            if (action == "/execute") {
                return checkNotNull(execute)(body, snapshot(name))
            }
            val resume = action == "/resume"
            if (!resume && body.isEmpty()) return HELP
            if (body.length > 4000) return "推演目标请控制在 4000 个字符内。"
            val saved = checkpoints.getString(name, null)
            if (resume && saved == null) return "「$name」没有待恢复的推演。"
            if (!resume && saved != null) return "已有未完成的推演。用 /resume $name 继续，或用 /discard $name 丢弃后重建。"
            if (!resume && checkpoints.all.size >= 8) return "已有 8 个未完成的项目，请先恢复或清除旧进度。"
            val facts = snapshot(name)
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(facts.toByteArray()).joinToString("") { "%02x".format(it) }
            val state = saved?.let { JSONObject(it) } ?: JSONObject().put("goal", body)
                .put("factsHash", fingerprint).put("outputs", JSONObject())
            if (state.getString("factsHash") != fingerprint) {
                return "项目记忆已变化，旧推演不能继续。请用 /discard $name 清除进度并重新规划。"
            }
            val goal = state.getString("goal")
            fun persist() { check(checkpoints.edit().putString(name, state.toString()).commit()) }
            fun validate() {
                if (stopped()) throw InterruptedException()
                check(snapshot(name) == facts) { "项目记忆已变化" }
            }
            fun ask(prompt: String): String {
                validate()
                val answer = infer(prompt).trim()
                validate()
                check(answer.isNotBlank() && answer.length <= 12000)
                return answer
            }
            try {
                if (!state.has("plan")) {
                    report(if (memory.enabled) "分解目标 · 已载入 ${JSONObject(facts).length()} 条项目约束" else "分解目标 · 长期记忆已关闭")
                    val prompt = MissionPlanner.planPrompt(goal, facts)
                    var raw = ask(prompt)
                    try {
                        MissionPlanner.parse(raw)
                    } catch (_: IllegalArgumentException) {
                        report("依赖校验未通过，重新规划一次")
                        raw = ask(prompt + "\n上次计划无效，请严格遵守 JSON 结构并检查依赖。")
                        MissionPlanner.parse(raw)
                    }
                    state.put("plan", raw)
                    persist()
                }
                val plan = MissionPlanner.parse(state.getString("plan"))
                val results = state.getJSONObject("outputs")
                val prior = linkedMapOf<String, String>()
                for ((i, step) in plan.withIndex()) {
                    validate()
                    val done = results.has(step.id)
                    report("${if (done) "复用" else "执行"} ${i + 1}/${plan.size} · ${step.task}")
                    if (!done) {
                        results.put(step.id, ask(MissionPlanner.stepPrompt(goal, facts, step, prior)))
                        persist()
                    }
                    prior[step.id] = results.getString(step.id)
                }
                report("独立复核 · 逐项检查约束与计算")
                val answer = ask(MissionPlanner.reviewPrompt(goal, facts, plan, prior))
                check(checkpoints.edit().remove(name).commit())
                return answer
            } catch (e: Exception) {
                val reason = when {
                    stopped() -> "已停止"
                    e is IllegalArgumentException -> "计划格式或依赖校验失败"
                    else -> "模型请求或本地保存未完成，请检查密钥、网络和存储"
                }
                return when {
                    snapshot(name) != facts -> "项目记忆已变化，请用 /discard $name 清除旧进度后重新规划。"
                    checkpoints.contains(name) -> "$reason。已保留进度，输入 /resume $name 继续。"
                    else -> "$reason，尚未建立有效计划。"
                }
            }
        } finally {
            busy.set(false)
        }
    }
}
