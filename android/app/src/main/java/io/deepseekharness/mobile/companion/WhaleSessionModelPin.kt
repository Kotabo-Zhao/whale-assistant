package io.deepseekharness.mobile.companion

import java.security.MessageDigest

/**
 * 同一会话里模型只选一次。高峰降档和预算降档只作用于新会话，
 * 以及压缩、旁路这类一次性调用；已经开始的会话保持字节级同一模型。
 */
internal object WhaleSessionModelPin {
    data class Result(
        val model: String,
        val switched: Boolean,
        val reason: String,
    )

    fun resolve(
        storedModel: String?,
        routedModel: String,
        storedFingerprint: String?,
        currentFingerprint: String,
        forceNewSession: Boolean,
    ): Result {
        val routed = routedModel.trim()
        val stored = storedModel?.trim().orEmpty()
        if (forceNewSession || stored.isEmpty()) {
            return Result(routed, stored.isNotEmpty() && stored != routed, "new_session")
        }
        if (!storedFingerprint.isNullOrEmpty() && storedFingerprint != currentFingerprint) {
            return Result(routed, true, "model_switch")
        }
        return Result(stored, false, "pinned")
    }

    /** 压缩与旁路：只有用户显式配置了 fast_model 才离开主会话模型。 */
    fun compactionModel(sessionModel: String, fastOverride: String): String {
        val fast = fastOverride.trim()
        if (fast.isNotEmpty()) return fast
        return sessionModel.trim()
    }

    /** 模型名 + 密钥指纹。指纹不可逆，日志里也不要写它。 */
    fun fingerprint(model: String, apiKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(apiKey.toByteArray(Charsets.UTF_8))
        val hex = digest.take(4).joinToString("") { "%02x".format(it) }
        return model.trim() + ":" + hex
    }
}
