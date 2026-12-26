package io.deepseekharness.mobile.companion

import org.json.JSONObject

/**
 * 对话体验的纯规则：开工确认、里程碑、风险分级、慢工具转后台、胶囊按需、恢复判断。
 * 不碰网络和界面，方便单测。引擎只负责在对应挂接点调用。
 */
internal object WhaleConversationExperience {
    enum class RiskTier(val rank: Int) {
        READ(0),
        WRITE_LOCAL(1),
        EXTERNAL_SEND(2),
        DESTRUCTIVE(3),
        PAYMENT(4),
    }

    const val SLOW_TOOL_HANDOFF_MS = 25_000L
    const val RECOVERY_MAX_AGE_MS = 2L * 60L * 60L * 1000L

    val SLOW_HANDOFF_TOOLS = setOf(
        "whale_web_fetch",
        "whale_mcp_call",
        "whale_web_search",
        "whale_web_render",
        "whale_code_run",
        "whale_image_search",
        "whale_html_to_pdf",
        "whale_knowledge_read",
        "whale_remote_exec",
        "whale_remote_mcp",
    )

    // Only exact, single-purpose registry entries. A query, label or saved note is data,
    // even if it mentions a payment or an SMS. Never infer capabilities from name suffixes.
    private val LOCAL_LOOKUPS = setOf(
        "whale_recall", "whale_memory_search", "whale_memory_digest", "whale_memory_thin_index",
        "whale_knowledge_search", "whale_knowledge_list", "whale_knowledge_read",
        "whale_app_settings_get", "whale_device_status", "whale_device_battery", "whale_phone_apps",
        "whale_schedule_list", "whale_secretary_list", "whale_goal_list", "whale_playbook_list",
        "whale_persona_list", "whale_tool_catalog", "whale_tools_expand", "whale_tool_list",
        "whale_calendar_read", "whale_notifications_read",
    )
    private val LOCAL_RECORDS = setOf(
        "whale_memory_save", "whale_memory_update", "whale_knowledge_save", "whale_knowledge_edit",
        "whale_secretary_add", "whale_secretary_complete",
    )
    private val MEMORY_PREVIEWS = setOf("whale_memory_purge_noise", "whale_memory_consolidate")

    private val DELETE_TOOLS = setOf(
        "whale_memory_delete",
        "whale_memory_purge_noise",
        "whale_knowledge_delete",
        "whale_secretary_delete",
        "whale_tool_delete",
        "whale_workshop_delete",
        "whale_code_delete",
        "whale_skill_manage",
    )

    private val SEND_TOOLS = setOf(
        "whale_share_text",
        "whale_share_pack",
    )

    private val INSTALL_TOOLS = setOf(
        "whale_py_install",
        "whale_skill_install",
        "whale_mcp_add",
    )

    fun communicationGuidelines(): String = """
        【沟通准则】
        1. 收到需要调用工具的请求时，先用一句话（≤20 字）说出你要做的第一步，再调用工具。
        2. 长任务中只在出结果、遇阻塞、改变计划时用一句话汇报，不逐条复述工具调用。
        3. 先给结论再给细节；日常回复 1–3 句；不同的事分成短段。
        4. 区分「已验证」和「未验证」：没实际跑过、没读到的内容，明确说没验证。
        5. 快捷回复胶囊只在确有明确下一步时输出，不是每条都带。
        6. 预计超过约 30 秒或多步骤时，先说一句再调用 whale_worker_submit 转到后台；用户说「在后台」时系统也会直接派发。
        7. 对外发消息、付款和不可恢复的删除每次都要主人确认。主人亲口说忘掉的本地记忆会立刻删除并可以撤销，不要再为这件事要一张确认卡。安装类操作确认后 12 小时内可以记住，过期重新问。
    """.trimIndent()

