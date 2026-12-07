package io.deepseekharness.mobile.companion

/**
 * 统一打扰决策。生产代码里的通知出口先问这里，再决定响铃、只留在对话里，还是推迟到摘要。
 *
 * 顺序：去重 → 正在看对话则不响 → 紧急（到点提醒 / 需要确认）直接通知 →
 * 静默时段、勿扰、每日上限、[WhaleProactiveEngine.shouldIntervene] 不通过则进摘要。
 */
internal object InterruptionPolicy {
    enum class Urgency { SILENT, DIGEST, NORMAL, URGENT }

    enum class Kind { DROP, IN_APP_ONLY, DEFER_TO_DIGEST, NOTIFY }

    const val DAILY_NON_URGENT_CAP = 3
    const val DEDUPE_WINDOW_MS = 6L * 60L * 60L * 1000L
    const val DIGEST_NOTIFICATION_ID = 42090
    const val CHANNEL_URGENT = "whale_interrupt_urgent_v1"
    const val CHANNEL_NORMAL = "whale_interrupt_normal_v1"
    const val CHANNEL_DIGEST = "whale_interrupt_digest_v1"

    data class Request(
        val source: String,
        val dedupeKey: String,
        val urgency: Urgency,
        val eventValue: Int = 60,
        val title: String = "",
        val body: String = "",
    )

    data class World(
        val nowMs: Long,
        val chatVisible: Boolean,
        val quietHours: Boolean,
        val dndActive: Boolean,
        val nonUrgentSentToday: Int,
        val recentKeys: Set<String>,
        val isUserBusy: Boolean = false,
        val minutesSinceLastPrompt: Long = 10_000L,
        val dismissedStreak: Int = 0,
        val unansweredStreak: Int = 0,
        val dailyCap: Int = DAILY_NON_URGENT_CAP,
    )

    data class Decision(
        val kind: Kind,
        val countsAgainstCap: Boolean,
        val channel: String,
        val notificationId: Int,
    )

    /** 未单独打开免打扰时，非紧急通知仍默认避开 22:00–08:00。主人自己设的提醒走紧急档，不受这里影响。 */
    fun quietForUnsolicited(enabled: Boolean, start: Int, end: Int, minuteOfDay: Int): Boolean {
        val windowStart = if (enabled) start else 22 * 60
        val windowEnd = if (enabled) end else 8 * 60
        return CompanionQuietHours.contains(true, windowStart, windowEnd, minuteOfDay)
    }

    fun notificationIdFor(dedupeKey: String): Int {
        val hash = dedupeKey.hashCode() and 0x1FFF
        return 43_000 + hash
    }

    fun channelFor(urgency: Urgency): String = when (urgency) {
        Urgency.URGENT -> CHANNEL_URGENT
        Urgency.DIGEST, Urgency.SILENT -> CHANNEL_DIGEST
        Urgency.NORMAL -> CHANNEL_NORMAL
    }

    fun decide(request: Request, world: World): Decision {
        val id = notificationIdFor(request.dedupeKey)
        if (request.dedupeKey.isNotBlank() && request.dedupeKey in world.recentKeys) {
            return Decision(Kind.DROP, false, "", id)
        }
        if (request.urgency == Urgency.SILENT) {
            return Decision(Kind.DROP, false, "", id)
        }
        if (request.urgency == Urgency.DIGEST) {
            return Decision(Kind.DEFER_TO_DIGEST, false, CHANNEL_DIGEST, DIGEST_NOTIFICATION_ID)
        }
        if (world.chatVisible) {
            return Decision(Kind.IN_APP_ONLY, false, "", id)
        }
        if (request.urgency == Urgency.URGENT) {
            return Decision(Kind.NOTIFY, false, CHANNEL_URGENT, id)
        }
        val budgetLeft = world.dailyCap - world.nonUrgentSentToday.coerceAtLeast(0)
        val blockedByContext = world.quietHours || world.dndActive || budgetLeft <= 0
        val intervene = WhaleProactiveEngine.shouldIntervene(
            eventValue = request.eventValue,
            isUserBusy = world.isUserBusy,
            minutesSinceLastPrompt = world.minutesSinceLastPrompt,
            dismissedStreak = world.dismissedStreak,
            isQuietHours = false,
            unansweredStreak = world.unansweredStreak,
        )
        if (blockedByContext || !intervene) {
            return Decision(Kind.DEFER_TO_DIGEST, false, CHANNEL_DIGEST, DIGEST_NOTIFICATION_ID)
        }
        return Decision(Kind.NOTIFY, true, channelFor(request.urgency), id)
    }

    fun pruneRecent(entries: List<Pair<String, Long>>, nowMs: Long, windowMs: Long = DEDUPE_WINDOW_MS): List<Pair<String, Long>> =
        entries.filter { it.first.isNotBlank() && nowMs - it.second in 0..windowMs }

    /** 早上 8 点后发早间摘要，20 点后发晚间摘要。返回要写入的桶名；null 表示这次不发。 */
    fun digestBucket(hour: Int, today: String, lastBucket: String, pending: Int): String? {
        if (pending <= 0 || today.isBlank()) return null
        if (hour >= 20 && lastBucket != "$today-evening") return "$today-evening"
        if (hour in 8..19 && lastBucket != "$today-morning") return "$today-morning"
        return null
    }

    data class DigestItem(val dedupeKey: String, val title: String, val body: String, val atMs: Long)

    fun addDigest(items: List<DigestItem>, item: DigestItem, cap: Int = 12): List<DigestItem> {
        val kept = items.filterNot { it.dedupeKey == item.dedupeKey }
        return (kept + item).takeLast(cap)
    }

    fun summarizeDigest(items: List<DigestItem>): String {
        if (items.isEmpty()) return ""
        val titles = items.map { it.title.trim() }.filter { it.isNotEmpty() }.distinct().take(4)
        val extra = items.size - titles.size
        val head = titles.joinToString("、")
        return if (extra > 0) "$head 等 ${items.size} 件" else head
    }
}
