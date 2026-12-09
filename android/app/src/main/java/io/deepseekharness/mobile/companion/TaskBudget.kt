package io.deepseekharness.mobile.companion

import java.util.concurrent.ConcurrentHashMap

/** 每个后台任务的 token 和时长上限。超出就停下来问，而不是一直跑。 */
internal object TaskBudgetPolicy {
    const val TOKEN_CAP = 2_400_000L
    const val TIME_CAP_MS = 45L * 60L * 1000L

    enum class Verdict { CONTINUE, PAUSE }

    fun evaluate(
        elapsedMs: Long,
        tokens: Long,
        tokenCap: Long = TOKEN_CAP,
        timeCapMs: Long = TIME_CAP_MS,
    ): Verdict {
        if (elapsedMs >= timeCapMs || tokens >= tokenCap) return Verdict.PAUSE
        return Verdict.CONTINUE
    }
}

internal object TaskBudgetLedger {
    private val tokens = ConcurrentHashMap<String, Long>()
    private val started = ConcurrentHashMap<String, Long>()

    fun note(taskKey: String, add: Long, nowMs: Long = System.currentTimeMillis()) {
        if (taskKey.isBlank() || add <= 0L) return
        tokens.merge(taskKey, add, Long::plus)
        started.putIfAbsent(taskKey, nowMs)
        if (tokens.size > 32) {
            val oldest = started.minByOrNull { it.value }?.key ?: return
            tokens.remove(oldest)
            started.remove(oldest)
        }
    }

    fun tokens(taskKey: String): Long = tokens[taskKey] ?: 0L

    fun elapsed(taskKey: String, nowMs: Long): Long {
        val start = started[taskKey] ?: return 0L
        return (nowMs - start).coerceAtLeast(0L)
    }

    fun reset(taskKey: String) {
        if (taskKey.isBlank()) return
        tokens.remove(taskKey)
        started.remove(taskKey)
    }
}
