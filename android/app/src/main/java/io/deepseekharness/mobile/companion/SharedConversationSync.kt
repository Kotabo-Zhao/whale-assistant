package io.deepseekharness.mobile.companion

/**
 * 桌宠和 App 主对话共用的可见记录。
 *
 * 模型前缀仍然按会话追加（#35）：悬浮确认走 whale-overlay-*，不写进主转录。
 * 这里只决定两边屏幕上看到的是不是同一段对话，以及新回合记到哪个会话上。
 */
internal object SharedConversationSync {
    const val MAX_ITEMS = 120
    const val USER_CAP = 4000
    const val ASSISTANT_CAP = 8000
    const val FALLBACK_SESSION = "whale-main"
    const val DEDUPE_WINDOW_MS = 15_000L

    data class Row(
        val id: String,
        val role: String,
        val text: String,
        val source: String,
        val sessionId: String,
        val atMs: Long,
        val seq: Long,
    )

    data class Visible(
        val id: String,
        val role: String,
        val text: String,
        val atMs: Long,
        val seq: Long,
        val source: String,
    )

    fun normalize(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    fun contentKey(role: String, text: String): String = "$role:${normalize(text)}"

    fun isPrivateLane(sessionId: String): Boolean {
        val id = sessionId.trim()
        return id == "whale-pet" ||
            id.startsWith("pet-direct-") ||
            id.startsWith("whale-overlay-") ||
            id.startsWith("whale-worker-") ||
            id.startsWith("whale-offline-")
    }

    /** 写入共享记录时用的会话。调用方给出的真实会话优先，私有车道退回当前绑定。 */
    fun recordSession(bound: String?, explicit: String?): String {
        val given = explicit?.trim().orEmpty()
        if (given.isNotEmpty() && !isPrivateLane(given)) return given
        val current = bound?.trim().orEmpty()
        if (current.isNotEmpty() && !isPrivateLane(current)) return current
        return FALLBACK_SESSION
    }

    /** 桌宠正在看的会话。显式接续的 Harness 会话保持原样，普通聊天跟绑定会话走。 */
    fun displaySession(bound: String?, handoff: String?): String {
        val hand = handoff?.trim().orEmpty()
        if (hand.startsWith("session-")) return hand
        val current = bound?.trim().orEmpty()
        if (current.isNotEmpty() && !isPrivateLane(current)) return current
        return FALLBACK_SESSION
    }

    fun sameTurn(left: Visible, right: Visible): Boolean {
        if (left.id.isNotBlank() && left.id == right.id) return true
        if (left.role != right.role) return false
        if (normalize(left.text) != normalize(right.text)) return false
        if (left.atMs > 0L && right.atMs > 0L) return kotlin.math.abs(left.atMs - right.atMs) <= DEDUPE_WINDOW_MS
        return left.atMs <= 0L && right.atMs <= 0L
    }

    fun hasPair(rows: List<Row>, sessionId: String, user: String, assistant: String): Boolean {
        val wantedUser = normalize(user)
        val wantedAssistant = normalize(assistant)
        if (wantedUser.isEmpty() && wantedAssistant.isEmpty()) return true
        var pendingUser: String? = null
        for (row in visibleFor(rows, sessionId)) {
            if (row.role == "user") pendingUser = normalize(row.text)
            else if (row.role == "assistant" && pendingUser == wantedUser && normalize(row.text) == wantedAssistant) return true
        }
        return false
    }

    /**
     * 插件和界面会各写一次同一回合。只吞掉短时间里的重复，隔一会儿再说同一句仍要留下。
     */
    fun alreadyStored(existing: List<Row>, sessionId: String, user: String, assistant: String, now: Long): Boolean {
        val wantedUser = normalize(user)
        val wantedAssistant = normalize(assistant)
        if (wantedUser.isEmpty() && wantedAssistant.isEmpty()) return true
        val scoped = visibleFor(existing, sessionId)
        val lastUser = scoped.lastOrNull { it.role == "user" }
        val lastAssistant = scoped.lastOrNull { it.role == "assistant" }
        if (lastUser == null && lastAssistant == null) return false
        val userOk = wantedUser.isEmpty() || (lastUser != null && normalize(lastUser.text) == wantedUser)
        val assistantOk = wantedAssistant.isEmpty() || (lastAssistant != null && normalize(lastAssistant.text) == wantedAssistant)
        if (!userOk || !assistantOk) return false
        if (wantedUser.isNotEmpty() && wantedAssistant.isNotEmpty()) {
            if (lastUser == null || lastAssistant == null || lastAssistant.seq < lastUser.seq) return false
        }
        val stamp = listOfNotNull(
            lastAssistant?.takeIf { wantedAssistant.isNotEmpty() }?.atMs,
            lastUser?.takeIf { wantedUser.isNotEmpty() }?.atMs,
        ).filter { it > 0L }.maxOrNull() ?: return false
        return kotlin.math.abs(now - stamp) <= DEDUPE_WINDOW_MS
    }

    fun append(
        existing: List<Row>,
        sessionId: String,
        user: String,
        assistant: String,
        source: String,
        now: Long,
        userAtMs: Long = now,
        assistantAtMs: Long = if (user.isNotBlank()) now + 1 else now,
    ): List<Row> {
        val cleanUser = user.trim().take(USER_CAP)
        val cleanAssistant = assistant.trim().take(ASSISTANT_CAP)
        if (cleanUser.isEmpty() && cleanAssistant.isEmpty()) return existing
        val sid = sessionId.trim().ifBlank { FALLBACK_SESSION }
        if (alreadyStored(existing, sid, cleanUser, cleanAssistant, now)) return existing
        var seq = (existing.maxOfOrNull { it.seq } ?: 0L) + 1L
        val out = ArrayList<Row>(existing.size + 2)
        out.addAll(existing)
        if (cleanUser.isNotEmpty()) {
            out.add(Row("sync-$seq-u", "user", cleanUser, source, sid, if (userAtMs > 0L) userAtMs else 0L, seq))
            seq += 1
        }
        if (cleanAssistant.isNotEmpty()) {
            out.add(Row("sync-$seq-a", "assistant", cleanAssistant, source, sid, if (assistantAtMs > 0L) assistantAtMs else 0L, seq))
        }
        return if (out.size <= MAX_ITEMS) out else out.takeLast(MAX_ITEMS)
    }

    fun visibleFor(rows: List<Row>, sessionId: String): List<Row> {
        val sid = sessionId.trim()
        return rows.filter { it.sessionId.isEmpty() || it.sessionId == sid }.sortedBy { it.seq }
    }

    fun retag(rows: List<Row>, from: String, to: String): List<Row> {
        if (from.isBlank() || from == to) return rows
        return rows.map { row ->
            if (row.sessionId == from || (from == FALLBACK_SESSION && row.sessionId.isEmpty())) row.copy(sessionId = to) else row
        }
    }

    /**
     * 共享记录按时间排。本地还没写进记录的消息留在后面，atMs 为 0 的旧消息不再被排到最前然后删掉。
     */
    fun merge(local: List<Visible>, ledger: List<Row>, sessionId: String, limit: Int = 40): List<Visible> {
        val fromLedger = collapse(visibleFor(ledger, sessionId).map { it.toVisible() })
        val extras = ArrayList<Visible>()
        local.forEach { item ->
            if (item.text.isBlank() || (item.role != "user" && item.role != "assistant")) return@forEach
            if (fromLedger.none { sameTurn(it, item) } && extras.none { sameTurn(it, item) }) extras.add(item.copy(text = item.text.trim()))
        }
        val timed = (fromLedger + extras.filter { it.atMs > 0L }).sortedWith(compareBy({ it.atMs }, { it.seq }))
        val untimed = extras.filter { it.atMs <= 0L }
        var clock = timed.lastOrNull()?.atMs ?: 0L
        val stamped = untimed.map { item ->
            clock += 1
            item.copy(atMs = clock, seq = Long.MAX_VALUE)
        }
        if (limit <= 0 || timed.size + stamped.size <= limit) {
            val all = ArrayList<Visible>(timed.size + stamped.size)
            all.addAll(timed)
            all.addAll(stamped)
            return all
        }
        val keptTimed = if (timed.size <= limit) timed else timed.takeLast(limit)
        val room = (limit - keptTimed.size).coerceAtLeast(0)
        val keptUntimed = if (room == 0) emptyList() else stamped.takeLast(room)
        val all = ArrayList<Visible>(keptTimed.size + keptUntimed.size)
        all.addAll(keptTimed)
        all.addAll(keptUntimed)
        return all
    }

    fun missing(local: List<Visible>, ledger: List<Row>, sessionId: String): List<Visible> {
        val known = local.filter { it.text.isNotBlank() }
        val floor = known.maxOfOrNull { it.atMs } ?: 0L
        return merge(emptyList(), ledger, sessionId, limit = Int.MAX_VALUE).filter { row ->
            known.none { sameTurn(it, row) } && (floor <= 0L || row.atMs >= floor)
        }
    }

    private fun collapse(rows: List<Visible>): List<Visible> {
        val out = ArrayList<Visible>()
        for (row in rows) {
            if (row.text.isBlank() || (row.role != "user" && row.role != "assistant")) continue
            if (out.any { sameTurn(it, row) }) continue
            out.add(row.copy(text = row.text.trim()))
        }
        return out
    }

    private fun Row.toVisible() = Visible(id, role, text, atMs, seq, source)
}
