package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 结构化记忆 V2 分类、标签、重要度与混合重排引擎（纯确定性、零额外 LLM 延迟）。
 *
 * 为每条扁平记忆透明增强 6 大语义域、实体标签、重要度（1–5，置顶=5）、过期时间与冲突替代标记，
 * 向后完全兼容既有 SQLite `body` JSON，并支持：
 * - 混合重排（字面 + 分类/标签 + 重要度 + 时间新鲜度衰减）；
 * - 6 域全景速览（[buildDigest]），让 Agent 1 轮摸清用户画像全貌；
 * - 自动过滤已过期（`expiresAtMs`）与被替代（`supersededBy`）的过时条目。
 */
internal object WhaleMemoryTaxonomy {

    enum class Verification(val key: String) {
        VERIFIED("verified"),
        UNVERIFIED("unverified"),
        REFUTED("refuted"),
    }

    enum class Category(val key: String, val label: String) {
        PROFILE("profile", "个人画像"),
        PREFERENCE("preference", "偏好习惯"),
        PROJECT("project", "项目目标"),
        PEOPLE("people", "重要人际"),
        ROUTINE("routine", "日程作息"),
        CONSTRAINT("constraint", "规则约束"),
    }

    private val categoryRules: List<Pair<Category, List<String>>> = listOf(
        Category.CONSTRAINT to listOf("不要", "禁止", "绝不", "别用", "忌口", "过敏", "免打扰", "底线", "必须", "只用"),
        Category.PROJECT to listOf("项目", "开发", "面试", "考试", "研究", "方案", "需求", "重构", "上线", "论文", "频道", "计划", "目标", "架构", "代码"),
        Category.PEOPLE to listOf("同事", "老板", "导师", "朋友", "家人", "父母", "伴侣", "老婆", "老公", "女儿", "儿子", "客户", "团队"),
        Category.ROUTINE to listOf("每周", "每天", "例会", "早起", "熬夜", "睡眠", "通勤", "作息", "健身", "习惯在", "上午", "晚上", "周末"),
        Category.PREFERENCE to listOf("喜欢", "偏好", "习惯", "爱吃", "爱喝", "风格", "语气", "简洁", "直接", "主题", "咖啡", "美式", "称呼"),
        Category.PROFILE to listOf("我是", "工作", "职业", "工程师", "住在", "来自", "毕业", "学校", "公司", "背景", "擅长", "语言"),
    )

    fun parseCategory(raw: String?): Category? {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return Category.values().firstOrNull { it.key == clean || it.label == raw?.trim() }
    }

    /** 零延迟加权自动分类（避免“不要/必须”等泛词一刀切误判项目与画像）。 */
    fun classify(text: String): Category {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return Category.PROFILE
        val strongConstraintCues = listOf("忌口", "过敏", "免打扰", "底线", "禁止", "绝不", "不要给我", "别给我", "不要推", "绝对不要")
        if (strongConstraintCues.any { lower.contains(it) }) return Category.CONSTRAINT

        var bestCat: Category? = null
        var bestScore = 0
        for ((cat, cues) in categoryRules) {
            val hits = cues.count { lower.contains(it) }
            val weighted = if (cat == Category.CONSTRAINT) hits else hits * 2
            if (weighted > bestScore) {
                bestScore = weighted
                bestCat = cat
            }
        }
        if (bestCat != null) return bestCat
        if (lower.startsWith("我是") || lower.startsWith("我在") || lower.startsWith("我叫")) return Category.PROFILE
        return Category.PREFERENCE
    }

