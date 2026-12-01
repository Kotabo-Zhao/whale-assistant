package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 鲸鱼助手离线「做梦（Dreaming）」记忆整理与体检引擎。
 *
 * 借鉴 Anthropic 2026 论文《The components of agent memory》的四大核心闭环：
 * 1. 对照原始对话日志（[WhaleSharedChatStore]）验证并晋升用户明确纠偏/确认过的规则（verified）；
 * 2. 自动识别高度重复记忆并合并（supersededBy），避免“413 个碎片文件”膨胀；
 * 3. 检测同实体正反冲突（如新约束推翻旧偏好）与长期未用的陈旧条目，输出可一键处理的健康体检报告；
 * 4. 按核心实体/标签聚类，增量生成「一主题一页、逐字保留数字与日期」的 [WhaleTopicWikiStore] 百科档案。
 */
internal object WhaleDreamingEngine {
    private const val PREFS_NAME = "whale-dreaming-v1"
    private const val KEY_AUTO_ENABLED = "auto_dream_enabled"
    private const val KEY_LAST_RUN_MS = "last_run_ms"
    private const val KEY_LAST_TRIGGER = "last_trigger"
    private const val REPORT_FILE = "whale-dreaming-report-v1.json"
    private const val STALE_AGE_MS = 45L * 86_400_000L

    private val NEGATION_CUES = listOf("不要", "不再", "禁止", "别再", "别用", "取消", "改成", "换成了", "已结束", "已完成", "放弃", "不用了")
    private val CONFIRM_CUES = listOf("记住", "以后都", "务必", "必须", "一定", "总是", "习惯", "偏好", "只用", "不要再")

    data class ConflictFinding(
        val olderId: String,
        val newerId: String,
        val olderText: String,
        val newerText: String,
        val sharedTopic: String,
        val reason: String,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("olderId", olderId)
            .put("newerId", newerId)
            .put("olderText", olderText.take(120))
            .put("newerText", newerText.take(120))
            .put("sharedTopic", sharedTopic)
            .put("reason", reason)
    }

    data class DuplicateFinding(
        val keepId: String,
        val dropId: String,
        val keepText: String,
        val dropText: String,
        val similarity: Double,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("keepId", keepId)
            .put("dropId", dropId)
            .put("keepText", keepText.take(120))
            .put("dropText", dropText.take(120))
            .put("similarity", String.format(Locale.US, "%.2f", similarity))
    }

    data class StaleFinding(
        val id: String,
        val text: String,
        val ageDays: Long,
        val reason: String,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("id", id)
            .put("text", text.take(120))
            .put("ageDays", ageDays)
            .put("reason", reason)
    }

    data class DreamAnalysis(
        val activeCount: Int,
        val verifiedCount: Int,
        val autoSupersedeMap: Map<String, String>,
        val autoVerifyIds: Set<String>,
        val conflicts: List<ConflictFinding>,
        val duplicates: List<DuplicateFinding>,
        val staleItems: List<StaleFinding>,
        val wikiPages: List<WhaleTopicWikiStore.WikiPage>,
    )

