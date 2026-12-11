package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 吸收 MiniMax Code 与 ZCode 开源 Harness 源码提炼的 P0 级运行时守卫原语：
 *
 * 1. [WhaleReplyLoopGuard]（源自 MiniMax Code `llm-reply-loop-guard.ts`）：
 *    在 SSE 流式接收 `thinking` / `text` 时实时切分句/行滑窗检测复读机死循环，当场中断连接避免白烧输出配额。
 * 2. [StreamRetryBoundary] & [EmptyCompletionException]（源自 ZCode `stream-retry-boundary.ts` + `empty-completion-retry.ts`）：
 *    区分「前奏断流（未吐出可见正文，可透明重试）」与「已提交可见正文」；自动识别 200 OK 幽灵空回复并重试。
 * 3. [WhaleTurnFence]（源自 MiniMax Code `released-turn-fence.ts`）：
 *    为每个 session 的当前活跃 Turn 颁发唯一 `turnId`；旧 Turn 被取消或被新 Turn 抢占后，迟到的流式回调与历史落盘全部静默丢弃。
 * 4. [WhaleMicrocompactor] & [SharedWindowCompactionPolicy]（源自 ZCode `microcompact.ts` + `policy.ts`）：
 *    在触发昂贵的 LLM 全量摘要前先做零成本旧工具结果清理（保留最近 5 条、设最小节省阈值护住 KV Cache、支持 60min 空闲清理），
 *    并按 provider input+output 共享窗口动态扣减 outputReserveTokens。
 */

/** 在模型尚未向用户吐出可见正文前（仅处于前奏或半截 tool_calls 组装阶段）发生断流，可安全丢弃并透明重试。 */
internal class RetryablePreludeStreamException(
    message: String,
    cause: Throwable? = null,
) : TransientHttpException(message) {
    init {
        if (cause != null) initCause(cause)
    }
}

/** 模型返回 200 OK 但无正文、无工具调用、无有效输出 token 的幽灵空回复。 */
internal class EmptyCompletionException(
    message: String = EMPTY_COMPLETION_MESSAGE,
) : TransientHttpException(message) {
    companion object {
        const val MAX_RETRIES = 1
        const val EMPTY_COMPLETION_MESSAGE =
            "Model returned no text, no tool calls, and no usage before completing the turn."
    }
}

/** 流式输出陷入复读机死循环时抛出，用于立即切断 SSE 流并按需重来。 */
internal class ReplyLoopDetectedException(
    val trip: WhaleReplyLoopGuard.Trip,
) : IllegalStateException(trip.formatMessage())

// -----------------------------------------------------------------------------
// 1. 流式复读机实时熔断器（MiniMax Code `llm-reply-loop-guard.ts`）
// -----------------------------------------------------------------------------

