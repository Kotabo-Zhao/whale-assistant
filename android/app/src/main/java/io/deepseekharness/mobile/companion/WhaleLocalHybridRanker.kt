package io.deepseekharness.mobile.companion

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 零外部模型、亚毫秒级端侧混合检索重排器（BM25 词法 + CJK 双字/英文词元 TF-Cosine + RRF 融合）。
 *
 * 无需引入几百 MB 的外部向量模型或原生 `.so`，在纯 Kotlin 内显著提升中文同义变体、
 * 模糊表述与长短句混排场景下的本地记忆和资料库召回准确率。
 */
internal object WhaleLocalHybridRanker {

    data class ScoredSnippet(
        val id: String,
        val text: String,
        val score: Double,
    )

    private val NON_WORD = Regex("[^\\p{IsHan}a-z0-9]+")

    /**
     * 提取中英文混合特征：英文按词切分 + 中文提取单字与相邻双字（CJK bigram），
     * 兼顾精确专有名词匹配与中文模糊语义重叠。
     */
    internal fun tokenize(raw: String): List<String> {
        val clean = raw.lowercase().trim()
        if (clean.isEmpty()) return emptyList()
        val out = ArrayList<String>(clean.length)
        val asciiBuf = StringBuilder()
        val hanRun = StringBuilder()

        fun flushAscii() {
            if (asciiBuf.length >= 2) out.add(asciiBuf.toString())
            asciiBuf.setLength(0)
        }

        fun flushHan() {
            val len = hanRun.length
            if (len == 1) {
                out.add(hanRun.toString())
            } else if (len >= 2) {
                // 同时保留中文单字（覆盖非相邻关键词如「喝什么茶」命中「喝无糖乌龙茶」）与双字词元（双倍权重保短语精度）
                for (i in 0 until len) {
                    out.add(hanRun.substring(i, i + 1))
                }
                for (i in 0 until len - 1) {
                    val bi = hanRun.substring(i, i + 2)
                    out.add(bi)
                    out.add(bi)
                }
            }
            hanRun.setLength(0)
        }

        for (ch in clean) {
            when {
                Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN -> {
                    flushAscii()
                    hanRun.append(ch)
                }
                ch in 'a'..'z' || ch in '0'..'9' -> {
                    flushHan()
                    asciiBuf.append(ch)
                }
                else -> {
                    flushAscii()
                    flushHan()
                }
            }
        }
        flushAscii()
        flushHan()
        return out
    }

    /**
     * 对候选片段执行 BM25 + 子词余弦相似度 RRF（Reciprocal Rank Fusion）混合重排。
     */
    fun rerank(
        query: String,
        candidates: List<Pair<String, String>>,
        limit: Int = 5,
    ): List<ScoredSnippet> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val qTokens = tokenize(query)
        if (qTokens.isEmpty()) {
            return candidates.take(limit).map { (id, text) -> ScoredSnippet(id, text, 0.0) }
        }

        val qCounts = qTokens.groupingBy { it }.eachCount()
        val docs = candidates.map { (id, text) ->
            val toks = tokenize(text)
            Triple(id, text, toks)
        }
        val n = docs.size.toDouble()
        val avgLen = (docs.sumOf { it.third.size }.toDouble() / n).coerceAtLeast(1.0)

        // 计算 DF
        val df = HashMap<String, Int>()
        for ((_, _, toks) in docs) {
            for (t in toks.toSet()) {
                df[t] = (df[t] ?: 0) + 1
            }
        }

        val k1 = 1.5
        val b = 0.75
        val bm25Scores = DoubleArray(docs.size)
        val cosScores = DoubleArray(docs.size)

        val qNorm = sqrt(qCounts.values.sumOf { (it * it).toDouble() }).coerceAtLeast(1e-6)
        val normalizedQuery = query.lowercase().replace(NON_WORD, "")

        docs.forEachIndexed { idx, (_, text, toks) ->
            if (toks.isEmpty()) return@forEachIndexed
            val tfMap = toks.groupingBy { it }.eachCount()
            val dl = toks.size.toDouble()

            var bm25 = 0.0
            var dot = 0.0
            for ((qt, qf) in qCounts) {
                val tf = tfMap[qt] ?: continue
                val idf = ln(1.0 + (n - (df[qt] ?: 0) + 0.5) / ((df[qt] ?: 0) + 0.5))
                bm25 += idf * (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * dl / avgLen))
                dot += (qf * tf).toDouble()
            }
            // 精确子串命中加权
            if (normalizedQuery.length >= 2 && text.lowercase().replace(NON_WORD, "").contains(normalizedQuery)) {
                bm25 += 1.25
            }
            val dNorm = sqrt(tfMap.values.sumOf { (it * it).toDouble() }).coerceAtLeast(1e-6)
            bm25Scores[idx] = bm25
            cosScores[idx] = dot / (qNorm * dNorm)
        }

        val bm25Order = docs.indices.sortedByDescending { bm25Scores[it] }
        val cosOrder = docs.indices.sortedByDescending { cosScores[it] }
        val rrf = DoubleArray(docs.size)
        bm25Order.forEachIndexed { rank, docIdx ->
            if (bm25Scores[docIdx] > 0.0) rrf[docIdx] += 1.0 / (40.0 + rank)
        }
        cosOrder.forEachIndexed { rank, docIdx ->
            if (cosScores[docIdx] > 0.0) rrf[docIdx] += 1.0 / (40.0 + rank)
        }

        return docs.indices
            .filter { rrf[it] > 0.0 }
            .sortedWith(compareByDescending<Int> { rrf[it] }.thenByDescending { bm25Scores[it] })
            .take(limit)
            .map { idx -> ScoredSnippet(docs[idx].first, docs[idx].second, rrf[idx]) }
    }
}
