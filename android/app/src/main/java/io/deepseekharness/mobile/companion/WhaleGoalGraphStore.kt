package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 持久化目标账本（Goal Ledger / Persistent Goal Graph v2）。
 *
 * 对标 Muse 的目标驱动自主推进能力（纯本地化运行）：
 * - 跨会话、跨天追踪用户的长期目标、里程碑完成度（progressPct）、截止时间、关联主题与自主权限档位；
 * - 支持记录阶段推进笔记、一键勾选完成子任务，并生成早晚目标简报（已完成什么 + 今日待你拍板什么）。
 */
internal object WhaleGoalGraphStore {
    private const val PREFS = "whale_goal_graph_v1"
    private const val KEY_GOALS = "goals_json"
    private const val MAX_GOALS = 30
    /** 除安全/人工强制阻塞外，连续 3 轮仍无法推进才允许转 blocked（源自 MiniMax goal/continuation.ts）。 */
    const val BLOCKED_AUDIT_THRESHOLD = 3

    data class Goal(
        val id: String,
        val title: String,
        val status: String, // active | blocked | completed | paused
        val nextAction: String,
        val subTasks: List<String>,
        val blockers: String,
        val updatedAt: Long,
        val completedSubTasks: List<String> = emptyList(),
        val targetDate: String = "",
        val linkedTopics: List<String> = emptyList(),
        val autonomyLevel: String = "ask_first", // ask_first | auto_prep
        val lastProgressNote: String = "",
        val lastReviewedAt: Long = 0L,
        val consecutiveBlockedAttempts: Int = 0,
    ) {
        val progressPct: Int
            get() {
                if (status == "completed") return 100
                if (subTasks.isEmpty()) return if (lastProgressNote.isNotBlank()) 25 else 0
                val done = subTasks.count { st -> completedSubTasks.any { it.equals(st, ignoreCase = true) } }
                return ((done * 100.0) / subTasks.size).toInt().coerceIn(0, 99)
            }

        fun json(): JSONObject = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("status", status)
            .put("nextAction", nextAction)
            .put("subTasks", JSONArray(subTasks))
            .put("completedSubTasks", JSONArray(completedSubTasks))
            .put("progressPct", progressPct)
            .put("blockers", blockers)
            .put("targetDate", targetDate)
            .put("linkedTopics", JSONArray(linkedTopics))
            .put("autonomyLevel", autonomyLevel)
            .put("lastProgressNote", lastProgressNote)
            .put("lastReviewedAt", lastReviewedAt)
            .put("consecutiveBlockedAttempts", consecutiveBlockedAttempts)
            .put("updatedAt", updatedAt)

        companion object {
            private fun readStringList(arr: JSONArray?): List<String> {
                if (arr == null) return emptyList()
                val out = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) out.add(s)
                }
                return out
            }

