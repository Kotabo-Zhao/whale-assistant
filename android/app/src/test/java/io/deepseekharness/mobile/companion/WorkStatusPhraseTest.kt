package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WorkStatusPhraseTest {
    @Test
    fun toolNamesBecomeShortPhrases() {
        assertEquals("正在查资料", WorkStatusPhrase.forTool("whale_web_search"))
        assertEquals("正在查资料", WorkStatusPhrase.forTool("whale_knowledge_save"))
        assertEquals("正在读网页", WorkStatusPhrase.forTool("whale_web_fetch"))
        assertEquals("正在读网页", WorkStatusPhrase.forTool("whale_web_render"))
        assertEquals("正在写东西", WorkStatusPhrase.forTool("whale_code_run"))
        assertEquals("正在看屏幕", WorkStatusPhrase.forTool("whale_phone_tap"))
        assertEquals("正在安排后台", WorkStatusPhrase.forTool("whale_worker_submit"))
        assertEquals("正在整理结果", WorkStatusPhrase.forTool("whale_todo_write"))
        assertEquals("正在读网页", WorkStatusPhrase.forTool("whale_call", """{"name":"whale_web_fetch"}"""))
    }

    @Test
    fun displayLinesNeverLeakToolNamesOrJson() {
        val samples = listOf(
            "thinking|理解你的问题并规划步骤",
            "analyzing|分析「whale_web_search」结果，决定下一步",
            "正在执行工具：whale_code_run",
            "web|抓取网页 example.com",
            "第 4 轮推理中…",
            "第 2 轮生成回复中…",
            """{"name":"whale_memory_save"}""",
            "step:whale_phone_tap",
            "confirm|请确认是否执行 whale_share_text",
        )
        for (sample in samples) {
            val shown = WorkStatusPhrase.forDisplay(sample)
            assertFalse(shown, shown.contains("whale_"))
            assertFalse(shown, shown.contains("{"))
            assertFalse(shown, shown.contains("mcp__"))
        }
        assertEquals("正在想", WorkStatusPhrase.forDisplay("thinking|理解你的问题并规划步骤"))
        assertEquals("正在读网页", WorkStatusPhrase.forDisplay("web|抓取网页 example.com"))
        assertEquals("正在等你确认", WorkStatusPhrase.forDisplay("confirm|请确认是否执行 whale_share_text"))
        assertEquals("准备执行", WorkStatusPhrase.forDisplay("准备执行"))
        assertEquals("对照完上周的三份会议纪要", WorkStatusPhrase.forDisplay("对照完上周的三份会议纪要"))
        assertEquals("阶段 2 · 正在查资料", WorkStatusPhrase.forDisplay("阶段 2 · 正在查资料"))
        assertEquals("正在查资料", WorkStatusPhrase.milestoneText("", "whale_web_search"))
        assertEquals("查到三篇", WorkStatusPhrase.milestoneText("查到三篇", "whale_web_search"))
    }

    @Test
    fun assistantHistoryDropsReasoningContent() {
        val calls = JSONArray().put(JSONObject().put("id", "call-1"))
        val msg = HistoryPayload.assistantToolTurn("先查一下", calls)
        assertEquals("assistant", msg.getString("role"))
        assertEquals("先查一下", msg.getString("content"))
        assertFalse(msg.has("reasoning_content"))
        assertFalse(msg.toString().contains("reasoning"))
        val blank = HistoryPayload.assistantToolTurn("", calls)
        assertEquals(JSONObject.NULL, blank.get("content"))
        assertFalse(blank.has("reasoning_content"))
    }
}