internal class WhaleReplyLoopGuard(
    private val loopWindow: Int = LOOP_WINDOW,
    private val loopDistinct: Int = LOOP_DISTINCT,
    private val unitMostChars: Int = UNIT_MOST,
    private val runOnUnits: Int = RUN_ON_UNITS,
    private val runOnDistinct: Int = RUN_ON_DISTINCT,
) {
    data class Trip(
        val reasoning: Boolean,
        val units: List<String>,
        val window: Int,
        val runOn: Boolean,
    ) {
        fun formatMessage(): String {
            val channel = if (reasoning) "思考过程" else "回复文本"
            val sample = units.take(4).joinToString(" / ") { "\"${it.take(36)}\"" }
            return if (runOn) {
                "检测到模型${channel}陷入无换行复读循环（最近 $window 字符重复 $sample），已自动中断。"
            } else {
                "检测到模型${channel}陷入重复语句循环（最近 $window 句仅包含 ${units.size} 种模式：$sample），已自动中断。"
            }
        }
    }

    private val think = UnitRun(loopWindow, loopDistinct, unitMostChars, runOnUnits, runOnDistinct)
    private val text = UnitRun(loopWindow, loopDistinct, unitMostChars, runOnUnits, runOnDistinct)

    @Volatile
    var spokeVisibleText: Boolean = false
        private set

    fun feedReasoning(delta: String): Trip? {
        if (delta.isEmpty()) return null
        return think.add(delta)?.copy(reasoning = true)
    }

    fun feedText(delta: String): Trip? {
        if (delta.isEmpty()) return null
        if (delta.any { !it.isWhitespace() }) spokeVisibleText = true
        return text.add(delta)?.copy(reasoning = false)
    }

    private class UnitRun(
        private val loopWindow: Int,
        private val loopDistinct: Int,
        private val unitMostChars: Int,
        private val runOnUnits: Int,
        private val runOnDistinct: Int,
    ) {
        private val pending = StringBuilder()
        private val window = ArrayDeque<String>(loopWindow + 1)
        private val counts = HashMap<String, UnitCount>()
        private var seenOrder = 0
        private var runOnStreak = 0
        private var runOnChars = 0
        private val runOnWords = LinkedHashSet<String>()

        private data class UnitCount(var n: Int, val sample: String, val at: Int)

        fun add(delta: String): Trip? {
            var idx = 0
            while (idx < delta.length) {
                val ch = delta[idx]
                pending.append(ch)
                val isBoundary = ch == '\n' || ch == '。' || ch == '！' || ch == '？' ||
                    ch == '；' || ch == '.' || ch == '!' || ch == '?' || ch == ';'
                if (isBoundary) {
                    val unit = pending.toString()
                    pending.setLength(0)
                    resetRunOn()
                    val trip = observeUnit(unit)
                    if (trip != null) return trip
                } else if (pending.length >= unitMostChars) {
                    val chunk = pending.toString()
                    pending.setLength(0)
                    val trip = observeRunOnChunk(chunk)
                    if (trip != null) return trip
                }
                idx++
            }
            return null
        }

        private fun resetRunOn() {
            runOnStreak = 0
            runOnChars = 0
            runOnWords.clear()
        }

        private fun observeUnit(raw: String): Trip? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (!hasWordOrEmoji(trimmed)) return null
            val key = normalizeUnit(trimmed)
            if (key.isEmpty()) return null

            window.addLast(key)
            val existing = counts[key]
            if (existing != null) {
                existing.n += 1
            } else {
                counts[key] = UnitCount(1, trimmed.take(40), seenOrder++)
            }
            if (window.size > loopWindow) {
                val evicted = window.removeFirst()
                val entry = counts[evicted]
                if (entry != null) {
                    entry.n -= 1
                    if (entry.n <= 0) counts.remove(evicted)
                }
            }
            if (window.size >= loopWindow && counts.size <= loopDistinct) {
                val top = counts.values
                    .sortedWith(compareByDescending<UnitCount> { it.n }.thenBy { it.at })
                    .map { it.sample }
                return Trip(reasoning = false, units = top, window = window.size, runOn = false)
            }
            return null
        }

        private fun observeRunOnChunk(chunk: String): Trip? {
            val words = WORD_OR_EMOJI_REGEX.findAll(chunk)
                .map { it.value.lowercase() }
                .take(runOnDistinct + 2)
                .toList()
            if (words.size <= runOnDistinct) {
                // 纯符号刷屏或极少 token 的无空格长块（如无空格中文、Base64、压缩 JSON）：
                // 仅当存在实际周期/子串重复时判定为循环，避免正常长文本误报熔断
                if (hasRepeatedPattern(chunk)) {
                    runOnStreak += 1
                    runOnChars += chunk.length
                    if (runOnStreak >= runOnUnits) {
                        return Trip(
                            reasoning = false,
                            units = listOf(chunk.take(24)),
                            window = runOnChars,
                            runOn = true,
                        )
                    }
                } else {
                    resetRunOn()
                }
                return null
            }
            val uniqueInChunk = words.toSet()
            if (uniqueInChunk.size <= runOnDistinct) {
                runOnStreak += 1
                runOnChars += chunk.length
                for (w in uniqueInChunk) {
                    if (runOnWords.size < runOnDistinct + 2) runOnWords.add(w)
                }
                if (runOnStreak >= runOnUnits && runOnWords.size <= runOnDistinct) {
                    return Trip(
                        reasoning = false,
                        units = runOnWords.take(6),
                        window = runOnChars,
                        runOn = true,
                    )
                }
            } else {
                resetRunOn()
            }
            return null
        }

        private fun normalizeUnit(text: String): String {
            val compact = WHITESPACE_REGEX.replace(text, " ").trim().lowercase()
            return if (compact.length <= UNIT_KEPT) compact else compact.substring(0, UNIT_KEPT)
        }

        private fun hasWordOrEmoji(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val type = Character.getType(cp)
                if (Character.isLetterOrDigit(cp) || type == Character.OTHER_SYMBOL.toInt()) {
                    return true
                }
                i += Character.charCount(cp)
            }
            return false
        }

        private fun hasRepeatedPattern(chunk: String): Boolean {
            if (hasShortExactRepeat(chunk)) return true
            val s = chunk.trim()
            if (s.length < 48) return false
            for (period in 13..64) {
                if (s.length < period * 4) break
                val pattern = s.substring(0, period)
                var matched = true
                for (i in period until minOf(s.length, period * 6)) {
                    if (s[i] != pattern[i % period]) {
                        matched = false
                        break
                    }
                }
                if (matched) return true
            }
            val probeLen = 24
            if (s.length >= probeLen * 4) {
                val mid = s.length / 2
                val probe = s.substring(mid, mid + probeLen)
                var hits = 0
                var pos = 0
                while (hits < 4) {
                    val found = s.indexOf(probe, pos)
                    if (found < 0) break
                    hits++
                    pos = found + probeLen
                }
                if (hits >= 4) return true
            }
            return false
        }

        private fun hasShortExactRepeat(chunk: String): Boolean {
            val s = chunk.trim()
            if (s.length < 24) return false
            for (period in 1..12) {
                if (s.length < period * 4) continue
                val pattern = s.substring(0, period)
                var matched = true
                for (i in period until minOf(s.length, period * 16)) {
                    if (s[i] != pattern[i % period]) {
                        matched = false
                        break
                    }
                }
                if (matched) return true
            }
            return false
        }
    }

    companion object {
        const val LOOP_WINDOW = 256
        const val LOOP_DISTINCT = 16
        const val UNIT_MOST = 4096
        const val UNIT_KEPT = 256
        const val RUN_ON_UNITS = 3
        const val RUN_ON_DISTINCT = 8

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val WORD_OR_EMOJI_REGEX = Regex("[\\p{L}\\p{N}_]+|[\\p{So}]")
    }
}

