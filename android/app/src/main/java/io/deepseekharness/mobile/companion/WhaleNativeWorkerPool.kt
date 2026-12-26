package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 纯原生 Kotlin 后台 Worker 并发池（零 Node.js 依赖）。
 *
 * 融合 DeepSeek Super-agent 核心调度特性：
 * - 3 常规并发槽 + 1 人类交互专属抢占槽（[WhaleSuperagentCore.WorkerSlots]），保证用户追问永不被后台任务饿死；
 * - 结构化 7 态 [WhaleSuperagentCore.TicketStage]（`person/delivery` > `person/answer` > `person/review` > `person/blocked|failed` > `working/queued` > `idle` > `working`）；
 * - 追问透传（[deliverFollowup]）直接绕过主会话注入运行中 Worker，并严格区分 `deliveredInputs` 与 `readInputIds`；
 * - 600 字符截断预览 + `read: "worker/<id>"` 按需分页读取，大幅降低主对话上下文膨胀。
 */
internal object WhaleNativeWorkerPool {
    enum class AgentRole(
        val code: String,
        val label: String,
        val jobTitle: String,
        val charter: String,
    ) {
        PLANNER(
            code = "planner",
            label = "军师",
            jobTitle = "规划师",
            charter = "你是小队「军师（Planner）」。优先拆解目标、识别前置依赖与风险，并将清晰执行蓝图写入共享黑板（plan/*），避免直接陷入冗长细节。",
        ),
        RESEARCHER(
            code = "researcher",
            label = "学者",
            jobTitle = "调研员",
            charter = "你是小队「学者（Researcher）」。专注联网检索、文档与记忆查证、多源交叉核验，提炼带来源的结构化要点写入共享黑板（research/*）。",
        ),
        OPERATOR(
            code = "operator",
            label = "工匠",
            jobTitle = "执行官",
            charter = "你是小队「工匠（Operator）」。专注写代码、运行 Python 沙箱、控屏操作与构建真实产物，执行完毕后把关键路径与产出写入共享黑板（artifact/*）。",
        ),
        VERIFIER(
            code = "verifier",
            label = "圣骑",
            jobTitle = "校验员",
            charter = "你是小队「圣骑（Verifier）」。专注独立复核边界用例、数值与引用一致性、运行测试或静态审计，把验收结论与缺陷清单写入共享黑板（verify/*）。",
        ),
        GENERAL(
            code = "general",
            label = "冒险者",
            jobTitle = "协作者",
            charter = "你是小队「冒险者（Collaborator）」。专注独立完成分配的异步子任务，并把简洁清晰的结果回传主会话。",
        ),
        ;

        companion object {
            fun resolve(rawRole: String?, mode: String = "", title: String = "", task: String = ""): AgentRole {
                val clean = rawRole.orEmpty().trim().lowercase()
                AgentRole.values().firstOrNull { it.code == clean || it.label == clean }?.let { return it }
                val haystack = "$title $task".lowercase()
                return when {
                    haystack.contains("规划") || haystack.contains("拆解") || haystack.contains("方案") || haystack.contains("plan") || haystack.contains("架构") -> PLANNER
                    haystack.contains("校验") || haystack.contains("验收") || haystack.contains("审计") || haystack.contains("复核") || haystack.contains("测试") || haystack.contains("verify") || haystack.contains("audit") -> VERIFIER
                    mode == "read" || haystack.contains("调研") || haystack.contains("检索") || haystack.contains("搜索") || haystack.contains("查证") || haystack.contains("research") || haystack.contains("资料") -> RESEARCHER
                    mode == "device" || haystack.contains("代码") || haystack.contains("脚本") || haystack.contains("实现") || haystack.contains("编写") || haystack.contains("控屏") || haystack.contains("code") || haystack.contains("build") -> OPERATOR
                    else -> GENERAL
                }
            }
        }
    }

