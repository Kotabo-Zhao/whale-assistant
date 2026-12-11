package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 统一记忆与本地资料库检索引擎（L1 核心记忆 + L2 知识资料库）：
 * - 复用常驻守护线程池，消除每次检索临时创建/销毁线程的开销；
 * - 支持中英文多词拆解（Query Tokenization），彻底解决空格/换词序导致整串匹配返回空数组的问题；
 * - L1 默认走 WhaleMemoryTaxonomy 结构化重排并自动剔除已过期/被替代/已证伪记忆；
 * - L2 默认走多词倒排 + 标题/主题/标签/新鲜度加权，并在配置云端 Embedding 时自动叠加 RRF 融合；
 * - 提供 L2 资料库主题目录速览（Thin Knowledge Map），让 Agent 首轮即可看清本地资料全貌。
 */
internal object UnifiedRecallEngine {

    private val recallPool: ThreadPoolExecutor = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(32),
        { runnable -> Thread(runnable, "whale-unified-recall").apply { isDaemon = true } },
        ThreadPoolExecutor.CallerRunsPolicy(),
    )

    private val semanticPool: ThreadPoolExecutor = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(16),
        { runnable -> Thread(runnable, "whale-semantic-recall").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy(),
    )

    private val splitRegex = Regex("[\\s,，。；;、/|·:：?!？！()（）\\[\\]【】《》\"'“”]+")
    private val enWordRegex = Regex("[a-z0-9][a-z0-9_+.-]{1,24}")
    private val cjkRunRegex = Regex("[\\u4e00-\\u9fff]{2,}")
    private val topicHeaderRegex = Regex("^\\[([^\\]/]{1,24})(?:/([^\\]]{1,24}))?]\\s*(.*)$")

    /** 将自然语言查询拆解为去重检索词集合（兼容中英文混合、空格分词与中文 2-gram）。 */
    fun tokenizeQuery(query: String): List<String> {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        for (part in clean.split(splitRegex)) {
            val p = part.trim()
            if (p.length >= 2) out.add(p)
            enWordRegex.findAll(p).forEach { m ->
                val tok = m.value.trim('.')
                if (tok.length >= 2) out.add(tok)
            }
            cjkRunRegex.findAll(p).forEach { m ->
                val run = m.value
                if (run.length <= 6) {
                    out.add(run)
                }
                if (run.length >= 3) {
                    val maxBigrams = minOf(run.length - 1, 10)
                    for (i in 0 until maxBigrams) {
                        out.add(run.substring(i, i + 2))
                    }
                }
            }
        }
        if (out.isEmpty() && clean.isNotEmpty()) out.add(clean)
        return out.take(18)
    }

    /** 并行检索 L1 核心记忆与 L2 知识资料库，返回统一精炼证据包。 */
    fun recall(
        context: Context,
        query: String,
        scope: String = "all",
        domain: String? = null,
        topic: String? = null,
        limit: Int = 6,
    ): JSONObject {
        val app = context.applicationContext
        val cleanQuery = query.trim()
        val cleanScope = scope.trim().lowercase(Locale.ROOT).ifEmpty { "all" }
        val wantMem = cleanScope == "all" || cleanScope == "memory" || cleanScope == "l1"
        val wantKn = cleanScope == "all" || cleanScope == "knowledge" || cleanScope == "l2"
        val cappedLimit = limit.coerceIn(1, 12)
        val tokens = tokenizeQuery(cleanQuery)

        val memFuture = if (wantMem) {
            recallPool.submit(Callable { recallMemories(app, cleanQuery, tokens, domain, cappedLimit) })
        } else null
        val knFuture = if (wantKn) {
            recallPool.submit(Callable { recallKnowledge(app, cleanQuery, tokens, topic, cappedLimit) })
        } else null

        val out = JSONObject()
            .put("query", cleanQuery)
            .put("tokens", JSONArray(tokens))
            .put("scope", cleanScope)
        if (memFuture != null) {
            val memArr = runCatching { memFuture.get(1500L, TimeUnit.MILLISECONDS) }.getOrElse { JSONArray() }
            out.put("memories", memArr)
            out.put("memoryCount", memArr.length())
        }
        if (knFuture != null) {
            val knArr = runCatching { knFuture.get(1800L, TimeUnit.MILLISECONDS) }.getOrElse { JSONArray() }
            out.put("knowledge", knArr)
            out.put("knowledgeCount", knArr.length())
        }
        return out
    }

    private fun recallMemories(
        app: Context,
        query: String,
        tokens: List<String>,
        domain: String?,
        limit: Int,
    ): JSONArray {
        val store = CompanionMemoryStore(app)
        val rawRows = store.listForUser()
        val allRows = buildList(rawRows.length()) {
            for (i in 0 until rawRows.length()) {
                rawRows.optJSONObject(i)?.let { add(it) }
            }
        }
        // 若启用了云端向量索引，异步发起语义检索并设独立超时，绝不因网络慢而丢弃本地瞬时召回
        val semFuture = if (query.isNotEmpty() && SemanticControl(app).enabled) {
            runCatching {
                semanticPool.submit(Callable {
                    val semJson = JSONObject(SemanticMemorySearch.execute(app, JSONObject().put("query", query).put("limit", limit).toString()))
                    val semItems = semJson.optJSONArray("items") ?: JSONArray()
                    val map = LinkedHashMap<String, Double>()
                    for (i in 0 until semItems.length()) {
                        val id = semItems.optJSONObject(i)?.optString("id").orEmpty()
                        if (id.isNotBlank()) map[id] = 1.0 / (60.0 + i)
                    }
                    map
                })
            }.getOrNull()
        } else null

        val ranked = WhaleMemoryTaxonomy.hybridRank(
            rows = allRows,
            query = query,
            category = domain,
            includeExpired = false,
            limit = limit * 2,
        )

        val semanticIds = if (semFuture != null) {
            runCatching { semFuture.get(850L, TimeUnit.MILLISECONDS) }
                .onFailure { semFuture.cancel(true) }
                .getOrElse { emptyMap() }
        } else {
            emptyMap()
        }

        val byId = LinkedHashMap<String, Pair<JSONObject, Double>>()
        ranked.forEachIndexed { idx, row ->
            val id = row.optString("id")
            if (id.isNotBlank()) {
                val baseScore = 1.0 / (60.0 + idx) + (semanticIds[id] ?: 0.0)
                byId[id] = row to baseScore
            }
        }
        // 补充语义命中但字面未排进前列的活跃记忆
        if (semanticIds.isNotEmpty()) {
            val nowMs = System.currentTimeMillis()
            for (raw in allRows) {
                val id = raw.optString("id")
                val semScore = semanticIds[id] ?: continue
                if (id in byId) continue
                val enriched = WhaleMemoryTaxonomy.enrichRow(JSONObject(raw.toString()))
                if (WhaleMemoryTaxonomy.isExpiredOrSuperseded(enriched, nowMs)) continue
                val catFilter = WhaleMemoryTaxonomy.parseCategory(domain)?.key
                if (catFilter != null && enriched.optString("category") != catFilter) continue
                byId[id] = enriched to semScore
            }
        }

        val finalRows = byId.values.sortedByDescending { it.second }.take(limit)
        val out = JSONArray()
        for ((row, score) in finalRows) {
            out.put(
                JSONObject()
                    .put("id", row.optString("id"))
                    .put("layer", "L1_memory")
                    .put("domain", row.optString("category"))
                    .put("domainLabel", row.optString("categoryLabel"))
                    .put("salience", row.optInt("salience", 3))
                    .put("pinned", row.optBoolean("pinned", false))
                    .put("verification", row.optString("verification", "unverified"))
                    .put("tags", row.optJSONArray("tags") ?: JSONArray())
                    .put("text", row.optString("text"))
                    .put("score", kotlin.math.round(score * 1000.0) / 1000.0)
                    .put("updatedAt", row.optLong("updatedAt", row.optLong("createdAt", 0L))),
            )
        }
        return out
    }

    private fun recallKnowledge(
        app: Context,
        query: String,
        tokens: List<String>,
        topic: String?,
        limit: Int,
    ): JSONArray {
        val store = CompanionKnowledgeStore(app)
        val topicNorm = topic?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val candidateMap = LinkedHashMap<String, JSONObject>()

        // 1. 若启用云端向量索引，异步发起语义检索并设独立超时，绝不阻塞/丢弃本地词法召回
        val semFuture = if (query.isNotEmpty() && SemanticControl(app).enabled) {
            runCatching {
                semanticPool.submit(Callable {
                    val semJson = JSONObject(SemanticKnowledgeSearch.execute(app, JSONObject().put("query", query).put("limit", limit).toString()))
                    val semItems = semJson.optJSONArray("items") ?: JSONArray()
                    val rankMap = LinkedHashMap<String, Double>()
                    for (i in 0 until semItems.length()) {
                        val item = semItems.optJSONObject(i) ?: continue
                        val id = item.optString("id")
                        if (id.isNotBlank()) rankMap[id] = 1.0 / (60.0 + i)
                    }
                    rankMap
                })
            }.getOrNull()
        } else null

        // 2. 多词拆解词法召回（彻底替代死板的整串 searchPage）
        if (query.isNotEmpty()) {
            runCatching {
                store.lexicalCandidates(query.take(100), 16).forEach { row ->
                    val id = row.optString("id")
                    if (id.isNotBlank()) candidateMap.putIfAbsent(id, row)
                }
            }
            for (tok in tokens.take(6)) {
                if (tok.length < 2) continue
                runCatching {
                    store.lexicalCandidates(tok, 8).forEach { row ->
                        val id = row.optString("id")
                        if (id.isNotBlank()) candidateMap.putIfAbsent(id, row)
                    }
                }
            }
        }

        // 合并云端语义候选（独立超时，超时立即降级为纯本地召回）
        val semanticRank = if (semFuture != null) {
            runCatching { semFuture.get(950L, TimeUnit.MILLISECONDS) }
                .onFailure { semFuture.cancel(true) }
                .getOrElse { emptyMap() }
        } else {
            emptyMap()
        }
        for (id in semanticRank.keys) {
            if (id !in candidateMap) {
                runCatching { store.findById(id) }.getOrNull()?.let { candidateMap[id] = it }
            }
        }

        // 3. 若空查询、按主题浏览或候选不足，补充近期资料
        if (candidateMap.size < limit || query.isEmpty() || topicNorm.isNotEmpty()) {
            runCatching {
                val page = store.searchPage("", 0, 40).first
                for (i in 0 until page.length()) {
                    val row = page.optJSONObject(i) ?: continue
                    val id = row.optString("id")
                    if (id.isNotBlank()) candidateMap.putIfAbsent(id, row)
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        val qLower = query.lowercase(Locale.ROOT)
        val eligible = mutableListOf<Triple<String, JSONObject, Double>>()
        for (row in candidateMap.values) {
            if (row.optString("source") == "original" && row.optString("coverage") == "not_parsed") continue
            val meta = parseKnowledgeMeta(row)
            if (topicNorm.isNotEmpty()) {
                val topicMatch = meta.topic.lowercase(Locale.ROOT).contains(topicNorm) ||
                    meta.kind.lowercase(Locale.ROOT) == topicNorm ||
                    meta.title.lowercase(Locale.ROOT).contains(topicNorm)
                if (!topicMatch) continue
            }

            val id = row.optString("id")
            val semRrf = semanticRank[id] ?: 0.0
            var lex = 0.0
            if (qLower.isNotEmpty()) {
                val text = row.optString("text", "")
                val textLower = text.lowercase(Locale.ROOT)
                val titleLower = meta.title.lowercase(Locale.ROOT)
                val topicLower = meta.topic.lowercase(Locale.ROOT)
                if (titleLower.contains(qLower) || topicLower.contains(qLower)) lex += 0.95
                if (textLower.contains(qLower)) lex += 0.85
                if (tokens.isNotEmpty()) {
                    var titleHits = 0
                    var bodyHits = 0
                    for (tok in tokens) {
                        if (titleLower.contains(tok) || topicLower.contains(tok)) titleHits++
                        if (textLower.contains(tok)) bodyHits++
                    }
                    val titleCov = titleHits.toDouble() / tokens.size.toDouble()
                    val bodyCov = bodyHits.toDouble() / tokens.size.toDouble()
                    lex += titleCov * 0.65 + bodyCov * 0.55
                }
                if (lex <= 0.08 && semRrf <= 0.0) continue
            }
            eligible.add(Triple(id, row, lex))
        }

        // 对称 RRF 融合：先对词法命中按 lex 排序转成同量纲 RRF 分，避免未归一化词法/新鲜度分淹没语义命中
        val lexRrfById = LinkedHashMap<String, Double>()
        if (qLower.isNotEmpty()) {
            eligible
                .filter { it.third > 0.08 }
                .sortedByDescending { it.third }
                .forEachIndexed { idx, (id, _, _) -> lexRrfById[id] = 1.0 / (60.0 + idx) }
        }

        val scored = mutableListOf<Pair<JSONObject, Double>>()
        for ((id, row, _) in eligible) {
            val createdMs = row.optLong("createdAt", nowMs)
            val ageDays = ((nowMs - createdMs).coerceAtLeast(0L) / 86_400_000.0)
            val score = if (qLower.isNotEmpty()) {
                val lexRrf = lexRrfById[id] ?: 0.0
                val semRrf = semanticRank[id] ?: 0.0
                val recencyTieBreak = (1.0 / (1.0 + ageDays / 45.0)) * 0.002
                lexRrf + semRrf + recencyTieBreak
            } else {
                0.4 + (1.0 / (1.0 + ageDays / 45.0)) * 0.14
            }
            scored.add(row to score)
        }

        val top = scored.sortedByDescending { it.second }.take(limit)
        val out = JSONArray()
        for ((row, score) in top) {
            val meta = parseKnowledgeMeta(row)
            val text = row.optString("text", "")
            val snippet = buildBestSnippet(text, query, tokens, maxChars = 420)
            out.put(
                JSONObject()
                    .put("id", row.optString("id"))
                    .put("layer", "L2_knowledge")
                    .put("kind", meta.kind)
                    .put("topic", meta.topic)
                    .put("title", meta.title)
                    .put("source", row.optString("source"))
                    .put("snippet", snippet)
                    .put("length", text.length)
                    .put("truncated", snippet.length < text.length)
                    .put("score", kotlin.math.round(score * 1000.0) / 1000.0)
                    .put("createdAt", row.optLong("createdAt", 0L)),
            )
        }
        return out
    }

    /** 结构化写入 L1 核心记忆：支持写时显式指定 domain/tags/salience 与冲突替代 supersedesId。 */
    fun saveMemoryStructured(
        context: Context,
        text: String,
        domain: String? = null,
        tags: List<String> = emptyList(),
        salience: Int? = null,
        supersedesId: String? = null,
    ): String {
        val app = context.applicationContext
        val cleanText = text.trim()
        val store = CompanionMemoryStore(app)
        val req = JSONObject().put("op", "save").put("text", cleanText)
        val rawResult = store.execute(req.toString(), fromPetTurn = true)
        val parsed = runCatching { JSONObject(rawResult) }.getOrNull()
        val savedId = parsed?.optJSONObject("item")?.optString("id")
            ?: parsed?.optString("id").orEmpty()
        if (savedId.isNotBlank()) {
            val cleanDomain = domain?.trim()?.takeIf { it.isNotEmpty() }
            val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(6)
            if (cleanDomain != null || salience != null || cleanTags.isNotEmpty()) {
                runCatching {
                    store.updateMetadataForUser(
                        id = savedId,
                        category = cleanDomain,
                        salience = salience,
                        tags = cleanTags.takeIf { it.isNotEmpty() },
                    )
                }
            }
            val oldId = supersedesId?.trim().orEmpty()
            if (oldId.isNotBlank() && oldId != savedId) {
                runCatching {
                    store.updateMetadataForUser(id = oldId, supersededBy = savedId)
                }
            }
        }
        return rawResult
    }

    /** 结构化写入 L2 本地资料库：自动规范化 [类型/主题] 标题 与正文，便于后续主题目录展示与高权召回。 */
    fun saveKnowledgeStructured(
        context: Context,
        text: String,
        title: String? = null,
        topic: String? = null,
        kind: String? = null,
        tags: List<String> = emptyList(),
    ): JSONObject {
        val app = context.applicationContext
        val cleanText = text.trim()
        val cleanKind = kind?.trim()?.lowercase(Locale.ROOT)?.takeIf {
            it in setOf("note", "article", "document", "image", "wiki")
        } ?: "note"
        val cleanTopic = topic?.trim()?.take(24).orEmpty().ifBlank { "通用资料" }
        val cleanTitle = title?.trim()?.take(60).orEmpty()
        val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(5)

        val formatted = buildString {
            if (!cleanText.startsWith("[")) {
                append("[").append(cleanKind).append("/").append(cleanTopic).append("]")
                if (cleanTitle.isNotBlank()) append(" ").append(cleanTitle)
                if (cleanTags.isNotEmpty()) append(" #").append(cleanTags.joinToString(" #"))
                append("\n")
            }
            append(cleanText)
        }
        val saved = CompanionKnowledgeStore(app).saveText(formatted, source = "whale_native_chat", origin = null)
        return JSONObject()
            .put("saved", saved.added)
            .put("recordIds", JSONArray(saved.recordIds))
            .put("layer", "L2_knowledge")
            .put("kind", cleanKind)
            .put("topic", cleanTopic)
            .put("title", cleanTitle.ifBlank { cleanText.lineSequence().firstOrNull().orEmpty().take(36) })
    }

    /** 生成 L2 本地资料库薄地图（主题分布 + 最近收藏标题），注入首轮系统提示词。 */
    fun buildKnowledgeMap(context: Context, maxChars: Int = 340): String {
        val app = context.applicationContext
        val store = CompanionKnowledgeStore(app)
        val total = runCatching { store.count() }.getOrDefault(0L)
        if (total <= 0L) return ""
        val sample = runCatching { store.searchPage("", 0, 36).first }.getOrNull() ?: return ""
        if (sample.length() == 0) return ""

        val topicCounts = LinkedHashMap<String, Int>()
        val recentTitles = ArrayList<String>(4)
        for (i in 0 until sample.length()) {
            val row = sample.optJSONObject(i) ?: continue
            if (row.optString("source") == "original" && row.optString("coverage") == "not_parsed") continue
            val meta = parseKnowledgeMeta(row)
            topicCounts[meta.topic] = (topicCounts[meta.topic] ?: 0) + 1
            if (recentTitles.size < 3 && meta.title.isNotBlank()) {
                recentTitles.add("《${meta.title.take(20)}》")
            }
        }
        if (topicCounts.isEmpty()) return ""
        val topTopics = topicCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .joinToString(" ") { "#${it.key}(${it.value})" }
        return buildString {
            append("[L2 本地资料库地图] 共 ").append(total).append(" 条：").append(topTopics)
            if (recentTitles.isNotEmpty()) {
                append(" | 最近：").append(recentTitles.joinToString("、"))
            }
        }.take(maxChars)
    }

    internal data class KnowledgeMeta(val kind: String, val topic: String, val title: String)

    internal fun parseKnowledgeMeta(row: JSONObject): KnowledgeMeta {
        val rawText = row.optString("text", "").trim()
        val firstLine = rawText.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val displayName = row.optString("displayName", "").trim()
        val source = row.optString("source", "").trim().lowercase(Locale.ROOT)
        val match = topicHeaderRegex.matchEntire(firstLine)
        if (match != null) {
            val g1 = match.groupValues[1].trim()
            val g2 = match.groupValues[2].trim()
            val rest = match.groupValues[3].trim()
            val kind = if (g2.isNotEmpty()) g1 else inferKindFromSource(source)
            val topic = if (g2.isNotEmpty()) g2 else g1
            val title = rest.substringBefore(" #").trim().ifBlank { displayName.ifBlank { firstLine.take(32) } }
            return KnowledgeMeta(kind = kind, topic = topic, title = title)
        }
        val kind = inferKindFromSource(source)
        val topic = when {
            source == "image_analysis" -> "截图识图"
            source == "document" || displayName.endsWith(".pdf", ignoreCase = true) -> "导入文档"
            WhaleShareSource.labels(row).isNotBlank() -> WhaleShareSource.labels(row).split(" ").firstOrNull().orEmpty().ifBlank { "外部收藏" }
            else -> "未归类"
        }
        val title = displayName.ifBlank { firstLine.take(36) }
        return KnowledgeMeta(kind = kind, topic = topic, title = title)
    }

    private fun inferKindFromSource(source: String): String = when (source) {
        "image_analysis" -> "image"
        "document", "text_file" -> "document"
        "shared_text" -> "article"
        else -> "note"
    }

    private fun buildBestSnippet(text: String, query: String, tokens: List<String>, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val lower = text.lowercase(Locale.ROOT)
        var anchor = if (query.isNotBlank()) lower.indexOf(query.lowercase(Locale.ROOT)) else -1
        if (anchor < 0) {
            for (tok in tokens) {
                val idx = lower.indexOf(tok)
                if (idx >= 0) {
                    anchor = idx
                    break
                }
            }
        }
        val start = if (anchor > 80) (anchor - 80).coerceAtLeast(0) else 0
        val end = (start + maxChars).coerceAtMost(text.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        return prefix + text.substring(start, end) + suffix
    }
}
