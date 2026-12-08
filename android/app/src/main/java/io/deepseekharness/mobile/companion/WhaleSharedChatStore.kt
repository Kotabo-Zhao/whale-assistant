package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * App 主对话和桌宠共用的可见聊天记录。
 * 按会话编号分开；whale-main 上先写下的内容，会在 App 绑定真实会话时挪过去。
 * 悬浮确认、后台 Worker、离线队列不占用这条记录的会话编号。
 */
internal object WhaleSharedChatStore {
    private const val FILE_NAME = "whale-shared-chat-v1.json"
    private const val SESSION_NAME = "whale-shared-chat-session.txt"
    private const val LIVE_NAME = "whale-shared-chat-live.json"
    private const val LIVE_STALE_MS = 120_000L

    data class Live(val sessionId: String, val source: String, val text: String, val phase: String, val atMs: Long)

    private fun dir(context: Context): File = context.applicationContext.filesDir

    @Synchronized
    fun list(context: Context, sinceMs: Long = 0L, sinceSeq: Long = -1L, sessionId: String? = null): JSONArray =
        encode(query(readRows(dir(context)), sinceMs, sinceSeq, sessionId))

    @Synchronized
    fun rows(context: Context): List<SharedConversationSync.Row> = readRows(dir(context))

    @Synchronized
    fun boundSession(context: Context): String? = readBound(dir(context))

    @Synchronized
    fun bindSession(context: Context, sessionId: String): String = bindSession(dir(context), sessionId)

    @Synchronized
    fun appendTurn(context: Context, userText: String, assistantText: String, source: String, sessionId: String? = null) {
        appendTurn(dir(context), userText, assistantText, source, sessionId, System.currentTimeMillis())
    }

    @Synchronized
    fun backfill(context: Context, sessionId: String, messages: List<SharedConversationSync.Visible>) {
        backfill(dir(context), sessionId, messages, System.currentTimeMillis())
    }

    @Synchronized
    fun publishLive(context: Context, sessionId: String, source: String, text: String, phase: String) {
        val clean = text.trim().take(SharedConversationSync.ASSISTANT_CAP)
        val phaseClean = phase.trim().take(80)
        val sid = sessionId.trim()
        if (sid.isEmpty() || (clean.isEmpty() && phaseClean.isEmpty())) return
        writeLive(dir(context), Live(sid, source.ifBlank { "app" }, clean, phaseClean, System.currentTimeMillis()))
    }

    @Synchronized
    fun clearLive(context: Context, sessionId: String, source: String) {
        val root = dir(context)
        val live = readLive(root, System.currentTimeMillis()) ?: return
        if (live.sessionId == sessionId.trim() && live.source == source) File(root, LIVE_NAME).delete()
    }

    @Synchronized
    fun readLive(context: Context): Live? = readLive(dir(context), System.currentTimeMillis())

    internal fun bindSession(root: File, sessionId: String): String {
        val next = sessionId.trim()
        require(next.isNotEmpty() && !SharedConversationSync.isPrivateLane(next)) { "不能把桌宠绑到隔离会话上" }
        val previous = readBound(root)
        if (previous == next) return next
        if (previous == null || previous == SharedConversationSync.FALLBACK_SESSION) {
            val rows = readRows(root)
            val moved = SharedConversationSync.retag(rows, SharedConversationSync.FALLBACK_SESSION, next)
            if (moved != rows) writeRows(root, moved)
        }
        writeBound(root, next)
        return next
    }

    internal fun appendTurn(root: File, userText: String, assistantText: String, source: String, sessionId: String?, now: Long) {
        val sid = SharedConversationSync.recordSession(readBound(root), sessionId)
        if (readBound(root).isNullOrBlank() && sid == SharedConversationSync.FALLBACK_SESSION) writeBound(root, sid)
        val next = SharedConversationSync.append(readRows(root), sid, userText, assistantText, source, now)
        writeRows(root, next)
    }

