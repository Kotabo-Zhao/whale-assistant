package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 前缀断点观测：只记录哈希与计数，不记录消息正文、密钥或完整会话 ID。
 * 环形日志最多 200 条，落在 noBackup 目录，可随诊断分享导出。
 */
internal object WhalePrefixTrace {
    const val MAX_ENTRIES = 200

    fun sessionHash8(sessionId: String): String = sha256Hex(sessionId).take(8)

    fun messageHashes(messages: JSONArray): List<String> {
        val out = ArrayList<String>(messages.length())
        for (i in 0 until messages.length()) {
            val msg = messages.opt(i)
            out.add(sha256Hex(canonicalJson(msg)).take(16))
        }
        return out
    }

    /**
     * 与上一次请求的消息哈希逐项比较。
     * -1 表示本次数组是上一次的纯追加（或还没有上一次）；
     * 0 表示第一条（通常是 system）就变了；
     * 正数是第一条不同的消息下标。
     */
    fun prefixBreakAt(previous: List<String>, current: List<String>): Int {
        if (previous.isEmpty()) return -1
        val shared = minOf(previous.size, current.size)
        for (i in 0 until shared) {
            if (previous[i] != current[i]) return i
        }
        return if (current.size >= previous.size) -1 else current.size
    }

    @Synchronized
    fun resetForTest() {
        memory.clear()
        fileRootForTest = null
    }

    private val memory = ArrayDeque<JSONObject>()
    private var fileRootForTest: File? = null

    fun append(
        context: Context?,
        sessionId: String,
        scene: String,
        model: String,
        round: Int,
        promptTokens: Long,
        hitTokens: Long,
        missTokens: Long,
        messageCount: Int,
        prefixBreakAt: Int,
        breakReason: String,
    ) {
        val entry = JSONObject()
            .put("session", sessionHash8(sessionId))
            .put("scene", scene.take(24))
            .put("model", model.take(80))
            .put("round", round)
            .put("prompt", promptTokens.coerceAtLeast(0L))
            .put("hit", hitTokens.coerceAtLeast(0L))
            .put("miss", missTokens.coerceAtLeast(0L))
            .put("messages", messageCount)
            .put("prefixBreakAt", prefixBreakAt)
            .put("breakReason", breakReason.take(40))
        synchronized(memory) {
            memory.addLast(entry)
            while (memory.size > MAX_ENTRIES) memory.removeFirst()
        }
        val root = when {
            context != null -> File(context.applicationContext.noBackupFilesDir, "whale-prefix-trace")
            fileRootForTest != null -> fileRootForTest
            else -> null
        } ?: return
        runCatching { persist(root) }
    }

    fun bindTestRoot(dir: File) {
        fileRootForTest = dir
    }

    fun exportText(context: Context?): String {
        val fromDisk = context?.let { readDisk(File(it.applicationContext.noBackupFilesDir, "whale-prefix-trace")) }.orEmpty()
        val lines = if (fromDisk.isNotEmpty()) fromDisk else synchronized(memory) { memory.map { it.toString() } }
        if (lines.isEmpty()) return ""
        return buildString {
            append("# whale prefix trace (no message text, no secrets)\n")
            lines.takeLast(MAX_ENTRIES).forEach { append(it).append('\n') }
        }
    }

    private fun persist(root: File) {
        if (!root.isDirectory && !root.mkdirs()) return
        val snapshot = synchronized(memory) { JSONArray().apply { memory.forEach { put(it) } } }
        val dest = File(root, "trace.json")
        val tmp = File(root, "trace.json.tmp")
        tmp.writeText(snapshot.toString(), Charsets.UTF_8)
        if (dest.exists() && !dest.delete()) return
        if (!tmp.renameTo(dest)) {
            dest.writeText(snapshot.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun readDisk(root: File): List<String> {
        val file = File(root, "trace.json")
        if (!file.isFile) return emptyList()
        val arr = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.toString() }
    }

    internal fun canonicalJson(value: Any?): String {
        return when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> {
                val keys = value.keys().asSequence().toList().sorted()
                keys.joinToString(prefix = "{", postfix = "}") { key ->
                    JSONObject.quote(key) + ":" + canonicalJson(value.opt(key))
                }
            }
            is JSONArray -> {
                (0 until value.length()).joinToString(prefix = "[", postfix = "]") { idx ->
                    canonicalJson(value.opt(idx))
                }
            }
            is String -> JSONObject.quote(value)
            is Boolean, is Int, is Long -> value.toString()
            is Number -> JSONObject.numberToString(value)
            else -> JSONObject.quote(value.toString())
        }
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