// -----------------------------------------------------------------------------
// 2. 流式前奏边界与幽灵空回复判定（ZCode `stream-retry-boundary.ts` + `empty-completion-retry.ts`）
// -----------------------------------------------------------------------------

internal object StreamRetryBoundary {
    /**
     * 判断本次响应是否属于“HTTP 200 但无正文、无工具调用、无有效完成 token”的幽灵空回复。
     */
    fun isEmptyCompletion(
        content: String,
        toolCalls: JSONArray?,
        completionTokens: Long,
        reportedByApi: Boolean,
    ): Boolean {
        val hasText = content.isNotBlank()
        val hasTools = toolCalls != null && toolCalls.length() > 0
        if (hasText || hasTools) return false
        return !reportedByApi || completionTokens <= 0L
    }
}

// -----------------------------------------------------------------------------
// 3. 防脏写 Turn Fence 围栏（MiniMax Code `released-turn-fence.ts`）
// -----------------------------------------------------------------------------

internal object WhaleTurnFence {
    private val activeTurns = ConcurrentHashMap<String, String>()
    private val releasedTurns = ConcurrentHashMap<String, Boolean>()
    private const val MAX_RELEASED_TRACKED = 512

    /** 为 session 申请新的活跃 turnId；同一 session 上未结束的旧 turnId 会自动失效。 */
    fun claim(sessionId: String): String {
        val turnId = UUID.randomUUID().toString()
        val previous = activeTurns.put(sessionId, turnId)
        if (previous != null) {
            recordReleased(key(sessionId, previous))
        }
        return turnId
    }

    /** 显式释放某个 turnId（例如用户取消或 Turn 结束），阻止迟到的异步回调继续写入。 */
    fun release(sessionId: String, turnId: String) {
        activeTurns.remove(sessionId, turnId)
        recordReleased(key(sessionId, turnId))
    }

    /** 检查该 session 当前是否有活跃中的 Turn（用于后台唤醒避免抢占前台正在进行的回复）。 */
    fun isActive(sessionId: String): Boolean = activeTurns.containsKey(sessionId)