    private fun bigrams(text: String): Set<String> {
        val norm = text.lowercase(Locale.ROOT).replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）【】《》]+"), "")
        if (norm.length < 2) return if (norm.isEmpty()) emptySet() else setOf(norm)
        return (0 until norm.length - 1).map { norm.substring(it, it + 2) }.toSet()
    }

    internal fun jaccardSimilarity(a: String, b: String): Double {
        val sa = bigrams(a)
        val sb = bigrams(b)
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.intersect(sb).size.toDouble()
        val union = sa.union(sb).size.toDouble()
        return if (union <= 0.0) 0.0 else inter / union
    }

    private fun tagsOf(row: JSONObject): List<String> {
        val arr = row.optJSONArray("tags") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.length >= 2 }?.let(::add)
            }
        }
    }

    private fun hasNegation(text: String): Boolean = NEGATION_CUES.any { text.contains(it) }

    /** 纯函数核心分析逻辑，便于 JUnit 全覆盖回归测试。 */
    internal fun analyze(
        rawMemories: List<JSONObject>,
        transcripts: List<JSONObject>,
        nowMs: Long = System.currentTimeMillis(),
    ): DreamAnalysis {
        val enriched = rawMemories
            .map { WhaleMemoryTaxonomy.enrichRow(JSONObject(it.toString())) }
            .filterNot { WhaleMemoryTaxonomy.isExpiredOrSuperseded(it, nowMs) }

        val userTurns = transcripts
            .filter { it.optString("role") == "user" }
            .map { it.optString("text", "").trim() }
            .filter { it.isNotEmpty() }

        val autoSupersede = LinkedHashMap<String, String>()
        val autoVerify = LinkedHashSet<String>()
        val duplicates = ArrayList<DuplicateFinding>()
        val conflicts = ArrayList<ConflictFinding>()
        val staleItems = ArrayList<StaleFinding>()

        // 1. 对照原始对话日志，将用户显式确认/纠偏过的记忆晋升为 verified
        for (row in enriched) {
            val id = row.optString("id")
            val text = row.optString("text", "")
            val ver = row.optString("verification", "unverified")
            if (ver == "verified") continue
            val tags = tagsOf(row)
            val confirmedInTranscript = userTurns.any { turn ->
                CONFIRM_CUES.any { turn.contains(it) } &&
                    (jaccardSimilarity(turn, text) >= 0.32 || (tags.isNotEmpty() && tags.any { turn.contains(it, ignoreCase = true) }))
            }
            if (confirmedInTranscript) {
                autoVerify.add(id)
                row.put("verification", WhaleMemoryTaxonomy.Verification.VERIFIED.key)
            }
        }

        // 2. 同类高相似重复检测 + 正反冲突检测
        val sorted = enriched.sortedByDescending { row ->
            val vBoost = if (row.optString("verification") == "verified") 1_000_000_000L else 0L
            val pBoost = if (row.optBoolean("pinned", false)) 2_000_000_000L else 0L
            pBoost + vBoost + row.optInt("salience", 3) * 10_000_000L + (row.optLong("updatedAt", row.optLong("createdAt", 0L)) / 1000L)
        }

        val droppedIds = HashSet<String>()
        for (i in sorted.indices) {
            val a = sorted[i]
            val idA = a.optString("id")
            if (idA in droppedIds) continue
            val textA = a.optString("text", "")
            val catA = a.optString("category")
            val tagsA = tagsOf(a).map { it.lowercase(Locale.ROOT) }.toSet()
            val timeA = a.optLong("updatedAt", a.optLong("createdAt", nowMs))

            for (j in i + 1 until sorted.size) {
                val b = sorted[j]
                val idB = b.optString("id")
                if (idB in droppedIds) continue
                val textB = b.optString("text", "")
                val catB = b.optString("category")
                val sim = jaccardSimilarity(textA, textB)
                if (catA == catB && sim >= 0.72) {
                    // 高重复：保留优先级更高的 a，把 b 标为被替代
                    droppedIds.add(idB)
                    autoSupersede[idB] = idA
                    duplicates.add(DuplicateFinding(idA, idB, textA, textB, sim))
                    continue
                }

                // 冲突检测：共享至少 1 个高辨识度标签，且一条含否定/变更信号、另一条不含
                val tagsB = tagsOf(b).map { it.lowercase(Locale.ROOT) }.toSet()
                val shared = tagsA.intersect(tagsB).firstOrNull()
                if (shared != null && hasNegation(textA) != hasNegation(textB) && (sim >= 0.12 || shared.length >= 2)) {
                    val timeB = b.optLong("updatedAt", b.optLong("createdAt", nowMs))
                    val (older, newer) = if (timeA <= timeB) a to b else b to a
                    conflicts.add(
                        ConflictFinding(
                            olderId = older.optString("id"),
                            newerId = newer.optString("id"),
                            olderText = older.optString("text"),
                            newerText = newer.optString("text"),
                            sharedTopic = shared,
                            reason = "同主题「$shared」出现规则/状态变更，建议保留较新条目",
                        ),
                    )
                }
            }
        }

        // 3. 陈旧低权重条目巡检（>45 天且未置顶、未验证、低重要度）
        for (row in sorted) {
            val id = row.optString("id")
            if (id in droppedIds) continue
            val pinned = row.optBoolean("pinned", false)
            val salience = row.optInt("salience", 3)
            val ver = row.optString("verification", "unverified")
            val updated = row.optLong("updatedAt", row.optLong("createdAt", nowMs))
            val ageMs = (nowMs - updated).coerceAtLeast(0L)
            if (!pinned && ver != "verified" && salience <= 2 && ageMs >= STALE_AGE_MS) {
                staleItems.add(
                    StaleFinding(
                        id = id,
                        text = row.optString("text", ""),
                        ageDays = ageMs / 86_400_000L,
                        reason = "超过 ${ageMs / 86_400_000L} 天未更新且未验证的低权重条目",
                    ),
                )
            }
        }

        // 4. 增量构建「一主题一页」实体 Wiki（逐字保留原始条目，避免抽象失真）
        val activeKept = sorted.filterNot { it.optString("id") in droppedIds }
        val clusters = LinkedHashMap<String, MutableList<JSONObject>>()
        for (row in activeKept) {
            val primaryTag = tagsOf(row).firstOrNull() ?: row.optString("categoryLabel", "综合")
            clusters.getOrPut(primaryTag) { ArrayList() }.add(row)
        }

        val wikiPages = ArrayList<WhaleTopicWikiStore.WikiPage>()
        for ((topic, items) in clusters) {
            // 至少 2 条相关记忆，或包含置顶/已验证项目与约束条目才成页（防过度碎片化）
            val hasCore = items.any { it.optBoolean("pinned", false) || it.optString("verification") == "verified" }
            if (items.size < 2 && !hasCore) continue
            val slug = topic.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\u4e00-\\u9fa5_-]+"), "-")
                .trim('-')
                .ifBlank { "topic-${wikiPages.size + 1}" }
            val cat = items.first().optString("category", "project")
            val verifiedCnt = items.count { it.optString("verification") == "verified" }
            val allTags = items.flatMap { tagsOf(it) }.distinct().take(6)
            val ids = items.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }
            val summary = items.take(2).joinToString("；") { it.optString("text", "").trim().take(70) }.take(150)
            val md = buildString {
                append("# ").append(topic).append("\n")
                append("> 收录 ").append(items.size).append(" 条记忆（其中已验证 ").append(verifiedCnt).append(" 条）\n\n")
                for (it in items.take(12)) {
                    val mark = if (it.optString("verification") == "verified") "[已验证] " else ""
                    append("- ").append(mark).append(it.optString("text", "").trim()).append("\n")
                }
            }.take(WhaleTopicWikiStore.MAX_MARKDOWN_CHARS)

            wikiPages.add(
                WhaleTopicWikiStore.WikiPage(
                    slug = slug,
                    title = topic,
                    category = cat,
                    summary = summary,
                    markdown = md,
                    tags = allTags,
                    sourceMemoryIds = ids,
                    verifiedCount = verifiedCnt,
                    updatedAtMs = nowMs,
                ),
            )
        }

        val finalVerified = activeKept.count { it.optString("verification") == "verified" }
        return DreamAnalysis(
            activeCount = activeKept.size,
            verifiedCount = finalVerified,
            autoSupersedeMap = autoSupersede,
            autoVerifyIds = autoVerify,
            conflicts = conflicts.take(12),
            duplicates = duplicates.take(12),
            staleItems = staleItems.take(12),
            wikiPages = wikiPages.take(WhaleTopicWikiStore.MAX_PAGES),
        )
    }

    fun isAutoDreamEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_ENABLED, true)

    fun setAutoDreamEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply()
        if (enabled) WhaleDreamingJob.schedule(app) else WhaleDreamingJob.cancel(app)
    }

    private fun reportFile(context: Context): File = File(context.applicationContext.filesDir, REPORT_FILE)

    /** 执行一次完整的离线「做梦」整理，自动合并重复、晋升验证规则、刷新主题 Wiki 并落盘体检报告。 */
    @Synchronized
    fun run(context: Context, trigger: String = "manual"): JSONObject {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val store = CompanionMemoryStore(app)
        val rawArr = store.listForUser()
        val rows = buildList {
            for (i in 0 until rawArr.length()) rawArr.optJSONObject(i)?.let(::add)
        }
        val transcriptArr = WhaleSharedChatStore.list(app)
        val transcripts = buildList {
            for (i in 0 until transcriptArr.length()) transcriptArr.optJSONObject(i)?.let(::add)
        }

        val analysis = analyze(rows, transcripts, now)
        val mutatedCount = store.applyDreamingUpdates(
            supersedeMap = analysis.autoSupersedeMap,
            verifyIds = analysis.autoVerifyIds,
            refuteIds = emptySet(),
        )
        WhaleTopicWikiStore.saveAll(app, analysis.wikiPages)

        val report = JSONObject()
            .put("ok", true)
            .put("lastRunAtMs", now)
            .put("lastTrigger", trigger)
            .put("autoDreamEnabled", isAutoDreamEnabled(app))
            .put("activeCount", analysis.activeCount)
            .put("verifiedCount", analysis.verifiedCount)
            .put("mergedDuplicatesCount", analysis.duplicates.size)
            .put("promotedVerifiedCount", analysis.autoVerifyIds.size)
            .put("mutatedCount", mutatedCount)
            .put("wikiCount", analysis.wikiPages.size)
            .put("conflicts", JSONArray().apply { analysis.conflicts.forEach { put(it.json()) } })
            .put("duplicates", JSONArray().apply { analysis.duplicates.forEach { put(it.json()) } })
            .put("staleItems", JSONArray().apply { analysis.staleItems.forEach { put(it.json()) } })

        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_RUN_MS, now)
            .putString(KEY_LAST_TRIGGER, trigger)
            .apply()

        runCatching {
            val f = reportFile(app)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(report.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(report.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
        runCatching { WhaleDailyDiaryStore.refreshToday(app, now) }
        return report
    }

    /** 读取最近一次做梦体检状态与主题 Wiki 列表。 */
    fun status(context: Context): JSONObject {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val f = reportFile(app)
        val base = if (f.isFile) {
            runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
        } else {
            JSONObject()
        }
        val wikis = WhaleTopicWikiStore.listJson(app)
        return base
            .put("ok", true)
            .put("autoDreamEnabled", isAutoDreamEnabled(app))
            .put("lastRunAtMs", prefs.getLong(KEY_LAST_RUN_MS, base.optLong("lastRunAtMs", 0L)))
            .put("lastTrigger", prefs.getString(KEY_LAST_TRIGGER, base.optString("lastTrigger", "")) ?: "")
            .put("wikiCount", wikis.length())
            .put("wikis", wikis)
            .apply {
                if (!has("conflicts")) put("conflicts", JSONArray())
                if (!has("duplicates")) put("duplicates", JSONArray())
                if (!has("staleItems")) put("staleItems", JSONArray())
            }
    }

    /** 一键处理体检发现的冲突或陈旧条目（supersede / verify / refute）。 */
    fun resolveIssue(context: Context, action: String, targetId: String, replacementId: String = ""): JSONObject {
        val app = context.applicationContext
        val store = CompanionMemoryStore(app)
        val changed = when (action.trim().lowercase(Locale.ROOT)) {
            "supersede" -> store.applyDreamingUpdates(
                supersedeMap = mapOf(targetId to replacementId.ifBlank { "resolved_by_user" }),
                verifyIds = if (replacementId.isNotBlank()) setOf(replacementId) else emptySet(),
                refuteIds = emptySet(),
            )
            "verify" -> store.applyDreamingUpdates(emptyMap(), setOf(targetId), emptySet())
            "refute" -> store.applyDreamingUpdates(emptyMap(), emptySet(), setOf(targetId))
            else -> 0
        }
        // 重新刷新体检报告与 Wiki
        val refreshed = run(app, trigger = "resolve")
        return refreshed.put("resolvedCount", changed)
    }
}