            fun fromJson(obj: JSONObject): Goal? {
                val id = obj.optString("id").trim()
                val title = obj.optString("title").trim()
                if (id.isEmpty() || title.isEmpty()) return null
                return Goal(
                    id = id,
                    title = title,
                    status = obj.optString("status", "active").ifBlank { "active" },
                    nextAction = obj.optString("nextAction", "").trim(),
                    subTasks = readStringList(obj.optJSONArray("subTasks")),
                    blockers = obj.optString("blockers", "").trim(),
                    updatedAt = obj.optLong("updatedAt", 0L),
                    completedSubTasks = readStringList(obj.optJSONArray("completedSubTasks")),
                    targetDate = obj.optString("targetDate", "").trim(),
                    linkedTopics = readStringList(obj.optJSONArray("linkedTopics")),
                    autonomyLevel = obj.optString("autonomyLevel", "ask_first").ifBlank { "ask_first" },
                    lastProgressNote = obj.optString("lastProgressNote", "").trim(),
                    lastReviewedAt = obj.optLong("lastReviewedAt", 0L),
                    consecutiveBlockedAttempts = obj.optInt("consecutiveBlockedAttempts", 0).coerceAtLeast(0),
                )
            }
        }
    }

    @Synchronized
    fun list(context: Context, includeCompleted: Boolean = false): List<Goal> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_GOALS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Goal>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i)?.let(Goal::fromJson) ?: continue
            if (includeCompleted || g.status != "completed") out.add(g)
        }
        return out.sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun create(
        context: Context,
        title: String,
        nextAction: String = "",
        subTasks: List<String> = emptyList(),
        blockers: String = "",
        targetDate: String = "",
        linkedTopics: List<String> = emptyList(),
        autonomyLevel: String = "ask_first",
    ): Goal {
        val cleanTitle = title.trim().take(80)
        require(cleanTitle.isNotEmpty()) { "目标标题不能为空" }
        val all = list(context, includeCompleted = true).toMutableList()
        val existing = all.indexOfFirst { it.title.equals(cleanTitle, ignoreCase = true) && it.status != "completed" }
        val now = System.currentTimeMillis()
        val prev = if (existing >= 0) all[existing] else null
        val cleanAutonomy = if (autonomyLevel.trim().lowercase() == "auto_prep") "auto_prep" else "ask_first"
        val goal = Goal(
            id = prev?.id ?: "goal-${UUID.randomUUID().toString().take(8)}",
            title = cleanTitle,
            status = "active",
            nextAction = nextAction.trim().take(120),
            subTasks = subTasks.map { it.trim().take(80) }.filter(String::isNotEmpty).distinct().take(10),
            blockers = blockers.trim().take(120),
            updatedAt = now,
            completedSubTasks = prev?.completedSubTasks.orEmpty(),
            targetDate = targetDate.trim().take(32).ifBlank { prev?.targetDate.orEmpty() },
            linkedTopics = linkedTopics.map { it.trim().take(32) }.filter(String::isNotEmpty).distinct().take(6)
                .ifEmpty { prev?.linkedTopics.orEmpty() },
            autonomyLevel = cleanAutonomy,
            lastProgressNote = prev?.lastProgressNote.orEmpty(),
            lastReviewedAt = prev?.lastReviewedAt ?: 0L,
        )
        if (existing >= 0) all[existing] = goal else all.add(0, goal)
        saveAll(context, all)
        return goal
    }

    @Synchronized
    fun update(
        context: Context,
        idOrTitle: String,
        status: String? = null,
        nextAction: String? = null,
        subTasks: List<String>? = null,
        blockers: String? = null,
        completeSubTask: String? = null,
        progressNote: String? = null,
        targetDate: String? = null,
        forceBlock: Boolean = false,
    ): Goal? {
        val key = idOrTitle.trim()
        if (key.isEmpty()) return null
        val all = list(context, includeCompleted = true).toMutableList()
        val idx = all.indexOfFirst {
            it.id == key || it.title.equals(key, ignoreCase = true) || it.title.contains(key, ignoreCase = true)
        }
        if (idx < 0) return null
        val prev = all[idx]
        val validStatus = status?.trim()?.lowercase()?.takeIf { it in setOf("active", "blocked", "completed", "paused") }
        val nextSubs = subTasks?.map { it.trim().take(80) }?.filter(String::isNotEmpty)?.distinct()?.take(10) ?: prev.subTasks
        val nextCompleted = prev.completedSubTasks.toMutableList()
        val doneStep = completeSubTask?.trim().orEmpty()
        if (doneStep.isNotEmpty()) {
            val matched = nextSubs.firstOrNull { it.equals(doneStep, ignoreCase = true) || it.contains(doneStep, ignoreCase = true) }
                ?: doneStep.take(80)
            if (nextCompleted.none { it.equals(matched, ignoreCase = true) }) {
                nextCompleted.add(matched)
            }
        }
        val autoComplete = validStatus == null && nextSubs.isNotEmpty() &&
            nextSubs.all { st -> nextCompleted.any { it.equals(st, ignoreCase = true) } }
        val nextBlockedAttempts: Int
        val resolvedStatus: String
        when {
            validStatus == "blocked" -> {
                nextBlockedAttempts = if (forceBlock) BLOCKED_AUDIT_THRESHOLD else prev.consecutiveBlockedAttempts + 1
                resolvedStatus = if (forceBlock || nextBlockedAttempts >= BLOCKED_AUDIT_THRESHOLD) "blocked" else prev.status.ifBlank { "active" }
            }
            validStatus != null -> {
                nextBlockedAttempts = 0
                resolvedStatus = validStatus
            }
            autoComplete -> {
                nextBlockedAttempts = 0
                resolvedStatus = "completed"
            }
            else -> {
                nextBlockedAttempts = if (doneStep.isNotEmpty() || !progressNote.isNullOrBlank()) 0 else prev.consecutiveBlockedAttempts
                resolvedStatus = prev.status
            }
        }
        val now = System.currentTimeMillis()
        val updated = prev.copy(
            status = resolvedStatus,
            nextAction = nextAction?.trim()?.take(120) ?: prev.nextAction,
            subTasks = nextSubs,
            completedSubTasks = nextCompleted,
            blockers = blockers?.trim()?.take(120) ?: prev.blockers,
            targetDate = targetDate?.trim()?.take(32) ?: prev.targetDate,
            lastProgressNote = progressNote?.trim()?.take(160) ?: prev.lastProgressNote,
            lastReviewedAt = if (!progressNote.isNullOrBlank() || doneStep.isNotEmpty()) now else prev.lastReviewedAt,
            consecutiveBlockedAttempts = nextBlockedAttempts,
            updatedAt = now,
        )
        all[idx] = updated
        saveAll(context, all)
        return updated
    }

    /** 生成围绕活跃目标的每日推进简报（已推进什么 + 今日待你拍板什么）。 */
    fun buildDailyGoalBrief(context: Context, maxItems: Int = 3): String {
        val active = list(context, includeCompleted = false).take(maxItems)
        if (active.isEmpty()) return ""
        return buildString {
            append("[活跃长期目标推进简报]\n")
            active.forEachIndexed { idx, g ->
                append("${idx + 1}. ${g.title}（${g.progressPct}%")
                if (g.targetDate.isNotBlank()) append(" · 截止 ${g.targetDate}")
                append(" · ${g.status}）")
                if (g.lastProgressNote.isNotBlank()) append("｜近期进展：${g.lastProgressNote}")
                if (g.nextAction.isNotBlank()) append("｜下一步：${g.nextAction}")
                if (g.blockers.isNotBlank()) append("｜待你拍板/阻塞：${g.blockers}")
                append("\n")
            }
        }.trim()
    }

    fun promptSummary(context: Context, maxItems: Int = 4): String {
        val active = list(context, includeCompleted = false).take(maxItems)
        if (active.isEmpty()) return ""
        return buildString {
            append("[持续目标图] ")
            append(
                active.joinToString("；") { g ->
                    val pct = if (g.subTasks.isNotEmpty()) " ${g.progressPct}%" else ""
                    val next = if (g.nextAction.isNotEmpty()) "→下一步:${g.nextAction}" else ""
                    val blk = if (g.blockers.isNotEmpty()) "(阻塞:${g.blockers})" else ""
                    "${g.title}[${g.status}$pct]$next$blk"
                },
            )
        }
    }

    private fun saveAll(context: Context, goals: List<Goal>) {
        val arr = JSONArray()
        goals.sortedByDescending { it.updatedAt }.take(MAX_GOALS).forEach { arr.put(it.json()) }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GOALS, arr.toString())
            .apply()
    }
}