    /** 若该 turnId 已被显式释放，或同一 session 已被更新的 Turn 接管，则返回 true。 */
    fun isReleased(sessionId: String, turnId: String): Boolean {
        if (releasedTurns.containsKey(key(sessionId, turnId))) return true
        val current = activeTurns[sessionId]
        return current != null && current != turnId
    }

    /** 包装 StreamListener：凡被围栏释放的旧 Turn 迟到回调一律静默丢弃。 */
    fun guardListener(
        sessionId: String,
        turnId: String,
        delegate: WhaleNativeAgentEngine.StreamListener?,
    ): WhaleNativeAgentEngine.StreamListener? {
        if (delegate == null) return null
        return object : WhaleNativeAgentEngine.StreamListener {
            override fun onDelta(chunk: String) {
                if (!isReleased(sessionId, turnId)) delegate.onDelta(chunk)
            }
            override fun onReasoning(chunk: String) {
                if (!isReleased(sessionId, turnId)) delegate.onReasoning(chunk)
            }
            override fun onStep(step: WhaleNativeAgentEngine.StepRecord) {
                if (!isReleased(sessionId, turnId)) delegate.onStep(step)
            }
            override fun onPhase(phase: String) {
                if (!isReleased(sessionId, turnId)) delegate.onPhase(phase)
            }
            override fun onAck(text: String) {
                if (!isReleased(sessionId, turnId)) delegate.onAck(text)
            }
            override fun onInterim(text: String) {
                if (!isReleased(sessionId, turnId)) delegate.onInterim(text)
            }
            override fun onProgress(text: String, level: String) {
                if (!isReleased(sessionId, turnId)) delegate.onProgress(text, level)
            }
            override fun onApprovalNeeded(id: String, tool: String, summary: String) {
                if (!isReleased(sessionId, turnId)) delegate.onApprovalNeeded(id, tool, summary)
            }
            override fun onTaskUpdate(taskId: String, state: String, line: String) {
                if (!isReleased(sessionId, turnId)) delegate.onTaskUpdate(taskId, state, line)
            }
        }
    }

    internal fun resetForTest() {
        activeTurns.clear()
        releasedTurns.clear()
    }

    private fun key(sessionId: String, turnId: String): String = "$sessionId::$turnId"

    private fun recordReleased(k: String) {
        if (releasedTurns.size >= MAX_RELEASED_TRACKED) {
            releasedTurns.clear()
        }
        releasedTurns[k] = true
    }
}

// -----------------------------------------------------------------------------
// 4. 零成本微压缩 + 共享窗口压缩策略（ZCode `microcompact.ts` + `policy.ts`）
// -----------------------------------------------------------------------------

internal object WhaleMicrocompactor {
    const val CLEARED_MARKER = "[Old tool result content cleared]"
    const val DEFAULT_KEEP_RECENT_TOOL_RESULTS = 5
    const val DEFAULT_MIN_SAVED_CHARS = 600
    const val DEFAULT_MIN_RESULT_CHARS_TO_CLEAR = 240
    const val DEFAULT_IDLE_THRESHOLD_MS = 60L * 60L * 1000L
    const val DEFAULT_THRESHOLD_RATIO = 0.85

    data class Result(
        val applied: Boolean,
        val reason: String,
        val clearedCount: Int,
        val savedChars: Int,
    )

