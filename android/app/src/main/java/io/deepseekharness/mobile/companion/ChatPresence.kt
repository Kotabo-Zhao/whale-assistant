package io.deepseekharness.mobile.companion

/** 对话页是否正在被看着。网页上报后两分钟内有效，避免进程停在「正在看」上把通知一直吞掉。 */
internal object ChatPresence {
    private const val FRESH_MS = 2L * 60L * 1000L

    @Volatile var visible: Boolean = false
    @Volatile var updatedAtMs: Long = 0L

    fun note(isVisible: Boolean, nowMs: Long = System.currentTimeMillis()) {
        visible = isVisible
        updatedAtMs = nowMs
    }

    fun isViewing(nowMs: Long = System.currentTimeMillis()): Boolean =
        visible && updatedAtMs > 0L && nowMs - updatedAtMs in 0..FRESH_MS
}
