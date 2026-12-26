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
        val whole = LinkedHashSet<String>()
        val grams = LinkedHashSet<String>()
        // Preserve complete entities, then sample across the question. A long
        // preamble must not crowd the subject out of the inverted index.
        for (part in clean.take(600).split(splitRegex)) {
            if (part.length in 2..32) whole.add(part)
            enWordRegex.findAll(part).forEach { m -> m.value.trim('.').takeIf { it.length >= 2 }?.let(whole::add) }
            cjkRunRegex.findAll(part).forEach { match ->
                val run = match.value
                if (run.length <= 8) whole.add(run)
                if (run.length > 2) grams.addAll(CompanionMemorySearch.terms(run))
            }
        }
        val words = whole.take(10)
        val room = 24 - words.size
        val pairs = grams.filter { it !in whole && it !in PersonalQuery.filler }
        val sampled = if (pairs.size <= room) pairs else (0 until room).map { pairs[it * (pairs.size - 1) / (room - 1)] }
        return (words + sampled).ifEmpty { listOf(clean.take(100)) }
    }

    /** 并行检索 L1 核心记忆与 L2 知识资料库，返回统一精炼证据包。 */
    fun recall(
        context: Context,
        query: String,
        scope: String = "all",
        domain: String? = null,
        topic: String? = null,
        limit: Int = 6,
        session: String = "whale-main",
        timeoutMs: Long = 1_800L,
        allowSemantic: Boolean = true,
    ): JSONObject {
        val app = context.applicationContext
        val access = RecallAccess.read(app, session)
        val cleanQuery = query.trim().take(320)
        val cleanScope = scope.trim().lowercase(Locale.ROOT).ifEmpty { "all" }
        val wantMem = cleanScope == "all" || cleanScope == "memory" || cleanScope == "l1"
        val wantKn = cleanScope == "all" || cleanScope == "knowledge" || cleanScope == "l2"
        val cappedLimit = limit.coerceIn(1, 12)
        val tokens = tokenizeQuery(cleanQuery)

        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(1L, 3_000L))
        val memFuture = if (wantMem && access.memory) {
            recallPool.submit(Callable { recallMemories(app, cleanQuery, domain, cappedLimit, allowSemantic) })
        } else null
        val knFuture = if (wantKn && access.knowledge) {
            recallPool.submit(Callable { recallKnowledge(app, cleanQuery, tokens, topic, cappedLimit, allowSemantic) })
        } else null

        val out = JSONObject()
            .put("query", cleanQuery)
            .put("tokens", JSONArray(tokens))
            .put("scope", cleanScope)
        fun append(name: String, count: String, future: java.util.concurrent.Future<JSONArray>?) {
            val rows = if (future == null) {
                out.put(name + "Status", "disabled")
                JSONArray()
            } else try {
                future.get((deadline - System.nanoTime()).coerceAtLeast(0L), TimeUnit.NANOSECONDS)
            } catch (failure: Exception) {
                future.cancel(true)
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                out.put(name + "Status", "unavailable")
                JSONArray()
            }
            out.put(name, rows).put(count, rows.length())
        }
        if (wantMem) append("memories", "memoryCount", memFuture)
        if (wantKn) append("knowledge", "knowledgeCount", knFuture)
        // Recheck after asynchronous reads. A switch may have changed during an embedding request.
        val current = RecallAccess.read(app, session)
        if (wantMem && !current.memory) append("memories", "memoryCount", null)
        if (wantKn && !current.knowledge) append("knowledge", "knowledgeCount", null)
        return out
    }

    private fun recallMemories(
        app: Context,
        query: String,
        domain: String?,
        limit: Int,
        allowSemantic: Boolean,
    ): JSONArray {
        val store = CompanionMemoryStore(app)
        val rawRows = store.listForUser()
        val allRows = buildList(rawRows.length()) {
            for (i in 0 until rawRows.length()) {
                rawRows.optJSONObject(i)?.takeIf { PersonalSources.usableMemory(it) }?.let { add(it) }
            }
        }
        // 若启用了云端向量索引，异步发起语义检索并设独立超时，绝不因网络慢而丢弃本地瞬时召回
        val semFuture = if (allowSemantic && query.isNotEmpty() && SemanticControl(app).memoryEnabled) {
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
                    .put("revision", PersonalSources.memoryRevision(row))
                    .put("status", "confirmed")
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
        allowSemantic: Boolean,
    ): JSONArray {
        val store = CompanionKnowledgeStore(app)
        val topicNorm = topic?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val candidateMap = LinkedHashMap<String, JSONObject>()

        // 1. 若启用云端向量索引，异步发起语义检索并设独立超时，绝不阻塞/丢弃本地词法召回
        val semFuture = if (allowSemantic && query.isNotEmpty() && SemanticControl(app).enabled) {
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
            val terms = (listOf(query.take(100)) + tokens.filter { it.length in 2..80 && it !in PersonalQuery.filler }.take(6)).distinct()
            runCatching {
                store.withParseDatabase { db ->
                    for ((i, term) in terms.withIndex()) {
                        if (Thread.currentThread().isInterrupted) break
                        db.lexicalCandidates(term, if (i == 0) 16 else 8).forEach { row ->
                            val id = row.optString("id")
                            if (id.isNotBlank()) candidateMap.putIfAbsent(id, row)
                        }
                    }
                }
            }
        }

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
            if (!PersonalSources.usableNote(row)) continue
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
                    val matches = maxOf(titleHits, bodyHits)
                    lex += titleCov * 0.65 + bodyCov * 0.55 + matches.coerceAtMost(4) * 0.07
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
                    .put("revision", PersonalSources.noteRevision(row))
                    .put("kind", meta.kind)
                    .put("topic", meta.topic)
                    .put("title", meta.title)
                    .put("hasTitle", meta.hasTitle)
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
        supersedesRevision: String? = null,
    ): String {
        val app = context.applicationContext
        val cleanText = text.trim()
        val store = CompanionMemoryStore(app)
        val req = JSONObject().put("op", "save").put("text", cleanText)
        val rawResult = store.execute(req.toString(), fromPetTurn = true, supersedesId = supersedesId?.trim(),
            supersedesRevision = supersedesRevision)
        val parsed = runCatching { JSONObject(rawResult) }.getOrNull()
        val savedId = parsed?.optJSONObject("item")?.optString("id")
            ?: parsed?.optString("id").orEmpty()
        if (savedId.isNotBlank() && parsed?.optBoolean("alreadyExists") == false) {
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
        }
        if (savedId.isBlank() || parsed == null) return rawResult
        val rows = store.listForUser()
        val row = (0 until rows.length()).asSequence().mapNotNull(rows::optJSONObject)
            .singleOrNull { it.optString("id") == savedId && it.optString("text") == cleanText }
            ?: error("记忆已变化，请重新核对")
        val pending = CompanionMemoryConfirmation.requiresConfirmation(row)
        check(pending || PersonalSources.usableMemory(row)) { "相同内容已过期或已被替换，请核对当前记忆" }
        return parsed.put("textRevision", CompanionKnowledgeWrite.revision(cleanText))
            .put("revision", CompanionMemoryRevision.of(row)).put("pending", pending)
            .apply { if (pending) put("notice", "待用户在聊天中的卡片确认，尚未生效。请简短提示确认，不能承诺已记住。") }
            .toString()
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
        require(CompanionStore(app).knowledgeModelWrite) { "对话写入资料库已关闭" }
        require(cleanText.isNotBlank()) { "请提供要保存的正文" }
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
        val store = CompanionKnowledgeStore(app)
        val saved = store.saveText(formatted, source = "text_file", origin = null)
        val stored = saved.recordIds.singleOrNull()?.let(store::findById)
        if (formatted.length <= CompanionKnowledgeData.MAX_RECORD_TEXT) {
            check(stored?.optString("text") == formatted) { "保存后无法核对原文，请先查询资料库" }
        }
        return JSONObject()
            .put("saved", saved.recordIds.isNotEmpty())
            .put("alreadyExists", !saved.added)
            .apply {
                if (stored != null) put("id", stored.getString("id")).put("revision", PersonalSources.noteRevision(stored))
            }
            .put("recordIds", JSONArray(saved.recordIds))
            .put("layer", "L2_knowledge")
            .put("kind", cleanKind)
            .put("topic", cleanTopic)
            .put("title", cleanTitle.ifBlank { cleanText.lineSequence().firstOrNull().orEmpty().take(36) })
    }

    /** 生成 L2 本地资料库薄地图（主题分布 + 最近收藏标题），注入首轮系统提示词。 */
    fun buildKnowledgeMap(context: Context, maxChars: Int = 340): String {
        val app = context.applicationContext
        if (!CompanionStore(app).knowledgeModelAccess) return ""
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

    internal data class KnowledgeMeta(val kind: String, val topic: String, val title: String, val hasTitle: Boolean = true)

    /** Strip only the generated metadata line, never a user-authored bracketed note. */
    internal fun noteBody(text: String): String {
        val first = text.substringBefore('\n')
        if ('\n' !in text || !first.startsWith("[")) return text
        val header = topicHeaderRegex.matchEntire(first) ?: return text
        if (header.groupValues[1] !in setOf("article", "note", "document", "image", "wiki") ||
            header.groupValues[2].isBlank()) return text
        return text.substringAfter('\n').ifBlank { text }
    }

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
            val given = rest.substringBefore(" #").trim().takeUnless { it.startsWith('#') }.orEmpty()
            val title = given.ifBlank {
                displayName.ifBlank { noteBody(rawText).substringBefore('\n').take(36) }
            }
            return KnowledgeMeta(kind, topic, title, given.isNotBlank() || displayName.isNotBlank())
        }
        val kind = inferKindFromSource(source)
        val topic = when {
            source == "image_analysis" -> "截图识图"
            source == "document" || displayName.endsWith(".pdf", ignoreCase = true) -> "导入文档"
            WhaleShareSource.labels(row).isNotBlank() -> WhaleShareSource.labels(row).split(" ").firstOrNull().orEmpty().ifBlank { "外部收藏" }
            else -> "未归类"
        }
        val title = displayName.ifBlank { firstLine.take(36) }
        return KnowledgeMeta(kind, topic, title, displayName.isNotBlank())
    }

    private fun inferKindFromSource(source: String): String = when (source) {
        "image_analysis" -> "image"
        "document", "text_file" -> "document"
        "shared_text" -> "article"
        else -> "note"
    }

    internal fun buildBestSnippet(text: String, query: String, tokens: List<String>, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val terms = tokens.filter { it.length >= 2 && it !in PersonalQuery.filler }.distinct().take(28)
        val exact = if (query.isBlank()) -1 else text.indexOf(query, ignoreCase = true)
        val starts = linkedSetOf(0)
        if (exact >= 0) {
            starts.clear()
            starts.add((exact - maxChars / 5).coerceAtLeast(0))
        } else {
            // Select the densest passage rather than stopping at the first common word.
            for (term in terms) {
                var at = text.indexOf(term, ignoreCase = true)
                repeat(3) {
                    if (at >= 0) {
                        starts.add((at - maxChars / 5).coerceAtLeast(0))
                        at = text.indexOf(term, at + term.length, ignoreCase = true)
                    }
                }
            }
        }
        val start = starts.maxByOrNull { from ->
            val excerpt = text.substring(from, minOf(text.length, from + maxChars))
            terms.sumOf { if (excerpt.contains(it, ignoreCase = true)) it.length.coerceAtMost(8) else 0 }
        } ?: 0
        val left = if (start > 0 && text[start].isLowSurrogate()) start - 1 else start
        var end = minOf(left + maxChars, text.length)
        if (end > left && text[end - 1].isHighSurrogate()) end--
        return (if (left > 0) "…" else "") + text.substring(left, end) + (if (end < text.length) "…" else "")
    }
}
