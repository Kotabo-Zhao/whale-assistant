package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 主界面（App）与悬浮桌宠（Pet）双向同步的轻量共享聊天记录存储。
 * 同时为跨端对话提供增量上下文桥接（不击穿本端 KV Prefix Cache）。
 */
internal object WhaleSharedChatStore {
    private const val FILE_NAME = "whale-shared-chat-v1.json"
    private const val MAX_ITEMS = 48
    private const val DEDUP_WINDOW_MS = 15_000L

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    fun list(context: Context, sinceMs: Long = 0L): JSONArray {
        val f = file(context)
        if (!f.isFile) return JSONArray()
        val arr = runCatching { JSONArray(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray())
        if (sinceMs <= 0L) return arr
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optLong("atMs", 0L) > sinceMs) out.put(item)
        }
        return out
    }

    @Synchronized
    fun latestAtMs(context: Context): Long {
        val arr = list(context)
        var maxAt = 0L
        for (i in 0 until arr.length()) {
            val at = arr.optJSONObject(i)?.optLong("atMs", 0L) ?: 0L
            if (at > maxAt) maxAt = at
        }
        return maxAt
    }

    @Synchronized
    fun appendTurn(
        context: Context,
        userText: String,
        assistantText: String,
        source: String,
        sessionId: String = "",
    ) {
        val u = userText.trim().take(2000)
        val a = assistantText.trim().take(4000)
        if (u.isEmpty() && a.isEmpty()) return
        val now = System.currentTimeMillis()
        val existing = list(context)

        // 去重保护：同一端在短时间内重复落盘相同对话时跳过（避免 BubbleChat 与 BubbleHistory 双写）
        val tailCount = existing.length()
        if (tailCount > 0) {
            val lastItem = existing.optJSONObject(tailCount - 1)
            val prevItem = if (tailCount >= 2) existing.optJSONObject(tailCount - 2) else null
            val lastAge = now - (lastItem?.optLong("atMs", 0L) ?: 0L)
            if (lastAge in 0..DEDUP_WINDOW_MS && lastItem?.optString("source") == source) {
                val sameAssistant = a.isNotEmpty() && lastItem.optString("role") == "assistant" && lastItem.optString("text") == a
                val sameUser = u.isEmpty() || (prevItem?.optString("role") == "user" && prevItem.optString("text") == u)
                if (sameAssistant && sameUser) return
            }
        }

        val next = JSONArray()
        val keepFrom = (existing.length() - (MAX_ITEMS - 2)).coerceAtLeast(0)
        for (i in keepFrom until existing.length()) {
            next.put(existing.get(i))
        }
        if (u.isNotEmpty()) {
            next.put(
                JSONObject()
                    .put("id", "sync-u-$now")
                    .put("role", "user")
                    .put("text", u)
                    .put("source", source)
                    .put("sessionId", sessionId)
                    .put("atMs", now),
            )
        }
        if (a.isNotEmpty()) {
            next.put(
                JSONObject()
                    .put("id", "sync-a-${now + 1}")
                    .put("role", "assistant")
                    .put("text", a)
                    .put("source", source)
                    .put("sessionId", sessionId)
                    .put("atMs", now + 1),
            )
        }
        runCatching {
            val f = file(context)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(next.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(next.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /**
     * 纯函数：从共享聊天数组中筛选另一端的新增对话并拼装跨端上下文桥接提示词。
     * 返回 (promptText, newestIncludedAtMs)。
     */
    internal fun formatCrossChannelBridge(
        rows: JSONArray,
        currentSource: String,
        sinceMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        fallbackWindowMs: Long = 4L * 60L * 60L * 1000L,
        maxEntries: Int = 10,
        maxChars: Int = 2_400,
    ): Pair<String, Long> {
        if (rows.length() == 0) return "" to sinceMs
        val cutoff = if (sinceMs > 0L) sinceMs else (nowMs - fallbackWindowMs).coerceAtLeast(0L)
        val picked = ArrayList<JSONObject>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val src = row.optString("source", "")
            if (src.isBlank() || src == currentSource) continue
            val atMs = row.optLong("atMs", 0L)
            if (atMs <= cutoff) continue
            val role = row.optString("role", "")
            val text = row.optString("text", "").trim()
            if ((role != "user" && role != "assistant") || text.isEmpty()) continue
            picked.add(row)
        }
        if (picked.isEmpty()) return "" to sinceMs
        val recent = picked.takeLast(maxEntries)
        val otherLabel = if (currentSource == "pet") "App 主界面" else "悬浮桌宠"
        val sb = StringBuilder("[跨端实时对话同步：你刚刚在「$otherLabel」与主人聊过以下内容，请自然衔接，不要假装不知道]\n")
        var maxAt = sinceMs
        for (row in recent) {
            val roleLabel = if (row.optString("role") == "user") "主人" else "你"
            val text = row.optString("text", "").trim().replace(Regex("\\s+"), " ").take(360)
            val line = "- $roleLabel：$text\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
            val at = row.optLong("atMs", 0L)
            if (at > maxAt) maxAt = at
        }
        return sb.toString().trim() to maxAt
    }

    fun buildCrossChannelBridgePrompt(
        context: Context,
        currentSource: String,
        sinceMs: Long,
        maxEntries: Int = 10,
        maxChars: Int = 2_400,
    ): Pair<String, Long> {
        val rows = list(context)
        return formatCrossChannelBridge(
            rows = rows,
            currentSource = currentSource,
            sinceMs = sinceMs,
            maxEntries = maxEntries,
            maxChars = maxChars,
        )
    }
}
