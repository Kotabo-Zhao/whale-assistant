package io.deepseekharness.mobile.companion

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A model may report a calculated local time even when the phone saved a different one.
 * Replace only the confirmation. Keep independent answers (e.g. the current battery level).
 * Titles are shown verbatim by the receipt card, never interpreted as assistant markdown. */
internal object ReminderResponse {
    private val sentences = Regex("""(?<=[。！？!?])|(?<=\.)\s+|\n+""")
    private val start = Regex("""(?:已经?|我(?:帮你|给你|会|把|已|将|为你)|提醒(?:已|设置|时间)|到时|届时|(?:I(?:['’](?:ve|ll)| have| will)?|(?:the |your )?reminder)\b)""", RegexOption.IGNORE_CASE)
    private val reminder = Regex("""提醒|闹钟|到时(?:叫|喊|通知)你|\b(?:remind(?:er)?|alarm)\b""", RegexOption.IGNORE_CASE)
    private val clock = Regex("""\d{1,2}[:：]\d\d|[零一二三四五六七八九十两\d]+点|\d{1,2}\s*[ap]m\b""", RegexOption.IGNORE_CASE)
    private val edited = Regex("""(?:已|我).{0,12}(?:往[前后]挪|挪到|改到了?|调整到|改成|改为|推迟|延后|提前|改好|修改|改了|更新为)|\b(?:rescheduled|moved|postponed|shifted)\b""", RegexOption.IGNORE_CASE)
    private val chineseDate = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

    fun ground(raw: String, steps: List<WhaleNativeAgentEngine.StepRecord>, english: Boolean): String {
        val records = steps.filter { it.ok && it.tool == "whale_reminder_set" }
            .mapNotNull { it.agenda }.associateBy { it.key }.values
        if (records.isEmpty()) return raw
        val updated = records.any { it.display.optString("change") == "updated" }
        val check = records.any { it.display.optBoolean("checkNotifications") }
        val parts = mutableListOf<String>()
        var replaced = false
        for (sentence in sentences.split(raw.substringBefore("<!--whale_next"))) {
            val line = sentence.trim()
            if (line.isEmpty()) continue
            val claim = PersonalTurn.isReminderClaim(line) ||
                (reminder.containsMatchIn(line) && clock.containsMatchIn(line)) ||
                (updated && edited.containsMatchIn(line) && clock.containsMatchIn(line))
            if (!claim || line.endsWith('？') || line.endsWith('?') || line.startsWith('>')) {
                parts.add(line)
                continue
            }
            // Keep useful text in "Battery 60%, I've set a reminder ..." too.
            val comma = line.take(160).indices.lastOrNull { i ->
                line[i] in "，,；;" && start.containsMatchIn(line.take(190).drop(i + 1).trimStart()) &&
                    (PersonalTurn.isReminderClaim(line.drop(i + 1)) || edited.containsMatchIn(line.drop(i + 1)))
            }
            if (comma != null && !reminder.containsMatchIn(line.take(comma))) {
                parts.add(line.take(comma).trim() + if (english) "." else "。")
            }
            if (replaced) continue
            replaced = true
            for (record in records) parts.add(confirmation(record, english))
        }
        if (!replaced) return raw
        if (check) parts.add(if (english) "Check notification settings to receive alerts." else "请检查通知设置，以免错过提醒。")
        return parts.joinToString("\n")
    }

    private fun confirmation(record: AgendaReceipt, english: Boolean): String {
        val row = record.display
        val stamp = row.getString("localTime")
        val clock = stamp.substringAfter('T')
        val time = when (row.getString("repeat")) {
            "daily" -> if (english) "every day at $clock" else "每天 $clock"
            "weekly" -> {
                val i = row.getInt("weekday") - 1
                if (english) "every " + listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")[i] + " at $clock"
                else "每周" + "一二三四五六日"[i] + " $clock"
            }
            else -> if (english) stamp.replace('T', ' ') else LocalDateTime.parse(stamp).format(chineseDate)
        }
        return when (row.getString("change")) {
            "updated" -> if (english) "Reminder moved to $time." else "提醒已改到 $time。"
            "unchanged" -> if (english) "A reminder already exists for $time." else "$time 已有这条提醒。"
            else -> if (english) "Reminder set for $time." else "已设好 $time 的提醒。"
        }
    }
}
