package io.deepseekharness.mobile.companion

/**
 * 发现重复请求后只提议一次，等主人点头才建例行。拒绝后同一指纹不再提。
 * 不会在提议之前自动创建任何定时任务。
 */
internal object OfferRoutinePolicy {
    const val ACCEPT = "每天这个时间帮我做"
    const val DECLINE = "这类不用再提议"
    const val UNDO = "取消刚才的例行"
    private const val MIN_COUNT = 3

    data class Signal(
        val fingerprint: String,
        val count: Int,
        val hours: List<Int>,
        val offeredAt: Long?,
        val declined: Boolean,
        val acceptedTaskId: String = "",
        val acceptedAt: Long = 0L,
    )

    fun fingerprint(message: String): String? {
        val text = message.trim()
        if (text.length < 4 || text.length > 80) return null
        if (text == ACCEPT || text == DECLINE || text == UNDO) return null
        val intent = when {
            text.contains("天气") -> "查天气"
            text.contains("新闻") || text.contains("头条") -> "看新闻"
            text.contains("日程") || text.contains("日历") -> "看日程"
            text.contains("待办") -> "看待办"
            text.contains("股价") || text.contains("股票") -> "查股价"
            text.contains("汇率") -> "查汇率"
            else -> return null
        }
        val skip = setOf("天气", "今天", "明天", "早上", "上午", "中午", "晚上", "帮我", "一下", "查询", "看看", "新闻", "日程", "待办", "股价", "汇率")
        val place = Regex("[\\u4e00-\\u9fff]{2,8}").findAll(text).map { it.value }.firstOrNull { it !in skip } ?: "*"
        return "$intent|$place"
    }

    fun observe(existing: Signal?, message: String, hour: Int, nowMs: Long): Signal? {
        val fp = fingerprint(message) ?: return existing
        val base = if (existing != null && existing.fingerprint == fp) existing else Signal(fp, 0, emptyList(), null, false)
        if (base.declined || base.offeredAt != null) return base
        val hours = (base.hours + hour.coerceIn(0, 23)).takeLast(8)
        return base.copy(count = base.count + 1, hours = hours)
    }

    fun clustered(hours: List<Int>): Boolean {
        if (hours.size < MIN_COUNT) return false
        val recent = hours.takeLast(MIN_COUNT)
        return recent.max() - recent.min() <= 4
    }

    fun shouldOffer(signal: Signal): Boolean =
        signal.count >= MIN_COUNT &&
            clustered(signal.hours) &&
            signal.offeredAt == null &&
            !signal.declined &&
            signal.acceptedTaskId.isEmpty()

    fun offerLine(signal: Signal): String {
        val hour = signal.hours.lastOrNull() ?: 8
        return "你最近几次都在这个点附近让我${signal.fingerprint.substringBefore('|')}。要不要每天 ${hour} 点左右帮你做？回复「$ACCEPT」或「$DECLINE」。"
    }

    fun markOffered(signal: Signal, nowMs: Long): Signal = signal.copy(offeredAt = nowMs)

    fun decline(signal: Signal): Signal = signal.copy(declined = true, offeredAt = signal.offeredAt ?: 0L)

    fun minutesUntilHour(nowHour: Int, nowMinute: Int, targetHour: Int): Long {
        val now = nowHour * 60 + nowMinute
        val target = targetHour.coerceIn(0, 23) * 60
        val delta = if (target > now) target - now else target + 24 * 60 - now
        return delta.coerceAtLeast(1).toLong()
    }
}
