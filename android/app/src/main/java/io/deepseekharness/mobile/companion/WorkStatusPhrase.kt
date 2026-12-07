package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

/**
 * 给界面看的一句状态。工具名、参数 JSON 和模型思考原文都不从这里出去。
 * DeepSeek 还要求下一轮请求不要带回 reasoning_content，否则前缀缓存对不齐。
 */
internal object WorkStatusPhrase {
    const val THINKING = "正在想"
    const val LOOKUP = "正在查资料"
    const val READING = "正在读网页"
    const val SYNTHESIS = "正在整理结果"
    const val WAITING = "正在等你确认"
    const val ADJUSTING = "正在调整"
    const val STOPPING = "正在停下来"
    const val WRITING = "正在写东西"
    const val SCREEN = "正在看屏幕"
    const val BACKGROUND = "正在安排后台"

    private val KNOWN = setOf(THINKING, LOOKUP, READING, SYNTHESIS, WAITING, ADJUSTING, STOPPING, WRITING, SCREEN, BACKGROUND)
    private val TOOL = Regex("""whale_[a-z0-9_]+|mcp__[A-Za-z0-9_]+""", RegexOption.IGNORE_CASE)

    fun forTool(fnName: String, args: String = ""): String {
        val raw = fnName.trim()
        val name = if (raw.equals("whale_call", ignoreCase = true)) innerName(args) ?: raw else raw
        val inner = name.lowercase()
        return when {
            inner.contains("web_fetch") || inner.contains("web_render") || inner.contains("image_search") -> READING
            inner.contains("web_search") || inner.contains("recall") || inner.contains("memory") ||
                inner.contains("knowledge") || inner.contains("owner_") || inner.endsWith("owner") -> LOOKUP
            inner.contains("code_") || inner.contains("py_") || inner.contains("file_") ||
                inner.contains("html_to_pdf") || inner.contains("remote_exec") -> WRITING
            inner.contains("phone") || inner.contains("virtual_screen") -> SCREEN
            inner.contains("worker") || inner.contains("execution_router") -> BACKGROUND
            inner.contains("secretary") || inner.contains("calendar") || inner.contains("todo") ||
                inner.contains("goal") || inner.contains("schedule") -> SYNTHESIS
            inner.contains("mcp") -> LOOKUP
            else -> THINKING
        }
    }

    fun forTools(names: List<String>): String {
        val phrases = names.map { forTool(it) }.distinct()
        return when (phrases.size) {
            0 -> THINKING
            1 -> phrases.first()
            else -> SYNTHESIS
        }
    }

    /** 通知、桌宠和后台卡片上的一行。已经是人话就保留，夹着工具名就换掉。 */
    fun forDisplay(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return THINKING
        val stage = Regex("""^阶段\s*(\d+)\s*·\s*(.+)$""").find(value)
        val body = stage?.groupValues?.get(2)?.trim() ?: value
        val phrase = phraseOf(body)
        val prefix = stage?.let { "阶段 ${it.groupValues[1]} · " }.orEmpty()
        return (prefix + phrase).take(40)
    }

    fun milestoneText(label: String, tool: String): String {
        val trimmed = label.trim()
        if (trimmed.isNotEmpty() && TOOL.find(trimmed) == null && !trimmed.contains('{') && !trimmed.contains('[')) {
            return trimmed.take(40)
        }
        return forTool(tool.ifBlank { trimmed })
    }

    private fun phraseOf(value: String): String {
        if (value in KNOWN) return value
        if (value.startsWith("step:")) return SYNTHESIS
        fromEnginePhase(value)?.let { return it }
        TOOL.find(value)?.value?.let { return forTool(it) }
        if (value.contains('{') || value.contains('[')) return THINKING
        if (value.contains("执行工具") || Regex("""第\s*\d+\s*轮""").containsMatchIn(value)) return THINKING
        return value
    }

    private fun fromEnginePhase(raw: String): String? {
        val value = raw.trim()
        val lower = value.lowercase()
        when (lower) {
            "thinking", "reasoning" -> return THINKING
            "synthesizing" -> return SYNTHESIS
            "steering", "restarting" -> return ADJUSTING
            "cancelling" -> return STOPPING
            "approval" -> return WAITING
        }
        if (lower.startsWith("analyzing")) return SYNTHESIS
        if (value.contains('|')) {
            val cat = value.substringBefore('|').trim()
            val text = value.substringAfter('|').trim()
            if (text in KNOWN) return text
            if (cat == "confirm") return WAITING
            if (cat == "analyzing" || cat == "synthesizing") return SYNTHESIS
            TOOL.find(text)?.value?.let { return forTool(it) }
            return when (cat.lowercase()) {
                "web" -> if (text.contains("抓取") || text.contains("渲染") || text.contains("网页")) READING else LOOKUP
                "memory" -> LOOKUP
                "code", "file" -> WRITING
                "phone" -> SCREEN
                "worker" -> if (text.contains("并行")) LOOKUP else BACKGROUND
                "tasks" -> SYNTHESIS
                else -> THINKING
            }
        }
        if (value.contains("轮") && value.contains("生成")) return SYNTHESIS
        if (value.contains("轮") && value.contains("推理")) return THINKING
        if (value.contains("确认")) return WAITING
        if (value.contains("并行")) return LOOKUP
        return null
    }

    private fun innerName(args: String): String? =
        Regex(""""(?:name|tool)"\s*:\s*"([^"]+)"""").find(args)?.groupValues?.get(1)
}

/** 带工具调用的助手消息写回上下文时，不附带 reasoning_content。 */
internal object HistoryPayload {
    fun assistantToolTurn(content: String, toolCalls: JSONArray): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", if (content.isEmpty()) JSONObject.NULL else content)
            .put("tool_calls", toolCalls)
}
