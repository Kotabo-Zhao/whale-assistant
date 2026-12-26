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


    /** 带真实上下文摘要的一行状态（不含原始工具名、JSON 或敏感字段）。 */
    fun liveSummary(fnName: String, args: String = ""): String {
        val base = forTool(fnName, args)
        val hint = extractHumanHint(fnName, args)
        return if (hint.isNullOrBlank()) base else "$base · $hint"
    }

    /** 并行执行多个工具时的真实摘要。 */
    fun parallelSummary(names: List<String>): String {
        val base = forTools(names)
        return if (names.size > 1) "$base · ${names.size} 项并行" else base
    }

    private fun extractHumanHint(fnName: String, args: String): String? {
        if (args.isBlank()) return null
        val obj = runCatching { JSONObject(args) }.getOrNull() ?: return null
        val raw = fnName.trim().lowercase()
        val wrapped = if (raw == "whale_call") ToolInvocation.unpack(obj) else null
        val inner = wrapped?.name?.lowercase() ?: if (raw == "whale_call") obj.optString("name").lowercase() else raw
        val payload = if (wrapped != null) runCatching { JSONObject(wrapped.arguments) }.getOrNull() ?: return null
            else obj.optJSONObject("arguments") ?: obj.optJSONObject("args") ?: obj

        // 1. 网页读取：提取干净域名
        if (inner.contains("web_fetch") || inner.contains("web_render") || inner.contains("browser")) {
            val url = payload.optString("url", payload.optString("uri", "")).trim()
            val host = Regex("""^https?://(?:www\.)?([^/\s:?#]+)""", RegexOption.IGNORE_CASE)
                .find(url)?.groupValues?.get(1)
            if (!host.isNullOrBlank()) return host.take(20)
        }
        // 2. 搜索 / 记忆 / 知识库：提取查询词
        if (inner.contains("search") || inner.contains("recall") || inner.contains("memory") || inner.contains("knowledge")) {
            val q = listOf("query", "q", "keyword", "keywords", "topic", "text")
                .firstNotNullOfOrNull { key -> payload.optString(key, "").trim().takeIf { it.isNotEmpty() } }
            if (!q.isNullOrBlank() && TOOL.find(q) == null && !q.contains('{')) {
                val clean = q.replace(Regex("""\s+"""), " ").take(12)
                return "「$clean」"
            }
        }
        // 3. 文件 / 代码：提取文件名
        if (inner.contains("file_") || inner.contains("code_") || inner.contains("py_") || inner.contains("html_to_pdf")) {
            val path = listOf("path", "file", "filename", "output_path", "target")
                .firstNotNullOfOrNull { key -> payload.optString(key, "").trim().takeIf { it.isNotEmpty() } }
            if (!path.isNullOrBlank()) {
                val baseName = path.substringAfterLast('/').substringAfterLast('\\').trim()
                if (baseName.isNotEmpty() && TOOL.find(baseName) == null) return baseName.take(18)
            }
            if (inner.contains("py_") || inner.contains("code_")) return "脚本运算"
        }
        // 4. 手机操作：提取目标应用名
        if (inner.contains("phone") || inner.contains("virtual_screen")) {
            val app = listOf("app", "app_name", "target", "label")
                .firstNotNullOfOrNull { key -> payload.optString(key, "").trim().takeIf { it.isNotEmpty() } }
            if (!app.isNullOrBlank() && TOOL.find(app) == null && !app.contains('{')) return app.take(12)
        }
        // 5. 日程 / 待办 / 目标：提取标题
        if (inner.contains("calendar") || inner.contains("todo") || inner.contains("schedule") || inner.contains("goal") || inner.contains("secretary")) {
            val title = listOf("title", "summary", "name", "task")
                .firstNotNullOfOrNull { key -> payload.optString(key, "").trim().takeIf { it.isNotEmpty() } }
            if (!title.isNullOrBlank() && TOOL.find(title) == null && !title.contains('{')) return title.take(14)
        }
        return null
    }

    private fun innerName(args: String): String? = runCatching {
        val obj = JSONObject(args)
        ToolInvocation.unpack(obj)?.name ?: obj.optString("name").trim().ifEmpty { null }
    }.getOrNull()
}

/** 带工具调用的助手消息写回上下文时，不附带 reasoning_content。 */
internal object HistoryPayload {
    fun assistantToolTurn(content: String, toolCalls: JSONArray): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", if (content.isEmpty()) JSONObject.NULL else content)
            .put("tool_calls", toolCalls)
}
