package io.deepseekharness.mobile.companion

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 端侧 KV Prefix Cache 保活守卫（对齐 DeepSeek Harness 95%–99% 前缀缓存命中率）。
 *
 * 解决手机端缓存命中率偏低（70%–80%）的两大核心问题：
 * 1. **会话级稳定上下文冻结（[getOrFreezeSessionPrefix]）**：将本会话内极少变化的「主人档案 + 记忆薄索引 + 长期目标 + 延迟工具索引 + 技能/MCP 目录」
 *    在首轮冻结为独立的不可变前缀块（放在 `messages[1]`），后续轮次 100% 命中服务端 KV Cache，不再每轮重复塞入末尾未缓存区；
 * 2. **跨轮用户消息原样回放（[recordSentUserPayload] / [resolveHistoryUserContent]）**：第 N 轮实际发给模型的是 `turnDelta + userText`，
 *    第 N+1 轮从 UI 历史还原 `recentHistory` 时若剥离了 `turnDelta` 会直接击穿上一整轮的 `user + assistant` 缓存；
 *    本守卫按 `(sessionId, userTurnIndex, rawTextHash)` 记住实际发送的完整 `userPayload` 并在后续轮次原样回放，保证前缀字节 100% 一致。
 */
internal object WhaleKvPrefixCacheGuard {

    private const val MAX_SESSIONS = 16
    private const val MAX_TURNS_PER_SESSION = 40

    private val frozenSessionPrefix = ConcurrentHashMap<String, String>()
    private val sentUserPayloads = ConcurrentHashMap<String, LinkedHashMap<String, String>>()
    private val lastTurnDeltaSignature = ConcurrentHashMap<String, String>()

    fun clearSession(sessionId: String) {
        frozenSessionPrefix.remove(sessionId)
        sentUserPayloads.remove(sessionId)
        lastTurnDeltaSignature.keys.filter { it.startsWith("$sessionId::") }.forEach { lastTurnDeltaSignature.remove(it) }
    }

    /** 测试隔离：丢掉全部进程内守卫状态。磁盘上的转录不受影响。 */
    fun resetForTest() {
        frozenSessionPrefix.clear()
        sentUserPayloads.clear()
        lastTurnDeltaSignature.clear()
    }

    /** 结构性状态变更（清记忆、消解冲突、造工具、加 MCP、改档案）时失效冻结前缀，下轮自动刷新最新状态。 */
    fun invalidateAllSessionPrefixes(transcripts: WhaleSessionTranscript? = null) {
        frozenSessionPrefix.clear()
        transcripts?.markAllFrozenDirty()
    }

    fun importDeltaSignatures(sessionId: String, raw: JSONObject) {
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            lastTurnDeltaSignature["$sessionId::$key"] = raw.optString(key)
        }
    }

    fun exportDeltaSignatures(sessionId: String): JSONObject {
        val prefix = "$sessionId::"
        val out = JSONObject()
        lastTurnDeltaSignature.forEach { (key, value) ->
            if (key.startsWith(prefix)) out.put(key.removePrefix(prefix), value)
        }
        return out
    }

    /**
     * 获取或冻结本会话的稳定上下文前缀（首轮计算并锁定，同会话后续轮次返回完全一致的字符串）。
     */
    fun getOrFreezeSessionPrefix(sessionId: String, builder: () -> String): String {
        frozenSessionPrefix[sessionId]?.let { return it }
        if (frozenSessionPrefix.size >= MAX_SESSIONS) {
            frozenSessionPrefix.clear()
        }
        val built = builder().trim()
        frozenSessionPrefix[sessionId] = built
        return built
    }

    private fun turnKey(userTurnIndex: Int, rawUserText: String): String =
        "$userTurnIndex:${rawUserText.trim().hashCode()}"

    /**
     * 记录本轮实际发送给模型的完整 `userPayload`（含增量动态上下文），供后续轮次原样回放以保前缀命中。
     */
    fun recordSentUserPayload(sessionId: String, userTurnIndex: Int, rawUserText: String, sentPayload: String) {
        if (sentPayload.isBlank() || sentPayload == rawUserText) return
        if (sentUserPayloads.size >= MAX_SESSIONS && !sentUserPayloads.containsKey(sessionId)) {
            sentUserPayloads.clear()
        }
        val map = sentUserPayloads.getOrPut(sessionId) { LinkedHashMap() }
        synchronized(map) {
            map[turnKey(userTurnIndex, rawUserText)] = sentPayload
            while (map.size > MAX_TURNS_PER_SESSION) {
                val firstKey = map.keys.firstOrNull() ?: break
                map.remove(firstKey)
            }
        }
    }

    /**
     * 还原历史中某条 `user` 消息当时实际发送的完整字节序列，若未命中缓存则回退原始文本。
     */
    fun resolveHistoryUserContent(sessionId: String, userTurnIndex: Int, rawUserText: String): String {
        val map = sentUserPayloads[sessionId] ?: return rawUserText
        return synchronized(map) {
            map[turnKey(userTurnIndex, rawUserText)] ?: rawUserText
        }
    }

    /**
     * 增量去重：若本轮的情感/关注清单等动态增量与上一轮完全一致，则跳过重复注入，进一步缩小每轮未缓存尾巴。
     */
    fun filterUnchangedDelta(sessionId: String, key: String, content: String): String {
        val clean = content.trim()
        if (clean.isEmpty()) return ""
        val compositeKey = "$sessionId::$key"
        val prev = lastTurnDeltaSignature[compositeKey]
        if (prev == clean) return ""
        if (lastTurnDeltaSignature.size > MAX_SESSIONS * 8) {
            lastTurnDeltaSignature.clear()
        }
        lastTurnDeltaSignature[compositeKey] = clean
        return clean
    }
}
