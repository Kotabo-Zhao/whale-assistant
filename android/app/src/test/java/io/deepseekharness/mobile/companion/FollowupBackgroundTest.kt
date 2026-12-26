package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FollowupBackgroundTest {
    private val request = "青芜出差想买高铁票，需要确定出发的车次。"
    private fun memory(text: String, id: String = "memory") = JSONObject().put("id", id).put("text", text)
        .put("revision", "b".repeat(64)).put("status", "confirmed")
    private fun task(text: String, state: String = "open") = JSONObject().put("state", state).put("title", text)
        .put("sourceSession", "private-conversation").put("note", "额外备注不能进入主动推荐")
    private fun field(name: String, text: String, state: String = "confirmed") =
        JSONObject().put("field", name).put("value", text).put("state", state)
    private fun owner() = JSONObject().put("memoryAllowed", true).put("tasksAllowed", true)
        .put("clock", JSONObject().put("nowMs", 10L))
        .put("briefings", JSONArray().put("其他会话中的工作简报"))
        .put("profile", JSONObject().put("fields", JSONArray().put(field("preferred_name", "林林"))
            .put(field("language", "英语", "pending")).put(field("location", "西安"))))
        .put("secretary", JSONObject().put("items", JSONArray().put(task("青芜出差核对酒店")).put(task("图书馆还书")))
            .put("closedMatters", JSONArray().put(task("青芜出差审批", "done")).put(task("取样品", "done"))))

    @Test fun onlyRelatedConfirmedFactsAndTasksArePassedToTheModel() {
        val recall = JSONObject().put("memories", JSONArray()
            .put(memory("青芜出差先买飞机票", "old").put("supersededBy", "memory"))
            .put(memory("青芜出差坐大巴", "pending").put("status", "pending"))
            .put(memory("我出差坐高铁喜欢靠过道。")).put(memory("我喜欢奶茶", "tea")))
        val selection = FollowupBackground.select(request, owner(), recall)
        val data = selection.prompt.toString()
        for (expected in listOf("林林", "靠过道", "青芜出差核对酒店", "青芜出差审批")) assertTrue(expected, data.contains(expected))
        for (unrelated in listOf("西安", "工作简报", "取样品", "额外备注", "会话", "奶茶", "大巴", "飞机票", "英语", "private", "revision")) {
            assertFalse(unrelated, data.contains(unrelated))
        }
        val proof = selection.proof!!
        assertEquals(1, proof.getJSONArray("memories").length())
        assertFalse(proof.toString().contains("青芜") || proof.toString().contains("林林") || proof.toString().contains("高铁"))
        val later = owner().put("briefings", JSONArray().put("新简报")).put("clock", JSONObject().put("nowMs", 55L))
        assertEquals(proof.toString(), FollowupBackground.select(request, later, recall).proof.toString())
        val off = FollowupBackground.select(request, owner().put("memoryAllowed", false), recall)
        assertNull(off.proof)
        assertEquals(0, off.prompt.length())
    }

    @Test fun expiredTopicsAndReplacedFactsCanNeverStartAConversation() {
        for (row in listOf(memory("到期了").put("expiresAtMs", 1), memory("未生效").put("validFrom", Long.MAX_VALUE),
                memory("被替换").put("supersededBy", "id2"), memory("失效了").put("validUntilMs", 3),
                memory("错误事实").put("verification", "refuted"))) {
            assertNull(row.toString(), PetInitiative.topic(row))
            assertNull(CompanionBubbleChatPolicy.proactiveMemory(JSONArray().put(row)))
        }
        assertNotNull(PetInitiative.topic(memory("有效偏好")))
    }

    @Test fun aQuoteIsNotPermissionToInventAnActionOrAChangedTime() {
        val chat = PetContextFollowup.Chat("pet", 2L, 1L, "hash", listOf(CompanionBubbleChat.Message("user", request)))
        val evidence = PetContextFollowup.Evidence(chat, "id", "digest", "青芜周三 10:30 的高铁有票，票价 125 元。")
        fun proposed(text: String) = PetContextFollowup.question(JSONObject().put("speak", true)
            .put("chatQuote", "青芜出差").put("noteQuote", "周三 10:30 的高铁有票").put("question", text).toString(), evidence)
        assertNotNull(proposed("周三 10：30 的高铁有票，要我整理乘车信息吗？"))
        assertNull(proposed("周六 10:30 的高铁有票，要我整理信息吗？"))
        assertNull(proposed("周三 10:00 的高铁有票，要我整理信息吗？"))
        assertNull(proposed("票价 25 元，要我整理信息吗？"))
        assertNull(proposed("我已经为你订好了高铁票，要我加到日程吗？"))
    }
}
