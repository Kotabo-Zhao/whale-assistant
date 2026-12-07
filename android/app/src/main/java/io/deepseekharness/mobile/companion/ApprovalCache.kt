package io.deepseekharness.mobile.companion

/**
 * 批准记忆不再永久有效。
 * 对外发送、付款、不可恢复的删除每次都要问；安装类可以记住 12 小时。
 * 旧版本写在字符串集合里的永久批准，升级时按同一规则迁移：危险项直接作废，其余给一个过期时间。
 */
internal object ApprovalCache {
    data class Entry(val fingerprint: String, val expiresAtMs: Long)

    fun toolName(fingerprint: String): String {
        val parts = fingerprint.split('|')
        return if (parts.size >= 2) parts[1] else ""
    }

    fun argsOf(fingerprint: String): String {
        val tool = toolName(fingerprint)
        if (tool.isEmpty()) return "{}"
        val marker = "|$tool|"
        val index = fingerprint.indexOf(marker)
        if (index < 0) return "{}"
        return fingerprint.substring(index + marker.length).ifBlank { "{}" }
    }

    fun migrateLegacy(fingerprints: Set<String>, nowMs: Long): List<Entry> =
        fingerprints.mapNotNull { fingerprint ->
            val tool = toolName(fingerprint)
            if (tool.isEmpty()) return@mapNotNull null
            val retention = WhaleConversationExperience.approvalRetention(tool, argsOf(fingerprint))
            if (retention != WhaleConversationExperience.ApprovalRetention.TIMED) null
            else Entry(fingerprint, nowMs + WhaleConversationExperience.APPROVAL_TTL_MS)
        }

    fun isLive(expiresAtMs: Long, nowMs: Long): Boolean = expiresAtMs > nowMs
}