    fun composeAck(userMessage: String, plannedFirstStep: String = ""): String {
        val step = plannedFirstStep.trim()
        if (step.isNotEmpty()) {
            val line = if (step.startsWith("我")) step else "我先$step"
            return line.take(20)
        }
        val q = userMessage.trim()
        if (q.length <= 6 && listOf("你好", "嗨", "在吗", "早安", "晚安", "hello", "hi").any { q.contains(it, ignoreCase = true) }) {
            return ""
        }
        val template = when {
            q.contains("电量") || q.contains("状态") -> "我先看下设备状态"
            q.contains("记忆") || q.contains("记住") -> "我先查一下记忆"
            q.contains("待办") || q.contains("日程") || q.contains("提醒") || q.contains("闹钟") -> "我先看下日程待办"
            q.contains("后台") -> "我先放到后台做"
            q.contains("搜索") || q.contains("查") -> "我先去查证一下"
            q.contains("删除") || q.contains("支付") || q.contains("付款") || q.contains("发送") || q.contains("安装") -> "我先等你确认"
            q.length <= 4 -> ""
            else -> "我先处理这一步"
        }
        return template.take(20)
    }

    /** 带工具调用的那一轮文字要留下，不能被最后一轮终稿替换。 */
    fun retainSpokenBeforeTools(toolRoundContent: String, finalRoundContent: String): List<String> {
        val out = ArrayList<String>(2)
        val interim = toolRoundContent.trim()
        val finalText = finalRoundContent.trim()
        if (interim.isNotEmpty()) out.add(interim)
        if (finalText.isNotEmpty() && finalText != interim) out.add(finalText)
        return out
    }

    data class Milestone(val text: String, val level: String)

    fun classifyMilestone(tool: String, ok: Boolean, label: String): Milestone? {
        val clean = WorkStatusPhrase.milestoneText(label, tool)
        if (!ok) return Milestone(clean, "blocker")
        if (tool == "whale_todo_write" || tool == "whale_worker_submit" || tool == "whale_execution_router") {
            return Milestone(clean, "plan")
        }
        if (tool in SLOW_HANDOFF_TOOLS || tool == "whale_device_status" || tool == "whale_schedule_create" || tool == "whale_memory_save") {
            return Milestone(clean, "result")
        }
        return null
    }

    fun shouldHandoffSlowTool(tool: String, isWorkerSession: Boolean): Boolean =
        !isWorkerSession && tool in SLOW_HANDOFF_TOOLS

