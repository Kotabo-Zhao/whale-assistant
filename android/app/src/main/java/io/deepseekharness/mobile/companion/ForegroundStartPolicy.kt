package io.deepseekharness.mobile.companion

/**
 * Android 12 起从后台拉起前台服务会抛 ForegroundServiceStartNotAllowedException。
 * 这里按异常类名分类，调用方必须记进活动时间线，不能再用空的 runCatching 吞掉。
 *
 * 三个常驻服务继续用 specialUse：系统没有「悬浮球 / 本地会话保活 / 虚拟副屏预览」这种类型，
 * 清单里已经写了 Android 14 要求的 PROPERTY_SPECIAL_USE_FGS_SUBTYPE。换成 dataSync 会把保活说成数据同步。
 */
object ForegroundStartPolicy {
    enum class Outcome { STARTED, BLOCKED_FROM_BACKGROUND, DECLINED }

    fun classify(throwableClassName: String?): Outcome {
        val name = throwableClassName?.trim().orEmpty()
        if (name.isEmpty()) return Outcome.STARTED
        if (name.contains("ForegroundServiceStartNotAllowed") || name.contains("BackgroundServiceStartNotAllowed") || name.contains("StartForegroundCalled")) {
            return Outcome.BLOCKED_FROM_BACKGROUND
        }
        return Outcome.DECLINED
    }
}

/** 连续被系统打断时只提示一次，避免每次打开都再响一声。 */
internal object RecoveryHintPolicy {
    fun shouldPrompt(consecutiveFailures: Int, alreadyPrompted: Boolean): Boolean =
        consecutiveFailures >= 1 && !alreadyPrompted
}