    /**
     * 在昂贵的 LLM 全量摘要之前执行零成本微压缩：
     * - 仅当总字符超过微压缩阈值（全量阈值的 85%）或会话已空闲 ≥60 分钟（KV Cache 自然过期）时触发；
     * - 保留最近 [keepRecentToolResults] 条 tool 结果不动，仅清理更早的大体积 tool 返回；
     * - 若可节省字符不足 [minSavedChars] 则放弃修改，避免为了省几十个 token 破坏 KV Prefix Cache。
     */
    fun maybeMicrocompact(
        messages: JSONArray,
        protectedPrefixCount: Int,
        fullCompactionThresholdChars: Int = WhaleHarnessCore.PrefixCacheCompactor.COMPACTION_CHAR_THRESHOLD,
        keepRecentToolResults: Int = DEFAULT_KEEP_RECENT_TOOL_RESULTS,
        minSavedChars: Int = DEFAULT_MIN_SAVED_CHARS,
        idleElapsedMs: Long = 0L,
        idleThresholdMs: Long = DEFAULT_IDLE_THRESHOLD_MS,
    ): Result {
        val totalChars = WhaleHarnessCore.PrefixCacheCompactor.estimateMessagesChars(messages)
        val microThreshold = (fullCompactionThresholdChars * DEFAULT_THRESHOLD_RATIO).toInt().coerceAtLeast(1)
        val idleTriggered = idleElapsedMs >= idleThresholdMs
        if (!idleTriggered && totalChars < microThreshold) {
            return Result(applied = false, reason = "below_threshold", clearedCount = 0, savedChars = 0)
        }

        val start = protectedPrefixCount.coerceIn(0, messages.length())
        val toolIndices = ArrayList<Int>()
        for (i in start until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            if (msg.optString("role") == "tool") {
                toolIndices.add(i)
            }
        }
        val keep = keepRecentToolResults.coerceAtLeast(0)
        if (toolIndices.size <= keep) {
            return Result(applied = false, reason = "no_candidates", clearedCount = 0, savedChars = 0)
        }

        val candidates = toolIndices.subList(0, toolIndices.size - keep)
        val toClear = ArrayList<Pair<Int, Int>>() // index -> savedChars
        var estimatedSavings = 0
        for (idx in candidates) {
            val msg = messages.optJSONObject(idx) ?: continue
            val content = msg.optString("content", "")
            if (content == CLEARED_MARKER || content.length < DEFAULT_MIN_RESULT_CHARS_TO_CLEAR) continue
            val saved = (content.length - CLEARED_MARKER.length).coerceAtLeast(0)
            if (saved > 0) {
                toClear.add(idx to saved)
                estimatedSavings += saved
            }
        }
        if (toClear.isEmpty()) {
            return Result(applied = false, reason = "nothing_to_clear", clearedCount = 0, savedChars = 0)
        }
        if (estimatedSavings < minSavedChars) {
            return Result(applied = false, reason = "below_min_savings", clearedCount = 0, savedChars = 0)
        }

        for ((idx, _) in toClear) {
            val msg = messages.optJSONObject(idx) ?: continue
            val copy = JSONObject(msg.toString())
            copy.put("content", CLEARED_MARKER)
            messages.put(idx, copy)
        }
        return Result(
            applied = true,
            reason = if (idleTriggered) "idle_applied" else "threshold_applied",
            clearedCount = toClear.size,
            savedChars = estimatedSavings,
        )
    }
}

internal object SharedWindowCompactionPolicy {
    const val DEFAULT_CONTEXT_WINDOW_TOKENS = 128_000
    const val MIN_OUTPUT_RESERVE_TOKENS = 21_000
    const val OUTPUT_RESERVE_WINDOW_RATIO = 0.08
    const val COMPACTION_BUFFER_TOKENS = 13_000
    const val MAX_CONSECUTIVE_FAILURES = 3

    /**
     * Provider 的 contextWindow 为 input + output 共享窗口；自动压缩前必须预留足够输出空间，
     * 防止极限输入下连摘要自身都被 length 截断（源自 ZCode `compact/policy.ts`）。
     */
    fun outputReserveTokens(contextWindowTokens: Int, maxOutputTokens: Int? = null): Int {
        val window = contextWindowTokens.coerceAtLeast(8_192)
        val byRatio = (window * OUTPUT_RESERVE_WINDOW_RATIO).toInt()
        val desired = maxOf(MIN_OUTPUT_RESERVE_TOKENS, byRatio)
        val cappedByModel = if (maxOutputTokens != null && maxOutputTokens > 0) {
            minOf(desired, maxOutputTokens)
        } else {
            desired
        }
        return cappedByModel.coerceIn(1_024, window / 2)
    }

    fun effectiveInputWindowTokens(contextWindowTokens: Int, maxOutputTokens: Int? = null): Int {
        val window = contextWindowTokens.coerceAtLeast(8_192)
        val reserve = outputReserveTokens(window, maxOutputTokens)
        return (window - reserve).coerceAtLeast(4_096)
    }