    internal fun backfill(root: File, sessionId: String, messages: List<SharedConversationSync.Visible>, now: Long) {
        val sid = SharedConversationSync.recordSession(readBound(root), sessionId)
        var rows = readRows(root)
        var index = 0
        while (index < messages.size) {
            val current = messages[index]
            val next = messages.getOrNull(index + 1)
            if (current.role == "user" && next != null && next.role == "assistant") {
                if (!SharedConversationSync.hasPair(rows, sid, current.text, next.text)) {
                    val stamp = listOf(current.atMs, next.atMs).filter { it > 0L }.maxOrNull() ?: now
                    rows = SharedConversationSync.append(
                        rows,
                        sid,
                        current.text,
                        next.text,
                        "pet",
                        stamp,
                        userAtMs = current.atMs,
                        assistantAtMs = next.atMs,
                    )
                }
                index += 2
            } else {
                index += 1
            }
        }
        writeRows(root, rows)
    }

    internal fun readRows(root: File): List<SharedConversationSync.Row> {
        val file = File(root, FILE_NAME)
        if (!file.isFile) return emptyList()
        val arr = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray())
        return decode(arr)
    }

    internal fun query(rows: List<SharedConversationSync.Row>, sinceMs: Long, sinceSeq: Long, sessionId: String?): List<SharedConversationSync.Row> {
        val sid = sessionId?.trim().orEmpty()
        return rows.filter { row ->
            (sinceMs <= 0L || row.atMs > sinceMs) &&
                (sinceSeq < 0L || row.seq > sinceSeq) &&
                (sid.isEmpty() || row.sessionId.isEmpty() || row.sessionId == sid)
        }
    }

    internal fun decode(arr: JSONArray): List<SharedConversationSync.Row> {
        var maxSeq = 0L
        val raw = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            raw.add(item)
            if (item.has("seq")) maxSeq = maxOf(maxSeq, item.optLong("seq"))
        }
        val out = ArrayList<SharedConversationSync.Row>(raw.size)
        for (item in raw) {
            val role = item.optString("role", "")
            val text = item.optString("text", "")
            if ((role != "user" && role != "assistant") || text.isBlank()) continue
            val seq = if (item.has("seq")) item.optLong("seq") else ++maxSeq
            maxSeq = maxOf(maxSeq, seq)
            out.add(
                SharedConversationSync.Row(
                    id = item.optString("id").ifBlank { "sync-$seq-${role.take(1)}" },
                    role = role,
                    text = text,
                    source = item.optString("source", "app"),
                    sessionId = item.optString("sessionId", ""),
                    atMs = item.optLong("atMs", 0L),
                    seq = seq,
                ),
            )
        }
        return out
    }

    private fun encode(rows: List<SharedConversationSync.Row>): JSONArray {
        val arr = JSONArray()
        rows.forEach { row ->
            arr.put(
                JSONObject()
                    .put("id", row.id)
                    .put("role", row.role)
                    .put("text", row.text)
                    .put("source", row.source)
                    .put("sessionId", row.sessionId)
                    .put("atMs", row.atMs)
                    .put("seq", row.seq),
            )
        }
        return arr
    }

    private fun writeRows(root: File, rows: List<SharedConversationSync.Row>) {
        if (!root.isDirectory && !root.mkdirs()) return
        val file = File(root, FILE_NAME)
        val tmp = File(root, "$FILE_NAME.tmp")
        tmp.writeText(encode(rows).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(encode(rows).toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun readBound(root: File): String? =
        File(root, SESSION_NAME).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }

    private fun writeBound(root: File, sessionId: String) {
        if (!root.isDirectory && !root.mkdirs()) return
        File(root, SESSION_NAME).writeText(sessionId, Charsets.UTF_8)
    }

    private fun writeLive(root: File, live: Live) {
        if (!root.isDirectory && !root.mkdirs()) return
        File(root, LIVE_NAME).writeText(
            JSONObject()
                .put("sessionId", live.sessionId)
                .put("source", live.source)
                .put("text", live.text)
                .put("phase", live.phase)
                .put("atMs", live.atMs)
                .toString(),
            Charsets.UTF_8,
        )
    }

    private fun readLive(root: File, now: Long): Live? {
        val file = File(root, LIVE_NAME)
        if (!file.isFile) return null
        val obj = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        val at = obj.optLong("atMs", 0L)
        if (at <= 0L || now - at > LIVE_STALE_MS) return null
        val text = obj.optString("text", "").trim()
        val phase = obj.optString("phase", "").trim()
        if (text.isEmpty() && phase.isEmpty()) return null
        return Live(
            sessionId = obj.optString("sessionId", ""),
            source = obj.optString("source", ""),
            text = text,
            phase = phase,
            atMs = at,
        )
    }
}
