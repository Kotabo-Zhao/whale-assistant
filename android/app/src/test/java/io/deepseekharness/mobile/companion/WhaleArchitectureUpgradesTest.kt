package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleArchitectureUpgradesTest {

    @Test
    fun localHybridRankerReranksChineseAndEnglishMemoriesWithoutExternalModels() {
        val candidates = listOf(
            "m1" to "喜欢喝无糖乌龙茶，晚上偏好高蛋白轻食",
            "m2" to "深耕 4G/5G 基带数字芯片设计，近期在做架构复盘",
            "m3" to "每天晚上 23:30 后复盘，次日 08:30 起床",
        )
        val hits = WhaleLocalHybridRanker.rerank("基带数字芯片架构", candidates, limit = 2)
        assertTrue(hits.isNotEmpty())
        assertEquals("m2", hits.first().id)

        val dietHits = WhaleLocalHybridRanker.rerank("喝什么茶", candidates, limit = 1)
        assertEquals("m1", dietHits.first().id)
    }

    @Test
    fun readabilityExtractorStripsNavAndAdsAndProducesCleanMarkdown() {
        val html = """
            <html>
              <head><title>鲸鱼架构升级笔记</title></head>
              <body>
                <nav><a href="/">首页</a><a href="/about">关于我们</a><a href="/login">登录</a></nav>
                <div class="ads">点击领取大额优惠券广告</div>
                <article>
                  <h1>零外部模型端侧架构</h1>
                  <p>通过端侧 BM25 与子词余弦融合，可以在不引入百兆模型的前提下显著提升中文记忆召回精度。</p>
                  <h2>核心优势</h2>
                  <ul>
                    <li>零 API 额外成本</li>
                    <li>亚毫秒本地响应</li>
                  </ul>
                </article>
                <footer>Copyright 2026</footer>
              </body>
            </html>
        """.trimIndent()

        val extracted = WhaleReadabilityExtractor.extractToMarkdown(html, maxChars = 2000)
        assertEquals("零外部模型端侧架构", extracted.title)
        assertTrue(extracted.markdown.contains("# 零外部模型端侧架构"))
        assertTrue(extracted.markdown.contains("## 核心优势"))
        assertTrue(extracted.markdown.contains("- 零 API 额外成本"))
        assertFalse(extracted.markdown.contains("优惠券广告"))
        assertFalse(extracted.markdown.contains("Copyright 2026"))
    }
}
