package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 实体/主题级增量 Wiki 存储（借鉴 Anthropic 2026 论文：一主题一页、逐字保留关键数字与约束、严控体积防博尔赫斯膨胀）。
 */
internal object WhaleTopicWikiStore {
    private const val FILE_NAME = "whale-topic-wiki-v1.json"
    const val MAX_PAGES = 30
    const val MAX_MARKDOWN_CHARS = 2_000

    data class WikiPage(
        val slug: String,
        val title: String,
        val category: String,
        val summary: String,
        val markdown: String,
        val tags: List<String>,
        val sourceMemoryIds: List<String>,
        val verifiedCount: Int,
        val updatedAtMs: Long,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("slug", slug)
            .put("title", title)
            .put("category", category)
            .put("summary", summary)
            .put("markdown", markdown.take(MAX_MARKDOWN_CHARS))
            .put("tags", JSONArray(tags))
            .put("sourceMemoryIds", JSONArray(sourceMemoryIds))
            .put("sourceCount", sourceMemoryIds.size)
            .put("verifiedCount", verifiedCount)
            .put("updatedAtMs", updatedAtMs)

        companion object {
            fun fromJson(obj: JSONObject): WikiPage? {
                val slug = obj.optString("slug").trim()
                val title = obj.optString("title").trim()
                if (slug.isEmpty() || title.isEmpty()) return null
                val tags = buildList {
                    val arr = obj.optJSONArray("tags")
                    if (arr != null) for (i in 0 until arr.length()) arr.optString(i).trim().takeIf(String::isNotEmpty)?.let(::add)
                }
                val ids = buildList {
                    val arr = obj.optJSONArray("sourceMemoryIds")
                    if (arr != null) for (i in 0 until arr.length()) arr.optString(i).trim().takeIf(String::isNotEmpty)?.let(::add)
                }
                return WikiPage(
                    slug = slug,
                    title = title,
                    category = obj.optString("category", "project"),
                    summary = obj.optString("summary", "").trim(),
                    markdown = obj.optString("markdown", "").take(MAX_MARKDOWN_CHARS),
                    tags = tags,
                    sourceMemoryIds = ids,
                    verifiedCount = obj.optInt("verifiedCount", 0),
                    updatedAtMs = obj.optLong("updatedAtMs", 0L),
                )
            }
        }
    }

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    fun list(context: Context): List<WikiPage> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        val arr = runCatching { JSONArray(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray())
        val out = ArrayList<WikiPage>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { WikiPage.fromJson(it) }?.let(out::add)
        }
        return out.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun listJson(context: Context): JSONArray = JSONArray().apply {
        list(context).forEach { put(it.json()) }
    }

    @Synchronized
    fun indexTitles(context: Context, limit: Int = 12): List<String> =
        list(context).take(limit).map { "${it.title}(${it.sourceMemoryIds.size}条)" }

    @Synchronized
    fun saveAll(context: Context, pages: List<WikiPage>) {
        val bounded = pages
            .sortedByDescending { it.verifiedCount * 100 + it.sourceMemoryIds.size * 10 + (it.updatedAtMs / 86_400_000L) }
            .take(MAX_PAGES)
        val arr = JSONArray()
        bounded.forEach { arr.put(it.json()) }
        runCatching {
            val f = file(context)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun delete(context: Context, slug: String): Boolean {
        val clean = slug.trim()
        if (clean.isEmpty()) return false
        val current = list(context)
        val next = current.filterNot { it.slug == clean }
        if (next.size == current.size) return false
        saveAll(context, next)
        return true
    }

    /** 面向 RAG 融合检索的轻量 Wiki 匹配（对应论文 Search + Wiki 53% → 61% 甜点区）。 */
    @Synchronized
    fun searchSnippets(context: Context, query: String, limit: Int = 2, maxChars: Int = 340): List<String> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.length < 2) return emptyList()
        val bigrams = if (q.length >= 2) (0 until q.length - 1).map { q.substring(it, it + 2) }.toSet() else emptySet()
        return list(context).mapNotNull { page ->
            val titleLower = page.title.lowercase(Locale.ROOT)
            val bodyLower = (page.summary + "\n" + page.markdown).lowercase(Locale.ROOT)
            val tagMatch = page.tags.any { t ->
                val tl = t.lowercase(Locale.ROOT)
                q.contains(tl) || tl.contains(q)
            }
            val score = when {
                titleLower.contains(q) || q.contains(titleLower) -> 1.0
                tagMatch -> 0.85
                bodyLower.contains(q) -> 0.72
                bigrams.isNotEmpty() -> {
                    val hits = bigrams.count { bodyLower.contains(it) || titleLower.contains(it) }
                    (hits.toDouble() / bigrams.size.toDouble()) * 0.68
                }
                else -> 0.0
            }
            if (score < 0.24) null else page to score
        }
            .sortedByDescending { it.second }
            .take(limit)
            .map { (page, _) ->
                "【主题百科·${page.title}】${page.summary.ifBlank { page.markdown.replace('\n', ' ') }}".take(maxChars)
            }
    }
}
