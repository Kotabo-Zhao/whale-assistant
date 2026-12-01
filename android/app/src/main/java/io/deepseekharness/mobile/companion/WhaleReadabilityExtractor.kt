package io.deepseekharness.mobile.companion

import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 零外部模型、基于内置 Jsoup 的 Readability 正文提纯与 Markdown 转换器。
 *
 * 自动剥离导航栏、页脚、侧边栏、广告与评论噪声，按正文密度定位核心文章容器，
 * 保留标题层级、段落、列表与代码块结构并输出紧凑干净的 Markdown，大幅减少大模型阅读网页的 Token 浪费。
 */
internal object WhaleReadabilityExtractor {

    private const val NOISE_SELECTORS =
        "script, style, noscript, svg, iframe, canvas, nav, footer, header, aside, form, " +
            "[role='navigation'], [role='banner'], [role='complementary'], " +
            ".nav, .navbar, .footer, .sidebar, .ad, .ads, .advertisement, .cookie-banner, .popup, .modal"

    data class ExtractedArticle(
        val title: String,
        val markdown: String,
    )

    fun extractToMarkdown(rawHtml: String, maxChars: Int = 6_000): ExtractedArticle {
        val doc = Jsoup.parse(rawHtml)
        val title = doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf(String::isNotEmpty)
            ?: doc.title().trim()

        doc.select(NOISE_SELECTORS).remove()

        val root = selectBestContentRoot(doc.body()) ?: doc.body()
        val md = renderElementToMarkdown(root)
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
            .take(maxChars.coerceAtLeast(200))

        return ExtractedArticle(title = title.take(160), markdown = md)
    }

    private fun selectBestContentRoot(body: Element?): Element? {
        if (body == null) return null
        body.selectFirst("article, main, [role='main']")?.let { semantic ->
            if (semantic.text().trim().length >= 160) return semantic
        }
        var best: Element = body
        var bestScore = -1.0
        for (candidate in body.select("div, section")) {
            val textLen = candidate.text().trim().length
            if (textLen < 120) continue
            val pCount = candidate.select("p").size
            val linkTextLen = candidate.select("a").sumOf { it.text().length }
            val linkDensity = linkTextLen.toDouble() / textLen.toDouble().coerceAtLeast(1.0)
            if (linkDensity > 0.55) continue
            val score = textLen * (1.0 - linkDensity) + pCount * 40.0
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    private fun renderElementToMarkdown(root: Element?): String {
        if (root == null) return ""
        val sb = StringBuilder(2048)
        val blocks = root.select("h1, h2, h3, h4, p, li, pre, blockquote")
        if (blocks.isEmpty()) {
            return root.text().replace(Regex("\\s+"), " ").trim()
        }
        val seen = HashSet<String>(blocks.size)
        for (el in blocks) {
            val tag = el.tagName().lowercase()
            val text = if (tag == "pre") el.text().trim() else el.text().replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty() || !seen.add("$tag:$text")) continue
            when (tag) {
                "h1" -> sb.append("# ").append(text).append("\n\n")
                "h2" -> sb.append("## ").append(text).append("\n\n")
                "h3", "h4" -> sb.append("### ").append(text).append("\n\n")
                "li" -> sb.append("- ").append(text).append("\n")
                "blockquote" -> sb.append("> ").append(text).append("\n\n")
                "pre" -> sb.append("```\n").append(text.take(1200)).append("\n```\n\n")
                else -> if (text.length >= 2) sb.append(text).append("\n\n")
            }
        }
        return sb.toString()
    }
}
