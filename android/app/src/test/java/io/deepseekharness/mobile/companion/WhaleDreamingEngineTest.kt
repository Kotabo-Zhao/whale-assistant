package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleDreamingEngineTest {

    @Test
    fun analyzeMergesDuplicatesDetectsConflictsPromotesVerifiedAndBuildsTopicWiki() {
        val now = 1_800_000_000_000L
        val oldTs = now - 60L * 86_400_000L
        val memories = listOf(
            // 重复对（高相似度）
            JSONObject().put("id", "m1").put("text", "海思数字IC面试重点复习 5G NR 基带 MIMO 检测算法").put("salience", 4).put("updatedAt", now - 1_000L),
            JSONObject().put("id", "m2").put("text", "海思数字IC面试重点复习 5G NR 基带 MIMO 检测算法。").put("salience", 3).put("updatedAt", now - 5_000L),
            // 同主题项目补充（触发 Wiki 聚合）
            JSONObject().put("id", "m3").put("text", "5G 基带链路预算与 Makalu V3 架构笔记整理完毕").put("salience", 4).put("pinned", true).put("updatedAt", now - 2_000L),
            // 同实体冲突对（偏好反转）
            JSONObject().put("id", "m4").put("text", "习惯每天上午喝冰美式咖啡").put("salience", 3).put("updatedAt", now - 10_000L),
            JSONObject().put("id", "m5").put("text", "医生叮嘱以后不要喝咖啡了").put("salience", 4).put("updatedAt", now - 500L),
            // 陈旧低权重未验证条目
            JSONObject().put("id", "m6").put("text", "路过楼下便利店买了瓶矿泉水").put("salience", 1).put("updatedAt", oldTs),
        )
        val transcripts = listOf(
            JSONObject().put("role", "user").put("text", "记住：海思数字IC面试重点复习 5G NR 基带 MIMO 检测算法"),
        )

        val analysis = WhaleDreamingEngine.analyze(memories, transcripts, nowMs = now)

        assertTrue("Duplicate m2 should be superseded by m1", analysis.autoSupersedeMap["m2"] == "m1")
        assertTrue("m1 should be promoted to verified from user transcript", "m1" in analysis.autoVerifyIds)
        assertTrue("Coffee conflict should be surfaced", analysis.conflicts.any { it.olderId == "m4" && it.newerId == "m5" })
        assertTrue("Old low-salience m6 should be flagged stale", analysis.staleItems.any { it.id == "m6" })
        assertTrue("Topic wiki should synthesize 5G/project page", analysis.wikiPages.isNotEmpty())
        assertTrue(analysis.wikiPages.all { it.markdown.length <= WhaleTopicWikiStore.MAX_MARKDOWN_CHARS })
    }

    @Test
    fun thinIndexRespectsCharacterBudgetAndListsVerifiedConstraintsAndWikis() {
        val now = 1_800_000_000_000L
        val rows = listOf(
            JSONObject().put("id", "c1").put("text", "回答不要使用多余废话，必须直接给结论").put("pinned", true).put("updatedAt", now),
            JSONObject().put("id", "p1").put("text", "正在推进鲸鱼助手 Android 记忆系统 V3 架构升级").put("salience", 4).put("updatedAt", now),
            JSONObject().put("id", "r1").put("text", "已被推翻的旧猜测").put("verification", "refuted").put("updatedAt", now),
        )
        val index = WhaleMemoryTaxonomy.buildThinIndex(
            rows = rows,
            wikiTitles = listOf("5G(3条)", "鲸鱼助手(4条)"),
            maxChars = 600,
            nowMs = now,
        )
        assertTrue(index.length <= 600)
        assertTrue(index.contains("回答不要使用多余废话"))
        assertTrue(index.contains("鲸鱼助手(4条)"))
        assertFalse("Refuted memory must not appear in thin index", index.contains("已被推翻的旧猜测"))
        assertEquals(WhaleMemoryTaxonomy.Verification.REFUTED.key, WhaleMemoryTaxonomy.enrichRow(JSONObject(rows[2].toString())).optString("verification"))
    }
}
