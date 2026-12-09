package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedRecallEngineTest {

    @Test
    fun tokenizeQuerySplitsMixedChineseAndEnglishTerms() {
        val tokens = UnifiedRecallEngine.tokenizeQuery("像素主题 字体 Kotlin 复盘")
        assertTrue(tokens.contains("像素主题"))
        assertTrue(tokens.contains("字体"))
        assertTrue(tokens.contains("kotlin"))
        assertTrue(tokens.contains("复盘"))
        assertTrue(tokens.contains("像素"))
    }

    @Test
    fun parseKnowledgeMetaExtractsStructuredHeader() {
        val row = JSONObject()
            .put("text", "[article/技术] Kotlin 协程并发实践 #kotlin #android\n正文内容")
            .put("source", "whale_native_chat")
        val meta = UnifiedRecallEngine.parseKnowledgeMeta(row)
        assertEquals("article", meta.kind)
        assertEquals("技术", meta.topic)
        assertEquals("Kotlin 协程并发实践", meta.title)
    }

    @Test
    fun taxonomyClassifyDoesNotHijackProjectWithGenericMust() {
        val proj = WhaleMemoryTaxonomy.classify("正在开发 Whale 项目，这个架构重构方案必须用 Kotlin 实现")
        assertEquals(WhaleMemoryTaxonomy.Category.PROJECT, proj)

        val constraint = WhaleMemoryTaxonomy.classify("海鲜过敏，平时不要给我推任何海鲜餐厅")
        assertEquals(WhaleMemoryTaxonomy.Category.CONSTRAINT, constraint)
    }

    @Test
    fun hybridRankMatchesMultiTermQueryAndExcludesSuperseded() {
        val active = JSONObject()
            .put("id", "m1")
            .put("text", "用户偏好 16-bit 像素主题与等宽字体，追求复古质感")
            .put("salience", 4)
            .put("updatedAt", System.currentTimeMillis())
        val superseded = JSONObject()
            .put("id", "m2")
            .put("text", "用户偏好 16-bit 像素主题与旧字体")
            .put("supersededBy", "m1")
            .put("updatedAt", System.currentTimeMillis())

        val ranked = WhaleMemoryTaxonomy.hybridRank(
            rows = listOf(active, superseded),
            query = "像素 字体",
            includeExpired = false,
            limit = 5,
        )
        assertEquals(1, ranked.size)
        assertEquals("m1", ranked.first().getString("id"))
        assertFalse(ranked.any { it.getString("id") == "m2" })
    }
}