    fun shouldTriggerByProviderTokens(
        lastPromptTokens: Long,
        contextWindowTokens: Int = DEFAULT_CONTEXT_WINDOW_TOKENS,
        maxOutputTokens: Int? = null,
        consecutiveFailures: Int = 0,
    ): Boolean {
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) return false
        if (lastPromptTokens <= 0L) return false
        val effective = effectiveInputWindowTokens(contextWindowTokens, maxOutputTokens)
        val threshold = (effective - COMPACTION_BUFFER_TOKENS).coerceAtLeast(effective / 2)
        return lastPromptTokens >= threshold.toLong()
    }
}
// -----------------------------------------------------------------------------
// 5. 5 维工具失控守卫（MiniMax Code `runaway-guard/src/signals.ts`）
// -----------------------------------------------------------------------------

internal class WhaleRunawayGuard(
    private val repeatThreshold: Int = 3,
) {
    enum class SignalKind {
        EXACT_RESULT_REPEAT,
        SAME_ERROR_FAMILY,
        POLLING_REPEAT,
    }

    data class Observation(
        val signal: SignalKind?,
        val streak: Int,
        val reminder: String?,
    )

    private var lastResultKey: String? = null
    private var resultRepeatStreak: Int = 0
    private var lastErrorFamilyKey: String? = null
    private var errorFamilyStreak: Int = 0
    private var lastPollingKey: String? = null
    private var pollingStreak: Int = 0

    fun resetOnUserInput() {
        lastResultKey = null
        resultRepeatStreak = 0
        lastErrorFamilyKey = null
        errorFamilyStreak = 0
        lastPollingKey = null
        pollingStreak = 0
    }

    /**
     * 在工具执行返回后观测结果与错误家族：
     * - 同一工具换参数但连续返回完全一致结果 -> EXACT_RESULT_REPEAT；
     * - 归一化路径/数字/UUID 后的同类报错连续撞墙 -> SAME_ERROR_FAMILY；
     * - 轮询/探查类工具连续无变化空转 -> POLLING_REPEAT；
     * - 一旦出现成功且产生新内容的结果，立即清空停滞链，避免误杀长程任务。
     */
    fun observeOutcome(
        toolName: String,
        ok: Boolean,
        payload: String,
    ): Observation {
        val digest = sha256Short(payload.trim().take(2048))
        val isPollingTool = toolName in POLLING_TOOLS

        if (!ok) {
            val family = normalizeErrorFamily(payload)
            val errKey = "$toolName::$family"
            if (errKey == lastErrorFamilyKey) {
                errorFamilyStreak += 1
            } else {
                lastErrorFamilyKey = errKey
                errorFamilyStreak = 1
            }
            if (errorFamilyStreak >= repeatThreshold) {
                return Observation(
                    signal = SignalKind.SAME_ERROR_FAMILY,
                    streak = errorFamilyStreak,
                    reminder = "[系统诊断提醒：同类错误连续出现 $errorFamilyStreak 次（$toolName）] 微调参数无法绕过同一类报错，请先核查前置条件、换用其他工具通道，或直接向用户说明阻塞原因。",
                )
            }
        } else {
            lastErrorFamilyKey = null
            errorFamilyStreak = 0
        }

        val resultKey = "$toolName::$digest"
        if (resultKey == lastResultKey) {
            resultRepeatStreak += 1
            if (isPollingTool) {
                if (resultKey == lastPollingKey) pollingStreak += 1 else {
                    lastPollingKey = resultKey
                    pollingStreak = 2
                }
            }
        } else {
            // 出现实质不同的新结果（verified progress），清空重复结果与轮询空转链
            lastResultKey = resultKey
            resultRepeatStreak = 1
            lastPollingKey = if (isPollingTool) resultKey else null
            pollingStreak = if (isPollingTool) 1 else 0
        }

        if (isPollingTool && pollingStreak >= repeatThreshold) {
            return Observation(
                signal = SignalKind.POLLING_REPEAT,
                streak = pollingStreak,
                reminder = "[系统诊断提醒：轮询工具 $toolName 连续 $pollingStreak 次返回未变化的状态] 请勿继续空转查询；若外部任务尚未结束，先推进其他不依赖它的步骤，或等待外部完成后再检查。",
            )
        }
        if (resultRepeatStreak >= repeatThreshold) {
            return Observation(
                signal = SignalKind.EXACT_RESULT_REPEAT,
                streak = resultRepeatStreak,
                reminder = "[系统诊断提醒：工具 $toolName 连续 $resultRepeatStreak 次返回完全相同结果] 继续重复调用不会带来新信息，请换一种检索角度/工具，或基于已有证据直接推进下一步。",
            )
        }
        return Observation(signal = null, streak = 0, reminder = null)
    }

    companion object {
        private val POLLING_TOOLS = setOf(
            "whale_worker_status",
            "whale_read_resource",
            "whale_virtual_screen_action",
            "whale_web_fetch",
            "whale_web_render",
        )
        private val UUID_REGEX = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val PATH_REGEX = Regex("""(/[\w.\-]+){2,}""")
        private val NUMBER_REGEX = Regex("""\b\d+\b""")
        private val WS_REGEX = Regex("""\s+""")

        internal fun normalizeErrorFamily(raw: String): String {
            val cleaned = raw.trim().take(400)
                .replace(UUID_REGEX, "<uuid>")
                .replace(PATH_REGEX, "<path>")
                .replace(NUMBER_REGEX, "<num>")
                .replace(WS_REGEX, " ")
                .lowercase()
            return sha256Short(cleaned)
        }
    }
}

