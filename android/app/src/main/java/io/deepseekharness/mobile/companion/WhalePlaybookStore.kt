package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * L3 程序性记忆（Procedural Skills / Playbook）存储与自动蒸馏引擎。
 *
 * 对标 Grok Bot 的零配置动态技能沉淀（纯本地化运行）：
 * - 手动规则：用户明确交代的个人工作流偏好；
 * - 自动蒸馏（[distillFromExecution]）：多步工具执行成功并通过验证后，自动提炼「意图触发词 + 经过验证的工具链 + 执行要点」；
 * - 意图召回（[matchRelevant]）：下一次遇到同类任务时直接注入已验证 SOP，减少盲目试错与 Token 消耗。
 */
internal object WhalePlaybookStore {
    private const val PREFS = "whale_playbooks_v1"
    private const val KEY_ITEMS = "playbooks_json"
    private const val MAX_ITEMS = 28

    private val TRIVIAL_TOOLS = setOf(
        "whale_recall",
        "whale_tool_search",
        "whale_worker_status",
        "whale_ui_refresh",
        "whale_emotion_state",
    )

    data class Playbook(
        val id: String,
        val trigger: String,
        val steps: String,
        val updatedAt: Long,
        val toolChain: List<String> = emptyList(),
        val successCount: Int = 1,
        val source: String = "manual", // manual | auto_distilled
        val verified: Boolean = true,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("id", id)
            .put("trigger", trigger)
            .put("steps", steps)
            .put("toolChain", JSONArray(toolChain))
            .put("successCount", successCount)
            .put("source", source)
            .put("verified", verified)
            .put("updatedAt", updatedAt)

        companion object {
            fun fromJson(obj: JSONObject): Playbook? {
                val id = obj.optString("id").trim()
                val trigger = obj.optString("trigger").trim()
                val steps = obj.optString("steps").trim()
                if (id.isEmpty() || trigger.isEmpty() || steps.isEmpty()) return null
                val chain = ArrayList<String>()
                val arr = obj.optJSONArray("toolChain")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().takeIf(String::isNotEmpty)?.let(chain::add)
                    }
                }
                return Playbook(
                    id = id,
                    trigger = trigger,
                    steps = steps,
                    updatedAt = obj.optLong("updatedAt", 0L),
                    toolChain = chain,
                    successCount = obj.optInt("successCount", 1).coerceAtLeast(1),
                    source = obj.optString("source", "manual").ifBlank { "manual" },
                    verified = obj.optBoolean("verified", true),
                )
            }
        }
    }

    @Synchronized
    fun list(context: Context): List<Playbook> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Playbook>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let(Playbook::fromJson)?.let(out::add)
        }
        return out.sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun save(
        context: Context,
        trigger: String,
        steps: String,
        toolChain: List<String> = emptyList(),
        source: String = "manual",
        verified: Boolean = true,
    ): Playbook {
        val cleanTrigger = trigger.trim().take(64)
        val cleanSteps = steps.trim().take(220)
        require(cleanTrigger.isNotEmpty() && cleanSteps.isNotEmpty()) { "触发条件和执行步骤不能为空" }
        val cleanChain = toolChain.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)
        val all = list(context).toMutableList()
        val idx = all.indexOfFirst {
            it.trigger.equals(cleanTrigger, ignoreCase = true) ||
                (cleanChain.size >= 2 && it.toolChain == cleanChain && tokenOverlap(it.trigger, cleanTrigger) >= 0.5)
        }
        val prev = if (idx >= 0) all[idx] else null
        val item = Playbook(
            id = prev?.id ?: "pb-${UUID.randomUUID().toString().take(8)}",
            trigger = prev?.trigger?.takeIf { prev.source == "manual" } ?: cleanTrigger,
            steps = cleanSteps,
            updatedAt = System.currentTimeMillis(),
            toolChain = cleanChain.ifEmpty { prev?.toolChain.orEmpty() },
            successCount = (prev?.successCount ?: 0) + 1,
            source = if (prev?.source == "manual") "manual" else source,
            verified = verified || (prev?.verified == true),
        )
        if (idx >= 0) all[idx] = item else all.add(0, item)
        val arr = JSONArray()
        all.sortedWith(compareByDescending<Playbook> { it.source == "manual" }.thenByDescending { it.successCount }.thenByDescending { it.updatedAt })
            .take(MAX_ITEMS)
            .forEach { arr.put(it.json()) }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
        return item
    }

    /**
     * L3 自动技能蒸馏：
     * 当一次真实多步任务（>= 2 个成功且非平凡工具调用）圆满完成时，自动沉淀可复用的工具链与执行要点。
     */
    fun distillFromExecution(
        context: Context,
        userQuery: String,
        succeededToolNames: List<String>,
        stepLabels: List<String>,
        verified: Boolean = true,
    ): Playbook? {
        val cleanQuery = userQuery.trim().replace(Regex("\\s+"), " ")
        if (cleanQuery.length < 4 || cleanQuery.length > 260) return null
        val meaningfulTools = succeededToolNames
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in TRIVIAL_TOOLS }
        val distinctTools = meaningfulTools.distinct()
        if (distinctTools.size < 2) return null
        val trigger = cleanQuery
            .replace(Regex("^(?:请|帮我|麻烦|给我|你能|可以)+"), "")
            .trim()
            .take(48)
        if (trigger.length < 4) return null
        val flow = distinctTools.take(5).joinToString(" → ")
        val labels = stepLabels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4).joinToString("；")
        val steps = buildString {
            append("优先按已验证工具链执行：").append(flow)
            if (labels.isNotBlank()) append("（要点：").append(labels.take(100)).append("）")
        }
        return runCatching {
            save(
                context = context,
                trigger = trigger,
                steps = steps,
                toolChain = distinctTools.take(6),
                source = "auto_distilled",
                verified = verified,
            )
        }.getOrNull()
    }

    /** 按多词意图重合度 + 成功次数检索最匹配的 L3 程序性技能。 */
    fun matchRelevant(context: Context, userQuery: String, limit: Int = 3): List<Playbook> {
        val q = userQuery.trim()
        if (q.length < 2) return emptyList()
        val all = list(context)
        if (all.isEmpty()) return emptyList()
        return all.mapNotNull { pb ->
            val overlap = tokenOverlap(q, "${pb.trigger} ${pb.steps}")
            if (overlap <= 0.08) return@mapNotNull null
            val score = overlap * 10.0 +
                (if (pb.verified) 1.5 else 0.0) +
                (if (pb.source == "manual") 1.2 else 0.0) +
                kotlin.math.min(pb.successCount, 5) * 0.4
            pb to score
        }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    fun formatMatchedSkillsPrompt(context: Context, userQuery: String, limit: Int = 2): String {
        val matched = matchRelevant(context, userQuery, limit)
        if (matched.isEmpty()) return ""
        return buildString {
            append("[L3 已验证技能经验（可直接复用，少走弯路）]\n")
            matched.forEach { pb ->
                append("- 场景「").append(pb.trigger).append("」（成功 ").append(pb.successCount).append(" 次）：")
                    .append(pb.steps).append("\n")
            }
        }.trim()
    }

    fun promptSummary(context: Context, maxItems: Int = 5): String {
        val items = list(context).take(maxItems)
        if (items.isEmpty()) return ""
        return "[个人习惯与L3技能] " + items.joinToString("；") { pb ->
            val badge = if (pb.source == "auto_distilled") "[L3×${pb.successCount}]" else ""
            "当「${pb.trigger}」时$badge→${pb.steps}"
        }
    }

    internal fun tokenize(text: String): Set<String> {
        val lower = text.lowercase()
        val out = LinkedHashSet<String>()
        Regex("[a-z0-9_]{2,}").findAll(lower).forEach { out.add(it.value) }
        val cjkRuns = Regex("[\\u4e00-\\u9fff]{2,}").findAll(lower).map { it.value }.toList()
        for (run in cjkRuns) {
            if (run.length <= 4) out.add(run)
            for (i in 0 until run.length - 1) {
                out.add(run.substring(i, i + 2))
            }
        }
        return out
    }

    private fun tokenOverlap(a: String, b: String): Double {
        val ta = tokenize(a)
        val tb = tokenize(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.count { it in tb }
        return inter.toDouble() / kotlin.math.min(ta.size, tb.size).coerceAtLeast(1)
    }
}
