package io.deepseekharness.mobile.companion

import io.deepseekharness.mobile.companion.WhaleConversationExperience.RiskTier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolInvocationTest {
    private val words = JSONObject().put("query", "转账与支付说明、SMS、发送消息、checkout")
    private fun tier(tool: String, args: JSONObject) = WhaleConversationExperience.riskTier(tool, args.toString())

    @Test fun approvalNamesTheActualOperationWithoutSecretsOrRawToolArguments() {
        fun preview(name: String, args: JSONObject, english: Boolean = false) =
            WhaleConversationExperience.approvalSummary(name, args.toString(), english)
        val share = JSONObject().put("text", "meeting\nnotes")
        val wrapper = JSONObject().put("tool", "whale_share_text").put("argsJson", share.toString())
        assertEquals("打开系统分享面板 · meeting notes", preview("whale_call", wrapper))
        assertEquals("Open the Android share sheet · meeting notes", preview("whale_share_text", share, true))
        assertEquals("已隐藏敏感内容", preview("whale_share_text", share.put("text", "验证码 718294")).substringAfter(" · "))
        val server = JSONObject().put("url", "https://me@example.org/path?key=hidden").put("authHeader", "private")
        assertEquals("连接 MCP 服务 · example.org", preview("whale_mcp_add", server))
        assertEquals("安装 Python 包 · sample", preview("whale_py_install", JSONObject().put("package", "sample")))
        val actual = JSONObject().put("title", "unrelated").put("id", "real-id").put("name", "custom_data")
        assertEquals("删除待办 · real-id", preview("whale_secretary_delete", actual))
        assertEquals("删除自建工具 · custom_data", preview("whale_tool_delete", actual))
        assertEquals("Delete project file · diary/old.txt", preview("whale_code_delete",
            actual.put("project", "diary").put("path", "old.txt"), true))
        val action = JSONObject().put("name", "remove notes").put("action", "disable")
        assertEquals(RiskTier.WRITE_LOCAL, tier("whale_skill_manage", action))
        assertEquals(RiskTier.DESTRUCTIVE, tier("whale_skill_manage", action.put("action", "remove")))
        assertTrue(WhaleConversationExperience.composeAck("Tell me about visiting gardens").isEmpty())
    }

    @Test fun literalQueriesDoNotTurnLocalLookupsOrSavedNotesIntoActions() {
        for (name in listOf("whale_memory_search", "whale_knowledge_search", "whale_knowledge_read",
            "whale_knowledge_list", "whale_tool_catalog", "whale_notifications_read", "whale_secretary_list",
            "whale_schedule_list", "whale_app_settings_get", "whale_phone_apps", "whale_recall")) {
            assertEquals(name, RiskTier.READ, tier(name, words))
            assertEquals(name, RiskTier.READ, tier("whale_call", JSONObject().put("tool", name).put("argsJson", words.toString())))
        }
        val note = JSONObject().put("text", "收到转账短信时给经理发消息")
        assertEquals(RiskTier.WRITE_LOCAL, tier("whale_knowledge_save", note))
        assertEquals(RiskTier.WRITE_LOCAL, tier("whale_secretary_add", note))
        assertEquals(RiskTier.PAYMENT, tier("whale_phone_action", JSONObject().put("target", "确认支付")))
        assertEquals(RiskTier.PAYMENT, tier("custom_knowledge_search", words))
    }

    @Test fun directAndCatalogCallsUseExactlyTheSameArgumentsForReviewStatusAndDispatch() {
        val inner = JSONObject().put("target", "确认支付")
        for (field in listOf("args", "argsJson")) for (asString in listOf(true, false)) {
            val wrapper = JSONObject().put("tool", " whale_phone_action ")
            if (asString) wrapper.put(field, inner.toString()) else wrapper.put(field, inner)
            val invocation = ToolInvocation.resolve("whale_call", wrapper.toString())
            assertEquals(ToolInvocation("whale_phone_action", inner.toString()), invocation)
            assertEquals(invocation, ToolInvocation.unpack(wrapper))
            assertEquals(RiskTier.PAYMENT, tier("whale_call", wrapper))
            assertTrue(WorkStatusPhrase.liveSummary("whale_call", wrapper.toString()).contains("确认支付"))
        }
        val mixed = JSONObject().put("args", inner).put("tool", "whale_phone_action")
            .put("argsJson", """{"target":"目录"}""")
        assertEquals(RiskTier.PAYMENT, tier("whale_call", mixed))
        assertEquals(inner.toString(), ToolInvocation.unpack(mixed)?.arguments)
        assertNull(ToolInvocation.unpack(JSONObject().put("tool", "whale_call")))
        assertNull(ToolInvocation.unpack(JSONObject().put("name", "whale_recall")))
        assertEquals("whale_call", ToolInvocation.resolve("whale_call", "{broken").name)
    }

    @Test fun nestedFieldsAndUnknownPreviewFlagsCannotChangeTheActualAction() {
        val draft = JSONObject().put("tool", "whale_memory_delete").put("text", "hello").put("dryRun", true)
        val call = JSONObject().put("args", draft).put("tool", "whale_share_text")
        assertFalse(WhaleConversationExperience.isUserRequestedMemoryForget("whale_call", call.toString()))
        assertEquals(RiskTier.EXTERNAL_SEND, tier("whale_call", call))
        assertEquals(RiskTier.DESTRUCTIVE, tier("whale_knowledge_delete", draft))
        assertEquals(RiskTier.READ, tier("whale_memory_purge_noise", draft))
        assertEquals(RiskTier.DESTRUCTIVE, tier("whale_memory_purge_noise", JSONObject().put("dry_run", true)))
        assertEquals(RiskTier.PAYMENT, tier("whale_phone_action", draft.put("target", "payment")))
        assertEquals(WhaleConversationExperience.ApprovalRetention.NEVER,
            WhaleConversationExperience.approvalRetention("whale_call", call.toString()))
    }
}