// -----------------------------------------------------------------------------
// 6. 跨模型 Reasoning 签名清洗与持久修复标记（ZCode `reasoning-history-normalization.ts`）
// -----------------------------------------------------------------------------

internal object WhaleReasoningNormalizer {
    private val REASONING_KEYS = listOf(
        "reasoning_content",
        "reasoning",
        "thinking",
        "encrypted_content",
        "thought_signature",
        "reasoning_details",
    )
    private const val EMPTY_ASSISTANT_FALLBACK = "(no content)"

    /**
     * 在向模型发出请求前清洗历史消息中的跨模型不兼容推理/签名字段：
     * - 剥离 assistant 消息中残留的 `reasoning_content` / `thinking` / `encrypted_content` / `thought_signature`；
     * - 若剥离后某条历史 assistant 消息既无 tool_calls 又无可见文本，补齐兜底文本防止 400；
     * - 当 `signedReasoningReset` 生效时，一并清理结构化 content 数组中带 `thinking` / `redacted_thinking` / `reasoning` 类型的块。
     */
    fun normalizeBeforeRequest(messages: JSONArray, signedReasoningReset: Boolean = false): Boolean {
        var mutated = false
        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            if (msg.optString("role") != "assistant") continue
            for (k in REASONING_KEYS) {
                if (msg.has(k)) {
                    msg.remove(k)
                    mutated = true
                }
            }
            if (signedReasoningReset) {
                val contentArr = msg.optJSONArray("content")
                if (contentArr != null) {
                    val filtered = JSONArray()
                    var removedPart = false
                    for (j in 0 until contentArr.length()) {
                        val part = contentArr.optJSONObject(j)
                        val type = part?.optString("type", "")?.lowercase().orEmpty()
                        if (type == "thinking" || type == "redacted_thinking" || type == "reasoning") {
                            removedPart = true
                        } else {
                            filtered.put(contentArr.opt(j))
                        }
                    }
                    if (removedPart) {
                        mutated = true
                        if (filtered.length() == 0 && (msg.optJSONArray("tool_calls")?.length() ?: 0) == 0) {
                            msg.put("content", EMPTY_ASSISTANT_FALLBACK)
                        } else {
                            msg.put("content", filtered)
                        }
                    }
                }
            }
            val hasTools = (msg.optJSONArray("tool_calls")?.length() ?: 0) > 0
            val contentStr = msg.opt("content")
            if (!hasTools && (contentStr == null || (contentStr is String && contentStr.isBlank()))) {
                msg.put("content", EMPTY_ASSISTANT_FALLBACK)
                mutated = true
            }
        }
        return mutated
    }

    /** 识别 Anthropic / OpenAI Responses / Gemini 网关因跨模型推理签名校验失败返回的 400 报错。 */
    fun isReasoningSignatureRejection(errorText: String): Boolean {
        val lower = errorText.lowercase()
        if (lower.contains("invalid_encrypted_content")) return true
        if (lower.contains("thinking-prefix-mismatch") || lower.contains("thinking_prefix_mismatch")) return true
        if (lower.contains("thought_signature") || lower.contains("thought signature")) return true
        val hasEncryptedRef = lower.contains("encrypted content") || lower.contains("encrypted_content") ||
            lower.contains("thinking signature") || lower.contains("redacted_thinking")
        val hasRejectReason = lower.contains("could not be verified") || lower.contains("has expired") ||
            lower.contains("invalid signature") || lower.contains("mismatch")
        return hasEncryptedRef && hasRejectReason
    }
}