    fun riskTier(tool: String, argsJson: String): RiskTier {
        val (inner, arguments) = ToolInvocation.resolve(tool, argsJson)
        if (inner in LOCAL_LOOKUPS) return RiskTier.READ
        if (inner in LOCAL_RECORDS) return RiskTier.WRITE_LOCAL
        // Only the registry handlers that actually implement preview can label it a read.
        if (inner in MEMORY_PREVIEWS && runCatching { JSONObject(arguments).optBoolean("dryRun", false) }.getOrDefault(false)) {
            return RiskTier.READ
        }
        val blob = "$inner $arguments"
        if (Regex("支付|付款|转账|payment|purchase|checkout", RegexOption.IGNORE_CASE).containsMatchIn(blob)) {
            return RiskTier.PAYMENT
        }
        if (inner in INSTALL_TOOLS) return RiskTier.EXTERNAL_SEND
        if (inner in DELETE_TOOLS || Regex(""""action"\s*:\s*"(delete|remove)"""", RegexOption.IGNORE_CASE).containsMatchIn(arguments)) {
            if (inner == "whale_skill_manage" && !Regex("delete|remove", RegexOption.IGNORE_CASE).containsMatchIn(arguments)) {
                return RiskTier.WRITE_LOCAL
            }
            return RiskTier.DESTRUCTIVE
        }
        if (inner in SEND_TOOLS || Regex("发送消息|发消息|send_message|sms", RegexOption.IGNORE_CASE).containsMatchIn(blob)) {
            return RiskTier.EXTERNAL_SEND
        }
        if (inner.startsWith("whale_") && Regex("save|write|create|edit|set|add|patch", RegexOption.IGNORE_CASE).containsMatchIn(inner)) {
            return RiskTier.WRITE_LOCAL
        }
        return RiskTier.READ
    }

    fun requiresApproval(tier: RiskTier): Boolean = tier.rank >= RiskTier.EXTERNAL_SEND.rank

    /** 主人亲口要求删除的单条本地记忆不弹确认卡，改为立刻删除并给出撤销。 */
    fun isUserRequestedMemoryForget(tool: String, argsJson: String): Boolean {
        return ToolInvocation.resolve(tool, argsJson).name == "whale_memory_delete"
    }

    fun requiresApproval(tier: RiskTier, tool: String, argsJson: String): Boolean {
        if (isUserRequestedMemoryForget(tool, argsJson)) return false
        return requiresApproval(tier)
    }

    enum class ApprovalRetention { NEVER, TIMED }

    const val APPROVAL_TTL_MS = 12L * 60L * 60L * 1000L

    /**
     * 发给别人、付款、不可恢复的删除：每次都问。
     * 安装类可以在同一指纹上记住 12 小时。本地记忆删除不走批准。
     */
    fun approvalRetention(tool: String, argsJson: String = "{}"): ApprovalRetention {
        if (tool == EntrustForms.TOOL || isUserRequestedMemoryForget(tool, argsJson)) return ApprovalRetention.NEVER
        val tier = riskTier(tool, argsJson)
        val inner = ToolInvocation.resolve(tool, argsJson).name
        if (tier == RiskTier.PAYMENT || tier == RiskTier.DESTRUCTIVE) return ApprovalRetention.NEVER
        if (tier == RiskTier.EXTERNAL_SEND && inner !in INSTALL_TOOLS) return ApprovalRetention.NEVER
        return ApprovalRetention.TIMED
    }

    fun undoTokenFromPayload(payload: String): String? {
        val token = runCatching { JSONObject(payload).optString("undoToken") }.getOrNull()?.trim().orEmpty()
        return token.takeIf { it.startsWith("mf-") }
    }

    fun approvalSummary(tool: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrNull()
        val draft = listOf("text", "task", "title", "id", "name", "url")
            .firstNotNullOfOrNull { key -> args?.optString(key)?.trim()?.takeIf { it.isNotEmpty() } }
            .orEmpty()
        val base = "请确认这项操作"
        return if (draft.isEmpty()) base else "$base：$draft".take(120)
    }

    fun chipsOnDemand(parsed: List<String>, reply: String, cancelled: Boolean): List<String> {
        if (cancelled) return emptyList()
        val explicit = parsed.map { it.trim() }.filter { it.isNotEmpty() }.take(4)
        if (explicit.isNotEmpty()) return explicit
        val inferred = WhaleNativeAgentEngine.inferFallbackSuggestions(reply)
        val generic = listOf("好的，按你建议做", "再详细说说", "先这样")
        if (inferred == generic) return emptyList()
        return inferred
    }

    fun friendlyFailure(error: Throwable): String {
        val code = when (error) {
            is ModelHttpException -> error.status
            is TransientHttpException -> error.status
            else -> null
        }
        return when (code) {
            400, 422 -> "模型没有接受这次请求（HTTP $code）。请检查模型与密钥设置，已执行的操作请先核对。"
            401, 403 -> "模型授权未通过（HTTP $code）。请检查「模型与密钥」里的凭据和访问权限。"
            402 -> "模型服务提示余额或额度不足（HTTP 402）。请检查账户或切换模型。"
            404 -> "模型或接口地址不可用（HTTP 404）。请检查「模型与密钥」里的配置。"
            413 -> "请求内容超过接口大小限制（HTTP 413）。请减少附件或缩短上下文。"
            429 -> "模型服务暂时限流（HTTP 429），请稍后继续。"
            null -> when (error) {
                is java.net.UnknownHostException -> "无法解析模型服务地址，请检查连接和接口地址。"
                is javax.net.ssl.SSLException -> "无法建立安全连接，请检查系统时间和模型服务证书。"
                is CommittedStreamException -> "回复中途断开，已保留收到的内容。请先核对已执行的操作。"
                is java.io.IOException -> "模型连接中断，请稍后继续。"
                is org.json.JSONException -> "收到的数据格式有误，未能继续处理。"
                else -> friendlyFailure(error.message.orEmpty())
            }
            else -> "模型服务请求失败（HTTP $code），请稍后继续。"
        }
    }

    fun friendlyFailure(raw: String): String {
        val source = raw.trim()
        if (source.isEmpty()) return "刚才没连上，再试一次就好。"
        if (source.contains("API Key") || source.contains("模型与密钥")) {
            return "还没配好模型密钥。去「我的 → 模型与密钥」填一下，我就能继续。"
        }
        if (source.contains("超时") || source.contains("timeout", ignoreCase = true) || source.contains("429") || source.contains("网络")) {
            return "网络有点慢，我这边没收到完整回复。可以再发一次。"
        }
        if (source.contains("取消") || source.contains("cancelled", ignoreCase = true)) return "已停下来了。"
        if (source.length <= 80 && !source.contains("Exception") && !source.contains("\n")) return source
        return "处理请求时出现异常，已暂停。请先核对已执行的操作。"
    }

    fun cancelTargets(taskId: String?, runningIds: List<String>): List<String> {
        val one = taskId?.trim().orEmpty()
        return if (one.isNotEmpty()) listOf(one) else runningIds
    }

    fun shouldResumeWithoutUserMessage(ageMs: Long, live: Boolean, maxAgeMs: Long = RECOVERY_MAX_AGE_MS): Boolean =
        !live && ageMs >= 0L && ageMs <= maxAgeMs

    fun normalizeCadence(raw: String, repeatDaily: Boolean): String {
        val value = raw.trim().lowercase()
        return when (value) {
            "daily", "weekly", "custom", "once" -> value
            else -> if (repeatDaily) "daily" else "once"
        }
    }

    fun nextTriggerMs(now: Long, cadence: String, intervalMinutes: Long): Long {
        val delta = when (normalizeCadence(cadence, repeatDaily = false)) {
            "daily" -> 24L * 60L * 60L * 1000L
            "weekly" -> 7L * 24L * 60L * 60L * 1000L
            "custom" -> intervalMinutes.coerceIn(1L, 10_080L) * 60_000L
            else -> 0L
        }
        return if (delta <= 0L) now else now + delta
    }

    fun monitorTaskPrompt(task: String, url: String, op: String, value: String): String {
        if (url.isBlank()) return task
        return buildString {
            append("监控任务：抓取 ").append(url.trim()).append(" 的正文。")
            append("仅当条件满足（").append(op.ifBlank { "contains" }).append(' ').append(value.trim()).append("）时，用一两句话告诉主人，并在开头写「已触发」。")
            append("条件不满足就只回复「未触发」，不要展开。\n")
            append(task.trim())
        }
    }

    fun monitorConditionMet(observed: String, op: String, threshold: String): Boolean {
        val body = observed.trim()
        val expect = threshold.trim()
        if (body.isEmpty() || expect.isEmpty()) return false
        val opKey = op.trim().lowercase()
        val left = firstNumber(body)
        val right = firstNumber(expect)
        return when (opKey) {
            "lt", "<" -> left != null && right != null && left < right
            "gt", ">" -> left != null && right != null && left > right
            "eq", "=" -> (left != null && right != null && left == right) || body.equals(expect, ignoreCase = true)
            else -> body.contains(expect, ignoreCase = true)
        }
    }

    fun memoryIdFromPayload(payload: String): String? {
        val id = runCatching { JSONObject(payload).optString("id") }.getOrNull()?.trim().orEmpty()
        return id.takeIf { it.matches(Regex("[a-f0-9-]{36}")) }
    }

    fun shouldSilenceMonitorRelay(title: String, reply: String): Boolean {
        if (!title.startsWith("监控")) return false
        val text = reply.trim()
        return text.startsWith("未触发") && !text.contains("已触发")
    }

    private fun firstNumber(text: String): Double? =
        Regex("""-?\d+(?:\.\d+)?""").find(text)?.value?.toDoubleOrNull()
}
