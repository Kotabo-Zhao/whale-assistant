package io.deepseekharness.mobile.companion

import org.json.JSONObject
import java.net.URI

/** Concise, concrete operation preview. Never render raw tool payloads or auth headers. */
internal object ApprovalPreview {
    private val spacing = Regex("""\s+""")
    private val hidden = Regex("""[\u0000-\u001F\u007F\u202A-\u202E\u2066-\u2069]""")

    fun describe(call: ToolInvocation, english: Boolean): String {
        val (tool, payload) = call
        val args = runCatching { JSONObject(payload) }.getOrNull() ?: JSONObject()
        fun label(zh: String, en: String) = if (english) en else zh
        fun field(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
            (args.opt(key) as? String)?.replace(hidden, " ")?.replace(spacing, " ")?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        fun host(key: String) = runCatching { URI(field(key)).host }.getOrNull().orEmpty()
        fun describe(action: String, value: String = ""): String {
            if (value.isBlank()) return action
            val snippet = when {
                CompanionStore.sensitive(value) -> label("已隐藏敏感内容", "Sensitive details hidden")
                value.length > 96 -> value.take(95).dropLastWhile { it.isHighSurrogate() } + "…"
                else -> value
            }
            return "$action · $snippet"
        }
        val record = field("id")
        return when (tool) {
            "whale_share_text" -> describe(label("打开系统分享面板", "Open the Android share sheet"), field("text"))
            "whale_share_pack" -> if (field("action").equals("import", true)) label("导入分享码", "Import a shared item")
                else describe(label("生成分享码", "Create a share code"), field("idOrName", "kind"))
            "whale_py_install" -> describe(label("安装 Python 包", "Install Python package"), field("package"))
            "whale_skill_install" -> describe(label("安装技能", "Install skill"), listOf(field("name"), host("url")).filter { it.isNotBlank() }.joinToString(" · "))
            "whale_mcp_add" -> describe(label("连接 MCP 服务", "Connect MCP server"), host("url").ifBlank { field("name", "id") })
            "whale_knowledge_delete" -> describe(label("删除资料", "Delete library item"), record)
            "whale_secretary_delete" -> describe(label("删除待办", "Delete to-do"), record)
            "whale_tool_delete" -> describe(label("删除自建工具", "Delete custom tool"), field("name"))
            "whale_workshop_delete" -> describe(label("删除作品", "Delete project"), record)
            "whale_code_delete" -> describe(label("删除项目文件", "Delete project file"), listOf(field("project"), field("path")).filter { it.isNotBlank() }.joinToString("/"))
            "whale_memory_purge_noise" -> label("清理通知产生的零散记忆", "Remove low-value notification memories")
            "whale_skill_manage" -> describe(label("删除技能", "Remove skill"), field("name"))
            else -> {
                val title = when (WhaleConversationExperience.riskTier(tool, payload)) {
                    WhaleConversationExperience.RiskTier.PAYMENT -> label("涉及付款的操作", "Payment-related action")
                    WhaleConversationExperience.RiskTier.DESTRUCTIVE -> label("删除内容", "Delete content")
                    WhaleConversationExperience.RiskTier.EXTERNAL_SEND -> label("向外发送内容", "Send content")
                    else -> label("继续操作", "Continue")
                }
                describe(title, field("target", "label", "title", "name", "recipient", "task", "text").ifBlank { host("url") })
            }
        }
    }
}