// -----------------------------------------------------------------------------
// 7. 规范化装配指纹（MiniMax Code `assembly-fingerprint.ts`）
// -----------------------------------------------------------------------------

internal object WhaleAssemblyFingerprint {
    data class Fingerprint(
        val systemPromptHash: String,
        val toolsHash: String,
    )

    /** 对 provider 可见的静态 systemPrompt 与规范化 key 排序后的 tools Schema 计算 16 位 SHA-256 指纹。 */
    fun compute(systemPrompt: String, tools: JSONArray?): Fingerprint {
        val sysHash = sha256Short(systemPrompt)
        val canonicalTools = if (tools == null || tools.length() == 0) {
            "[]"
        } else {
            WhaleHarnessCore.RepeatToolGuard.canonicalizeJson(tools.toString())
        }
        return Fingerprint(systemPromptHash = sysHash, toolsHash = sha256Short(canonicalTools))
    }
}

private fun sha256Short(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        sb.append(String.format("%02x", digest[i]))
    }
    return sb.toString()
}
// -----------------------------------------------------------------------------
// 8. Dreaming 并发文件锁与失败回滚（ZCode `memory/dream.ts`）
// -----------------------------------------------------------------------------

internal object WhaleDreamLock {
    const val MINIMUM_INTERVAL_MS = 24L * 60L * 60L * 1000L
    const val SCAN_THROTTLE_MS = 10L * 60L * 1000L
    const val LOCK_FRESH_MS = 60L * 60L * 1000L

    data class Handle(
        val lockFile: File,
        val token: String,
        val priorMtimeMs: Long,
    )

    fun shouldScan(lastConsolidatedAtMs: Long, lastScanAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastConsolidatedAtMs > 0L && nowMs - lastConsolidatedAtMs < MINIMUM_INTERVAL_MS) return false
        if (lastScanAtMs > 0L && nowMs - lastScanAtMs < SCAN_THROTTLE_MS) return false
        return true
    }

    /** 写回校验获取排他锁；若已有未过期锁则返回 null。 */
    @Synchronized
    fun tryAcquire(lockFile: File, nowMs: Long = System.currentTimeMillis()): Handle? {
        val priorMtime = if (lockFile.isFile) lockFile.lastModified() else 0L
        if (priorMtime > 0L && nowMs - priorMtime < LOCK_FRESH_MS && lockFile.readText().isNotBlank()) {
            return null
        }
        lockFile.parentFile?.mkdirs()
        val token = UUID.randomUUID().toString()
        lockFile.writeText(token, Charsets.UTF_8)
        lockFile.setLastModified(nowMs)
        val readBack = runCatching { lockFile.readText(Charsets.UTF_8).trim() }.getOrDefault("")
        if (readBack != token) return null
        return Handle(lockFile, token, priorMtime)
    }

    /** 整理失败时恢复原 mtime 并清空 token，避免误判为“今天已完成整理”。 */
    @Synchronized
    fun restoreAfterFailure(handle: Handle) {
        runCatching {
            if (handle.priorMtimeMs > 0L) {
                handle.lockFile.writeText("", Charsets.UTF_8)
                handle.lockFile.setLastModified(handle.priorMtimeMs)
            } else {
                handle.lockFile.delete()
            }
        }
    }

    /** 整理成功后清空活跃 token 但保留最新 mtime 作为上次整理时间戳。 */
    @Synchronized
    fun releaseSuccess(handle: Handle, completedAtMs: Long = System.currentTimeMillis()) {
        runCatching {
            handle.lockFile.writeText("", Charsets.UTF_8)
            handle.lockFile.setLastModified(completedAtMs)
        }
    }
}