    /** 轻量提取 2–4 个高辨识度实体/关键词标签（不含泛词）。 */
    fun extractTags(text: String, limit: Int = 4): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        // 1. 提取英文/数字专有词（如 5G / Android / DeepSeek / Makalu）
        Regex("[A-Za-z][A-Za-z0-9_+.-]{1,18}").findAll(clean).forEach { m ->
            val tok = m.value.trim('.')
            if (tok.length >= 2 && tok.lowercase(Locale.ROOT) !in setOf("the", "and", "for", "with", "from", "this", "that")) {
                out.add(tok)
            }
        }
        // 2. 提取书名号/引号中的核心实体
        Regex("[《「“\"]([^》」”\"]{2,14})[》」”\"]").findAll(clean).forEach { m ->
            out.add(m.groupValues[1].trim())
        }
        // 3. 命中域关键词作为补充标签
        val lower = clean.lowercase(Locale.ROOT)
        for ((_, cues) in categoryRules) {
            for (cue in cues) {
                if (cue.length >= 2 && lower.contains(cue)) {
                    out.add(cue)
                    if (out.size >= limit) break
                }
            }
            if (out.size >= limit) break
        }
        return out.take(limit)
    }

    /** 用向后兼容的方式补齐一条记忆 JSON 的结构化元数据字段。 */
    fun enrichRow(row: JSONObject): JSONObject {
        val text = row.optString("text", "").trim()
        val isExplicitCat = row.optString("categorySource", "") == "explicit" || row.optBoolean("categoryPinned", false)
        val existingCat = if (isExplicitCat) parseCategory(row.optString("category", "")) else null
        val cat = existingCat ?: classify(text)
        row.put("category", cat.key)
        row.put("categoryLabel", cat.label)
        val pinned = row.optBoolean("pinned", false)
        val salience = if (row.has("salience")) {
            row.optInt("salience", if (pinned) 5 else 3).coerceIn(1, 5)
        } else {
            if (pinned) 5 else 3
        }
        row.put("pinned", pinned)
        row.put("salience", salience)
        val existingTags = row.optJSONArray("tags")
        if (existingTags == null || existingTags.length() == 0) {
            row.put("tags", JSONArray(extractTags(text)))
        }
        val existingVer = row.optString("verification", "").trim().lowercase(Locale.ROOT)
        val normalizedVer = when (existingVer) {
            Verification.VERIFIED.key, Verification.UNVERIFIED.key, Verification.REFUTED.key -> existingVer
            else -> {
                val src = row.optString("source", "").lowercase(Locale.ROOT)
                if (pinned || src in setOf("user", "manual", "profile", "chat_explicit", "user_edit") ||
                    row.optLong("confirmedAt") > 0L && row.optString("status") == "confirmed") Verification.VERIFIED.key else Verification.UNVERIFIED.key
            }
        }
        row.put("verification", normalizedVer)
        return row
    }

    fun isExpiredOrSuperseded(row: JSONObject, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (row.optString("supersededBy", "").isNotBlank()) return true
        if (row.optString("verification", "").equals(Verification.REFUTED.key, ignoreCase = true)) return true
        val exp = row.optLong("expiresAtMs", 0L)
        return exp > 0L && exp < nowMs
    }

    /**
     * 混合重排检索：综合字面子串/二元组重合 + 分类/标签过滤 + 重要度（置顶/salience）+ 时间衰减。
     */
    fun hybridRank(
        rows: List<JSONObject>,
        query: String = "",
        category: String? = null,
        tag: String? = null,
        includeExpired: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 12,
    ): List<JSONObject> {
        val catFilter = parseCategory(category)?.key
        val tagFilter = tag?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val qNorm = query.trim().lowercase(Locale.ROOT)
        val qTerms = UnifiedRecallEngine.tokenizeQuery(qNorm)
        val keywords = PersonalQuery.terms(qNorm)
        val qBigrams = if (qNorm.length >= 2) (0 until qNorm.length - 1).map { qNorm.substring(it, it + 2) }.toSet() else emptySet()

        return rows.mapNotNull { raw ->
            val row = enrichRow(JSONObject(raw.toString()))
            if (!CompanionMemoryConfirmation.isConfirmed(row)) return@mapNotNull null
            if (!includeExpired && !PersonalSources.usableMemory(row, nowMs)) return@mapNotNull null
            if (catFilter != null && row.optString("category") != catFilter) return@mapNotNull null

            val text = row.optString("text", "")
            val textLower = text.lowercase(Locale.ROOT)
            val tagsArr = row.optJSONArray("tags")
            val tagsLower = buildList {
                if (tagsArr != null) {
                    for (i in 0 until tagsArr.length()) {
                        tagsArr.optString(i).takeIf(String::isNotBlank)?.let { add(it.lowercase(Locale.ROOT)) }
                    }
                }
            }
            if (tagFilter.isNotEmpty() && tagsLower.none { it.contains(tagFilter) } && !textLower.contains(tagFilter)) {
                return@mapNotNull null
            }

            var lexicalScore = 0.0
            if (qNorm.isNotEmpty()) {
                if (textLower.contains(qNorm)) {
                    lexicalScore = 1.0
                } else if (tagsLower.any { it.contains(qNorm) || qNorm.contains(it) }) {
                    lexicalScore = 0.82
                } else if (qTerms.isNotEmpty()) {
                    val termHits = qTerms.count { tok -> textLower.contains(tok) || tagsLower.any { it.contains(tok) } }
                    val termCov = termHits.toDouble() / qTerms.size.toDouble()
                    val bigramCov = if (qBigrams.isNotEmpty()) qBigrams.count { textLower.contains(it) }.toDouble() / qBigrams.size.toDouble() else 0.0
                    // Two matching Han pairs or one distinctive word can be
                    // decisive even inside a longer conversational request.
                    val overlap = PersonalQuery.matched(keywords, textLower + " " + tagsLower.joinToString(" "))
                    val weight = overlap.sumOf { if (it.length >= 4) 0.20 else 0.09 }.coerceAtMost(0.56)
                    val specific = if (overlap.size == 1 && row.optString("verification") == Verification.VERIFIED.key) 0.15 else weight
                    lexicalScore = maxOf(termCov * 0.85, bigramCov * 0.72, weight, specific)
                }
                if (lexicalScore < 0.14) return@mapNotNull null
            } else {
                lexicalScore = 0.5
            }

            val pinnedBonus = if (row.optBoolean("pinned", false)) 0.25 else 0.0
            val verifiedBonus = if (row.optString("verification") == Verification.VERIFIED.key) 0.16 else 0.0
            val salienceScore = (row.optInt("salience", 3).coerceIn(1, 5) / 5.0) * 0.22
            val updatedMs = row.optLong("updatedAt", row.optLong("createdAt", nowMs))
            val ageDays = ((nowMs - updatedMs).coerceAtLeast(0L) / 86_400_000.0)
            val recencyScore = (1.0 / (1.0 + ageDays / 30.0)) * 0.12
            val totalScore = lexicalScore * 0.66 + salienceScore + recencyScore + pinnedBonus + verifiedBonus
            row to totalScore
        }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /** 6 域全景速览：每个领域返回 Top-K 高权重记忆，让 Agent 1 轮看清用户画像。 */
    fun buildDigest(
        rows: List<JSONObject>,
        perCategory: Int = 3,
        nowMs: Long = System.currentTimeMillis(),
    ): JSONObject {
        val grouped = JSONObject()
        var activeTotal = 0
        for (cat in Category.values()) {
            val top = hybridRank(
                rows = rows,
                query = "",
                category = cat.key,
                includeExpired = false,
                nowMs = nowMs,
                limit = perCategory,
            )
            if (top.isNotEmpty()) {
                val arr = JSONArray()
                top.forEach { item ->
                    activeTotal++
                    arr.put(
                        JSONObject()
                            .put("id", item.optString("id"))
                            .put("text", item.optString("text"))
                            .put("pinned", item.optBoolean("pinned", false))
                            .put("salience", item.optInt("salience", 3))
                            .put("tags", item.optJSONArray("tags") ?: JSONArray()),
                    )
                }
                grouped.put(cat.key, JSONObject().put("label", cat.label).put("items", arr))
            }
        }
        return JSONObject()
            .put("activeSummaryCount", activeTotal)
            .put("categories", grouped)
    }

    /**
     * 借鉴 Claude Code MEMORY.md 的「薄索引常驻」机制：
     * 严格控制在 [maxChars] 内，只输出已验证硬约束 + 6 域主题标签目录 + 主题百科入口，
     * 让模型首轮即拥有全局知识地图，明细按需通过 whale_recall 下钻。
     */
    fun buildThinIndex(
        rows: List<JSONObject>,
        wikiTitles: List<String> = emptyList(),
        maxChars: Int = 1_100,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val active = rows
            .map { enrichRow(JSONObject(it.toString())) }
            .filter { PersonalSources.usableMemory(it, nowMs) }
        if (active.isEmpty() && wikiTitles.isEmpty()) return ""

        val out = StringBuilder()
        out.append("[记忆目录索引 — 明细请用 whale_recall 按需深读]\n")

        val verifiedConstraints = active
            .filter { it.optString("category") == Category.CONSTRAINT.key && it.optString("verification") == Verification.VERIFIED.key }
            .sortedByDescending { it.optInt("salience", 3) }
            .take(4)
        if (verifiedConstraints.isNotEmpty()) {
            out.append("硬约束: ")
            out.append(verifiedConstraints.joinToString("；") { it.optString("text", "").trim().take(48) })
            out.append('\n')
        }

        val catLines = ArrayList<String>()
        for (cat in Category.values()) {
            val items = active.filter { it.optString("category") == cat.key }
            if (items.isEmpty()) continue
            val tags = LinkedHashSet<String>()
            items.sortedByDescending {
                (if (it.optString("verification") == Verification.VERIFIED.key) 10 else 0) + it.optInt("salience", 3)
            }.forEach { item ->
                val arr = item.optJSONArray("tags")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().takeIf(String::isNotEmpty)?.let(tags::add)
                    }
                }
            }
            val preview = if (tags.isNotEmpty()) tags.take(5).joinToString("/") else items.first().optString("text", "").take(22)
            catLines.add("${cat.label}(${items.size}): $preview")
        }
        if (catLines.isNotEmpty()) {
            out.append("分域目录: ").append(catLines.joinToString(" | ")).append('\n')
        }
        if (wikiTitles.isNotEmpty()) {
            out.append("主题百科: ").append(wikiTitles.take(10).joinToString("、")).append('\n')
        }
        return out.toString().trim().take(maxChars)
    }

    /**
     * 源自 A-MEM (arXiv:2502.12110) + Mem0/Zep (arXiv:2504.19413 / 2501.13956)：
     * 写入新记忆时自动计算双向关联 `linkedIds`（Top-3 共享标签/语义邻接），
     * 并对同域高冲突旧事实标记 `supersededBy` + `validUntilMs`，避免新旧事实自相矛盾。
     */
    fun consolidateOnWrite(
        newRow: JSONObject,
        existingRows: List<JSONObject>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        enrichRow(newRow)
        val newId = newRow.optString("id").trim()
        val newText = newRow.optString("text").trim().lowercase(Locale.ROOT)
        val newCat = newRow.optString("category")
        val newTags = extractTags(newText).map { it.lowercase(Locale.ROOT) }.toSet()
        val newBigrams = if (newText.length >= 2) (0 until newText.length - 1).map { newText.substring(it, it + 2) }.toSet() else emptySet()
        val updateCue = listOf("改成", "换成", "现在住", "搬到", "不再", "已经改", "更新为").any { newText.contains(it) }

        val linkScores = mutableListOf<Pair<String, Double>>()
        val supersededIds = mutableListOf<String>()

        for (old in existingRows) {
            val oldId = old.optString("id").trim()
            if (oldId.isEmpty() || oldId == newId || isExpiredOrSuperseded(old, nowMs)) continue
            enrichRow(old)
            val oldText = old.optString("text").trim().lowercase(Locale.ROOT)
            val oldCat = old.optString("category")
            val oldTags = extractTags(oldText).map { it.lowercase(Locale.ROOT) }.toSet()
            val oldBigrams = if (oldText.length >= 2) (0 until oldText.length - 1).map { oldText.substring(it, it + 2) }.toSet() else emptySet()

            val tagOverlap = if (newTags.isEmpty() || oldTags.isEmpty()) 0.0
            else newTags.intersect(oldTags).size.toDouble() / minOf(newTags.size, oldTags.size).toDouble()
            val bigramSim = if (newBigrams.isEmpty() || oldBigrams.isEmpty()) 0.0
            else newBigrams.intersect(oldBigrams).size.toDouble() / maxOf(newBigrams.size, oldBigrams.size).toDouble()

            val isConflict = oldCat == newCat && (
                bigramSim >= 0.58 || (updateCue && (tagOverlap >= 0.5 || bigramSim >= 0.28))
            )
            if (isConflict && newId.isNotEmpty()) {
                old.put("supersededBy", newId)
                old.put("validUntilMs", nowMs)
                supersededIds.add(oldId)
            } else {
                val relScore = tagOverlap * 0.65 + bigramSim * 0.35
                if (relScore >= 0.25) linkScores.add(oldId to relScore)
            }
        }

        val topLinks = linkScores.sortedByDescending { it.second }.take(3).map { it.first }
        if (topLinks.isNotEmpty()) {
            newRow.put("linkedIds", JSONArray(topLinks))
        }
        return supersededIds
    }

    /** 1 跳关联扩展：按命中记忆的 `linkedIds` 顺带带出相邻的人物/约束上下文。 */
    fun expandOneHopLinks(
        hits: List<JSONObject>,
        allRows: List<JSONObject>,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 4,
    ): List<JSONObject> {
        val hitIds = hits.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }.toSet()
        val wantedIds = LinkedHashSet<String>()
        for (h in hits.take(3)) {
            val arr = h.optJSONArray("linkedIds") ?: continue
            for (i in 0 until arr.length()) {
                val lid = arr.optString(i).trim()
                if (lid.isNotEmpty() && lid !in hitIds) wantedIds.add(lid)
            }
        }
        if (wantedIds.isEmpty()) return emptyList()
        return allRows
            .filter { it.optString("id") in wantedIds && PersonalSources.usableMemory(it, nowMs) }
            .take(limit)
            .map { enrichRow(JSONObject(it.toString())) }
    }
}