    data class WorkerEntry(
        val id: String,
        val title: String,
        val role: String = "general",
        val handoffKey: String = "",
        @Volatile var state: String,
        val runId: String = UUID.randomUUID().toString(),
        val userRequest: String = "",
        @Volatile var reportState: String = "",
        @Volatile var summary: String = "",
        @Volatile var currentStep: String = "准备执行",
        @Volatile var livePreview: String = "",
        @Volatile var attention: String = "",
        @Volatile var deliveryFailed: Boolean = false,
        @Volatile var hasHumanSinceReport: Boolean = false,
        @Volatile var round: Int = 0,
        val startedAtMs: Long = System.currentTimeMillis(),
        @Volatile var updatedAtMs: Long = System.currentTimeMillis(),
        @Volatile var finishedAtMs: Long = 0L,
        @Volatile var future: Future<*>? = null,
        @Volatile var control: WhaleNativeAgentEngine.RunControl? = null,
        val deliveredInputs: MutableList<Pair<String, String>> = mutableListOf(),
        val readInputIds: MutableSet<String> = mutableSetOf(),
        @Volatile var verificationState: String = "",
        @Volatile var verificationSummary: String = "",
        @Volatile var acceptanceCriteria: List<String> = emptyList(),
    ) {
        /** Call under this entry's monitor so a stop and a late model result cannot both win. */
        fun finish(next: String, output: String) {
            val now = System.currentTimeMillis()
            summary = output.take(24_000)
            attention = if (next == "paused") output.take(160) else ""
            currentStep = when (next) {
                "completed" -> if (verificationState == "passed") "已验收通过" else "已完成"
                "failed" -> "执行失败"
                "paused" -> "等你确认"
                "cancelled" -> "已取消"
                else -> error("Unsupported worker state")
            }
            reportState = if (next == "completed") "ready" else next
            finishedAtMs = now
            updatedAtMs = now
            state = next
        }

        fun stage(): WhaleSuperagentCore.TicketStage = WhaleSuperagentCore.computeStage(
            deliveryFailed = deliveryFailed,
            hasAttention = attention.isNotBlank(),
            reportState = reportState.ifBlank {
                when (state) {
                    "completed" -> "ready"
                    "failed" -> "failed"
                    "verifying" -> "verifying"
                    else -> ""
                }
            },
            hasHumanMessageSinceReport = hasHumanSinceReport,
            assignmentState = state,
        )

        // Read state, stage, text and timing as one generation. In particular a completed
        // snapshot must never pair the final state with the previous live preview.
        @Synchronized
        fun json(): JSONObject {
            val now = System.currentTimeMillis()
            val end = if (finishedAtMs > 0L) finishedAtMs else now
            val elapsedSec = ((end - startedAtMs) / 1000L).coerceAtLeast(0L)
            val st = stage()
            val truncated = WhaleSuperagentCore.ResourceTruncator.truncate(
                text = summary.ifBlank { livePreview },
                limit = WhaleSuperagentCore.TRIGGER_PREVIEW_CHARS,
                resourceId = "worker/$id",
            )
            val resolvedRole = AgentRole.resolve(role, title = title)
            return JSONObject()
                .put("id", id)
                .put("runId", runId)
                .put("title", title)
                .put("role", resolvedRole.code)
                .put("roleLabel", resolvedRole.label)
                .put("roleTitle", resolvedRole.jobTitle)
                .put("handoffKey", handoffKey)
                .put("state", state)
                .put("stage", st.code)
                .put("stageLabel", st.label)
                .put("needsHuman", st.needsHuman)
                .put("round", round)
                .put("currentStep", currentStep)
                .put("livePreview", livePreview.takeLast(320))
                .put("attention", attention)
                .put("elapsedSec", elapsedSec)
                .put("summary", truncated.optString("text"))
                .put("unreadFollowups", synchronized(deliveredInputs) { deliveredInputs.count { it.first !in readInputIds } })
                .apply {
                    if (truncated.has("read")) {
                        put("read", truncated.getString("read"))
                        put("totalChars", truncated.getInt("chars"))
                    }
                }
                .put("verificationState", verificationState)
                .put("verificationSummary", verificationSummary)
                .put("acceptanceCriteria", JSONArray(acceptanceCriteria))
                .put("startedAtMs", startedAtMs)
                .put("updatedAtMs", updatedAtMs)
                .put("finishedAtMs", finishedAtMs)
        }
    }

