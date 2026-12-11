package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 会话实际发给模型的消息，按 sessionId 落在 noBackup 目录。
 * 只追加；除压缩或显式重建外，下一轮请求必须是上一轮（含模型输出）的前缀延长。
 */
internal class WhaleSessionTranscript(private val root: File) {
    data class State(
        var frozenStablePrefix: String = "",
        var personaHash: String = "",
        var sessionModel: String = "",
        var toolsHash: String = "",
        var endpointUrl: String = "",
        var modelFingerprint: String = "",
        var clientTurnIndex: Int = 0,
        var lastAssistantTurnId: String = "",
        var deltaSignatures: JSONObject = JSONObject(),
        var messages: JSONArray = JSONArray(),
        var lastRequestHashes: JSONArray = JSONArray(),
        var frozenDirty: Boolean = false,
        var hardErrorStreak: Int = 0,
        var lastCompactedTurn: Int = -1,
        var lastSharedSyncMs: Long = 0L,
        var lastActiveAtMs: Long = 0L,
    )

    fun load(sessionId: String): State? {
        val file = fileFor(sessionId)
        if (!file.isFile) return null
        val obj = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        val lastSharedSync = obj.optLong("lastSharedSyncMs", 0L)
        val rawLastActive = obj.optLong("lastActiveAtMs", 0L)
        val lastActiveAt = when {
            rawLastActive > 0L -> rawLastActive
            lastSharedSync > 0L -> lastSharedSync
            else -> System.currentTimeMillis()
        }
        return State(
            frozenStablePrefix = obj.optString("frozenStablePrefix"),
            personaHash = obj.optString("personaHash"),
            sessionModel = obj.optString("sessionModel"),
            toolsHash = obj.optString("toolsHash"),
            endpointUrl = obj.optString("endpointUrl"),
            modelFingerprint = obj.optString("modelFingerprint"),
            clientTurnIndex = obj.optInt("clientTurnIndex"),
            lastAssistantTurnId = obj.optString("lastAssistantTurnId"),
            deltaSignatures = obj.optJSONObject("deltaSignatures") ?: JSONObject(),
            messages = obj.optJSONArray("messages") ?: JSONArray(),
            lastRequestHashes = obj.optJSONArray("lastRequestHashes") ?: JSONArray(),
            frozenDirty = obj.optBoolean("frozenDirty"),
            hardErrorStreak = obj.optInt("hardErrorStreak"),
            lastCompactedTurn = obj.optInt("lastCompactedTurn", -1),
            lastSharedSyncMs = lastSharedSync,
            lastActiveAtMs = lastActiveAt,
        )
    }

    fun save(sessionId: String, state: State) {
        if (!root.isDirectory && !root.mkdirs()) return
        state.lastActiveAtMs = System.currentTimeMillis()
        val obj = JSONObject()
            .put("version", 1)
            .put("frozenStablePrefix", state.frozenStablePrefix)
            .put("personaHash", state.personaHash)
            .put("sessionModel", state.sessionModel)
            .put("toolsHash", state.toolsHash)
            .put("endpointUrl", state.endpointUrl)
            .put("modelFingerprint", state.modelFingerprint)
            .put("clientTurnIndex", state.clientTurnIndex)
            .put("lastAssistantTurnId", state.lastAssistantTurnId)
            .put("deltaSignatures", state.deltaSignatures)
            .put("messages", state.messages)
            .put("lastRequestHashes", state.lastRequestHashes)
            .put("frozenDirty", state.frozenDirty)
            .put("hardErrorStreak", state.hardErrorStreak)
            .put("lastCompactedTurn", state.lastCompactedTurn)
            .put("lastSharedSyncMs", state.lastSharedSyncMs)
            .put("lastActiveAtMs", state.lastActiveAtMs)
        val dest = fileFor(sessionId)
        val tmp = File(root, dest.name + ".tmp")
        tmp.writeText(obj.toString(), Charsets.UTF_8)
        if (dest.exists() && !dest.delete()) return
        if (!tmp.renameTo(dest)) {
            dest.writeText(obj.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun delete(sessionId: String) {
        fileFor(sessionId).delete()
        File(root, fileFor(sessionId).name + ".tmp").delete()
    }

    fun markAllFrozenDirty() {
        val files = root.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }.orEmpty()
        for (file in files) {
            val obj = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            obj.put("frozenDirty", true)
            val tmp = File(root, file.name + ".tmp")
            tmp.writeText(obj.toString(), Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(obj.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun fileFor(sessionId: String): File {
        val slug = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "session" }
        val hash = WhalePrefixTrace.sessionHash8(sessionId)
        return File(root, "$slug-$hash.json")
    }

    companion object {
        fun forContext(context: Context): WhaleSessionTranscript {
            val dir = File(context.applicationContext.noBackupFilesDir, "whale-transcripts")
            return WhaleSessionTranscript(dir)
        }

        fun hashesOf(arr: JSONArray): List<String> {
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            return out
        }
    }
}
