package io.deepseekharness.mobile.companion

/** 主人亲口要求忘掉的本地记忆：立刻删除，10 分钟内可撤销。 */
internal object MemoryTrashPolicy {
    const val TTL_MS = 10L * 60L * 1000L

    data class Entry(val token: String, val rowJson: String, val expiresAtMs: Long)

    fun tokenFor(id: String, nowMs: Long): String = "mf-${id.take(8)}-$nowMs"

    fun stash(rowJson: String, id: String, nowMs: Long): Entry =
        Entry(tokenFor(id, nowMs), rowJson, nowMs + TTL_MS)

    fun take(entries: List<Entry>, token: String, nowMs: Long): Pair<Entry?, List<Entry>> {
        val match = entries.firstOrNull { it.token == token }
        val rest = entries.filter { it.token != token && it.expiresAtMs > nowMs }
        if (match == null || match.expiresAtMs <= nowMs) return null to rest
        return match to rest
    }
}