    // 3 常规后台槽 + 1 人类交互专属抢占槽 = 4 线程；排队等待走独立调度器，不占用执行线程池
    private val executor = Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "whale-native-worker").apply { isDaemon = true }
    }
    private val queueScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "whale-native-worker-queue").apply { isDaemon = true }
    }
    private val entries = ConcurrentHashMap<String, WorkerEntry>()
    internal val slots = WhaleSuperagentCore.WorkerSlots(
        runningProvider = { activeIds() },
        maxWorkers = { 3 },
    )

    private fun hasUnfinishedDependencies(dependsOn: List<String>): Boolean {
        if (dependsOn.isEmpty()) return false
        return dependsOn.any { depId ->
            val st = entries[depId]?.state ?: ""
            st == "queued" || st == "running" || st == "verifying"
        }
    }

    fun submit(
        title: String,
        id: String = UUID.randomUUID().toString(),
        priorityBy: String = "launch",
        role: String = "general",
        handoffKey: String = "",
        acceptanceCriteria: List<String> = emptyList(),
        dependsOn: List<String> = emptyList(),
        runId: String = UUID.randomUUID().toString(),
        userRequest: String = "",
        block: () -> String,
    ): String {
        val now = System.currentTimeMillis()
        // 顺手按 TTL 回收过期终态槽位，避免常驻内存与 HUD 残留堆积
        reapExpired()
        entries[id]?.let { existing ->
            if (existing.state == "queued") {
                existing.state = "cancelled"
                existing.future?.cancel(true)
                slots.free(id)
            }
        }
        val resolvedRole = AgentRole.resolve(role, title = title)
        val entry = WorkerEntry(
            id = id,
            runId = runId,
            userRequest = userRequest,
            title = title.take(120),
            role = resolvedRole.code,
            handoffKey = handoffKey.trim().take(80),
            state = "queued",
            currentStep = "排队等待槽位",
            updatedAtMs = now,
            acceptanceCriteria = acceptanceCriteria,
        )
        entries[id] = entry

        fun startExecution() {
            entry.future = executor.submit worker@{
                try {
                    synchronized(entry) {
                        if (entry.state != "queued") return@worker
                        entry.currentStep = "准备执行"
                        entry.updatedAtMs = System.currentTimeMillis()
                        entry.state = "running"
                    }
                    // Long work and callbacks must never hold the snapshot lock.
                    val result = runCatching(block)
                    synchronized(entry) {
                        entry.control = null
                        if (entry.state != "running" && entry.state != "verifying") return@worker
                        val error = result.exceptionOrNull()
                        val text = result.getOrNull().orEmpty()
                        when {
                            error != null -> entry.finish("failed", (error.message ?: error.javaClass.simpleName).take(2000))
                            text.isBlank() -> {
                                entry.finish("failed", "任务没有返回可用的内容。")
                                entry.currentStep = "空产出已拦截"
                            }
                            else -> entry.finish("completed", text)
                        }
                    }
                } finally {
                    if (entries[id]?.let { it === entry } != false) slots.free(id)
                }
            }
        }

        val depWaitDeadlineMs = now + 10 * 60 * 1000L
        val depsPendingNow = hasUnfinishedDependencies(dependsOn)
        if (depsPendingNow) {
            entry.currentStep = "等待上游依赖完成（${dependsOn.size} 项）…"
        }
        val reserved = if (depsPendingNow) {
            false
        } else {
            runCatching {
                slots.reserve(id, by = priorityBy)
                true
            }.getOrDefault(false)
        }
        if (reserved) {
            startExecution()
        } else {
            // 不占用 4 线程执行池与 3 常规执行槽，由单线程调度器等待上游依赖并定时重试抢槽，防止 DAG 依赖死锁或饿死人类抢占槽
            fun scheduleRetry() {
                entry.future = queueScheduler.schedule(
                    {
                        if (entry.state != "queued") return@schedule
                        if (System.currentTimeMillis() < depWaitDeadlineMs && hasUnfinishedDependencies(dependsOn)) {
                            scheduleRetry()
                            return@schedule
                        }
                        val acquired = runCatching {
                            slots.reserve(id, by = priorityBy)
                            true
                        }.getOrDefault(false)
                        if (acquired) {
                            startExecution()
                        } else if (entry.state == "queued") {
                            scheduleRetry()
                        }
                    },
                    600L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                )
            }
            scheduleRetry()
        }
        return id
    }

    fun attachControl(id: String, control: WhaleNativeAgentEngine.RunControl?) {
        val entry = entries[id] ?: return
        val pending = synchronized(entry) {
            if (entry.state == "cancelled" || entries[id] !== entry) {
                control?.cancel()
                return
            }
            if (entry.control === control) return
            entry.control = control
            synchronized(entry.deliveredInputs) {
                entry.deliveredInputs.filter { it.first !in entry.readInputIds }.map { it.second }
            }
        }
        pending.forEach { msg -> control?.steer(msg) }
    }

    /** Claim a final state before emitting receipts or notifying the conversation. */
    fun settle(id: String, state: String, output: String, expectedRun: String? = null): Boolean {
        val entry = entries[id] ?: return false
        return synchronized(entry) {
            if (entries[id] !== entry || (expectedRun != null && entry.runId != expectedRun) ||
                (entry.state != "running" && entry.state != "verifying")) return false
            entry.finish(state, if (state == "cancelled") entry.summary.ifBlank { entry.livePreview } else output)
            true
        }
    }

    fun markVerifying(id: String, step: String = "圣骑正在独立验收产物…") {
        val entry = entries[id] ?: return
        synchronized(entry) {
            if (entry.state != "running") return
            entry.reportState = "verifying"
            entry.verificationState = "verifying"
            entry.currentStep = step.take(120)
            entry.updatedAtMs = System.currentTimeMillis()
            entry.state = "verifying"
        }
    }

    fun markVerificationResult(id: String, passed: Boolean, summary: String) {
        val entry = entries[id] ?: return
        synchronized(entry) {
            if (entry.state != "verifying") return
            entry.verificationState = if (passed) "passed" else "failed"
            entry.verificationSummary = summary.take(400)
            entry.updatedAtMs = System.currentTimeMillis()
        }
    }

    fun isLiveRunning(id: String): Boolean {
        val entry = entries[id] ?: return false
        return entry.state == "running" || entry.state == "verifying"
    }

    /** 追问透传（Pass-through）：直接将用户追加指令送达目标 Worker，绕过主对话重读上下文。 */
    fun deliverFollowup(id: String, message: String, expectedRun: String? = null): Pair<Boolean, String> {
        val entry = entries[id] ?: return false to "未找到对应的后台任务（id=$id）"
        val clean = message.trim()
        if (clean.isEmpty()) return false to "追问内容不能为空"
        val inputId = "in-${UUID.randomUUID().toString().take(8)}"
        val ctrl = synchronized(entry) {
            if (entries[id] !== entry || (expectedRun != null && entry.runId != expectedRun) ||
                (entry.state != "running" && entry.state != "queued")) {
                return false to "任务状态已变化，请刷新后再试"
            }
            synchronized(entry.deliveredInputs) { entry.deliveredInputs.add(inputId to clean) }
            entry.hasHumanSinceReport = true
            entry.attention = ""
            entry.deliveryFailed = false
            entry.updatedAtMs = System.currentTimeMillis()
            entry.control
        }
        ctrl?.steer(clean)
        return true to inputId
    }

    /** 标记某 Worker 在完成一轮推理/汇报后，已真正将投递的追问读入模型上下文（inputsRead）。 */
    fun markInputsRead(id: String): List<String> {
        val entry = entries[id] ?: return emptyList()
        return synchronized(entry.deliveredInputs) {
            val newlyRead = entry.deliveredInputs.map { it.first }.filter { it !in entry.readInputIds }
            entry.readInputIds.addAll(newlyRead)
            newlyRead
        }
    }

    fun unreadFollowups(id: String): List<Pair<String, String>> {
        val entry = entries[id] ?: return emptyList()
        return synchronized(entry.deliveredInputs) {
            entry.deliveredInputs.filter { it.first !in entry.readInputIds }
        }
    }

    fun readFollowupIds(id: String): Set<String> {
        val entry = entries[id] ?: return emptySet()
        return synchronized(entry.deliveredInputs) { entry.readInputIds.toSet() }
    }

    fun setAttention(id: String, question: String, reportState: String = "blocked") {
        val entry = entries[id] ?: return
        synchronized(entry) {
            if (entry.state != "running" && entry.state != "verifying") return
            entry.attention = question.trim().take(600)
            entry.reportState = reportState
            entry.hasHumanSinceReport = false
            entry.updatedAtMs = System.currentTimeMillis()
        }
    }

    fun clearAttention(id: String) {
        val entry = entries[id] ?: return
        synchronized(entry) {
            entry.attention = ""
            entry.updatedAtMs = System.currentTimeMillis()
        }
    }

    fun updateProgress(id: String, round: Int? = null, step: String? = null, preview: String? = null) {
        val entry = entries[id] ?: return
        synchronized(entry) {
            if (entry.state != "running") return
            if (round != null) entry.round = round
            if (!step.isNullOrBlank()) entry.currentStep = WorkStatusPhrase.forDisplay(step).take(120)
            if (!preview.isNullOrBlank()) entry.livePreview = preview.takeLast(480)
            entry.updatedAtMs = System.currentTimeMillis()
        }
    }

    fun get(id: String): JSONObject? = entries[id]?.json()

    fun detail(id: String): JSONObject? = entries[id]?.let { entry ->
        synchronized(entry) {
            entry.json().put("output", entry.summary.ifBlank { entry.livePreview })
                .apply { if (entry.userRequest.isNotBlank()) put("userRequest", entry.userRequest) }
        }
    }

    fun readFullResult(id: String): String? = entries[id]?.let { it.summary.ifBlank { it.livePreview } }

    fun activeIds(): Set<String> = entries.values
        .filter { it.state == "running" || it.state == "verifying" }
        .mapTo(mutableSetOf()) { it.id }

    fun runningJobs(): Map<String, String> = entries.values
        .filter { it.state == "running" || it.state == "queued" || it.state == "verifying" }
        .associate { it.id to it.runId }

    fun cancel(id: String, expectedRun: String? = null): Boolean {
        val entry = entries[id] ?: return false
        val control = synchronized(entry) {
            if (entries[id] !== entry || (expectedRun != null && entry.runId != expectedRun) ||
                entry.state !in setOf("queued", "running", "verifying")) return false
            entry.finish("cancelled", entry.summary.ifBlank { entry.livePreview })
            entry.control
        }
        control?.cancel()
        entry.future?.cancel(true)
        slots.free(id)
        return true
    }

    fun remove(id: String): Boolean = entries.remove(id) != null

    fun clearFinished(): Int {
        val finishedIds = entries.values
            .filter { it.state != "running" && it.state != "queued" && it.state != "verifying" }
            .map { it.id }
        finishedIds.forEach { entries.remove(it) }
        return finishedIds.size
    }

    /**
     * 自动生命周期回收（TTL GC）：
     * 清理超过 maxAgeMs 的终态槽位（completed/failed/cancelled），并将终态保留数限制在 maxRetainedFinished 以内，
     * 彻底解决“回收还要手动清”与失效槽位长期占屏问题。
     */
    fun reapExpired(
        maxAgeMs: Long = 10 * 60 * 1000L,
        maxRetainedFinished: Int = 12,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val terminal = entries.values.filter {
            it.state == "completed" || it.state == "failed" || it.state == "cancelled"
        }
        val toRemove = LinkedHashSet<String>()
        terminal.forEach { e ->
            val ts = e.finishedAtMs.takeIf { it > 0L } ?: e.updatedAtMs
            if (nowMs - ts >= maxAgeMs) {
                toRemove.add(e.id)
            }
        }
        val remaining = terminal
            .filter { it.id !in toRemove }
            .sortedByDescending { it.finishedAtMs.takeIf { ts -> ts > 0L } ?: it.updatedAtMs }
        if (remaining.size > maxRetainedFinished) {
            remaining.drop(maxRetainedFinished).forEach { toRemove.add(it.id) }
        }
        toRemove.forEach { entries.remove(it) }
        return toRemove.size
    }

    fun activeCount(): Int = entries.values.count {
        it.state == "running" || it.state == "queued" || it.state == "verifying"
    }

    fun snapshot(): JSONArray {
        val arr = JSONArray()
        entries.values.sortedByDescending { it.startedAtMs }.take(40).forEach { arr.put(it.json()) }
        return arr
    }

    fun recentSummaries(limit: Int = 4, maxAgeMs: Long = 20 * 60 * 1000L): String {
        val now = System.currentTimeMillis()
        val recent = entries.values
            .filter { e ->
                e.state == "running" || e.state == "queued" || e.state == "verifying" || e.attention.isNotBlank() ||
                    (now - (e.finishedAtMs.takeIf { ts -> ts > 0L } ?: e.updatedAtMs) <= maxAgeMs)
            }
            .sortedByDescending { it.finishedAtMs.takeIf { ts -> ts > 0L } ?: it.startedAtMs }
            .take(limit)
        if (recent.isEmpty()) return ""
        return buildString {
            append("\n以下是当前会话周期内后台 Worker 的最新状态与精简卡片（全文超 600 字已自动截断，需细节可调用 whale_read_resource）：\n")
            recent.forEach { e ->
                val st = e.stage()
                append("- [").append(st.code).append("/").append(st.label).append("] ").append(e.title)
                append(" (id=").append(e.id).append(", step=").append(e.currentStep).append(")")
                val body = e.summary.ifBlank { e.livePreview }
                if (body.isNotBlank()) {
                    val trunc = WhaleSuperagentCore.ResourceTruncator.truncate(body.replace("\n", " "), 360, "worker/${e.id}")
                    append("：").append(trunc.optString("text"))
                    if (trunc.has("read")) append(" [read=").append(trunc.getString("read")).append("]")
                }
                append("\n")
            }
        }
    }

    fun activeWorkers(): List<WhaleExecutionRouter.WorkerSnapshot> = entries.values
        .filter { it.state == "running" || it.state == "queued" || it.state == "verifying" || it.attention.isNotBlank() }
        .sortedByDescending { it.startedAtMs }
        .map { toSnapshot(it) }

    fun recentFinishedWorkers(limit: Int = 6, maxAgeMs: Long = 15 * 60 * 1000L): List<WhaleExecutionRouter.WorkerSnapshot> {
        val now = System.currentTimeMillis()
        return entries.values
            .filter { it.state != "running" && it.state != "queued" && it.state != "verifying" && it.attention.isBlank() }
            .filter { now - (it.finishedAtMs.takeIf { ts -> ts > 0L } ?: it.updatedAtMs) <= maxAgeMs }
            .sortedByDescending { it.finishedAtMs.takeIf { ts -> ts > 0L } ?: it.updatedAtMs }
            .take(limit)
            .map { toSnapshot(it) }
    }

    private fun toSnapshot(e: WorkerEntry): WhaleExecutionRouter.WorkerSnapshot {
        val end = if (e.finishedAtMs > 0L) e.finishedAtMs else System.currentTimeMillis()
        val elapsedSec = ((end - e.startedAtMs) / 1000L).coerceAtLeast(0L)
        val st = e.stage()
        return WhaleExecutionRouter.WorkerSnapshot(
            id = e.id,
            title = e.title,
            state = e.state,
            stageLabel = st.label,
            currentStep = e.currentStep,
            elapsedSec = elapsedSec,
            livePreview = e.summary.ifBlank { e.livePreview }.take(280),
            attention = e.attention,
            isActive = e.state == "running" || e.state == "queued" || e.state == "verifying" || e.attention.isNotBlank(),
        )
    }
}
