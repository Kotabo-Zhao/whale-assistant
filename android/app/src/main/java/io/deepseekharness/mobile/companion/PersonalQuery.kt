package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lexical evidence for retrieval. This class cannot select a tool or trigger an action. */
internal object PersonalQuery {
    // Avoid treating words about the request itself as evidence that two records concern the same subject.
    val filler = setOf("帮我", "给我", "麻烦", "我想", "需要", "可以", "准备", "一个", "事情", "安排", "提醒",
        "资料", "记忆", "查询", "看看", "最近", "今天", "明天", "昨天", "后天", "之前", "一下", "我的", "我们",
        "明早", "时候", "哪些", "告诉", "怎么", "什么", "整理", "一下子", "现在", "上次", "平时", "习惯", "这次",
        "help", "please", "find", "make", "tomorrow", "today", "want", "can", "about", "from", "could", "how", "need")
    private val courtesy = Regex("""(?:能不能|能否|可不可以|麻烦(?:你)?|请(?:你)?帮我|要不要|帮我|给我|帮忙|告诉我|我想知道|记住我的|我需要|是不是|有没有|什么时间|什么时候|怎么安排|请问)""")
    private val followUp = Regex("""^(?:(?:那|再|接着|继续|刚才|这个|这份|那份|这次|上面|按这个|换成|改成|基于|其中|还有|它|他们)|(?:that|this|it|these|those|what about|how about|continue|and|then)\b)""", RegexOption.IGNORE_CASE)
    private val dateWords = listOf(
        Regex("""今天|今日|今晚|今早|\btoday\b|\btonight\b""", RegexOption.IGNORE_CASE),
        Regex("""明天|明日|明早|明晚|\btomorrow\b""", RegexOption.IGNORE_CASE),
        Regex("""后天|後天|\bday after tomorrow\b""", RegexOption.IGNORE_CASE),
    )
    private val shortNoun = Regex("""(?:今天|明天|后天|明早|今晚|明晚)(?:那[一]?[个次场])?的?([\u4e00-\u9fff])(?:[，。？！、,?!\s]|$)""")
    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)

    fun terms(value: String): Set<String> = CompanionMemorySearch.terms(courtesy.replace(value.take(320), " "))
        .filterTo(linkedSetOf()) { it !in filler && it.none(Char::isWhitespace) && !it.all(Char::isDigit) }

    private val sentenceBreak = Regex("""[。！？!?\n]|\.\s""")
    fun focus(value: String): Set<String> {
        val end = sentenceBreak.find(value)?.range?.first ?: return emptySet()
        if (end < 2 || value.length - end < 8) return emptySet()
        return terms(value.take(end))
    }

    fun matched(hints: Set<String>, text: String): Set<String> {
        val lower = text.lowercase(Locale.ROOT)
        return hints.filterTo(linkedSetOf()) { lower.contains(it) }
    }

    fun day(query: String, today: LocalDate): LocalDate? {
        val offsets = dateWords.indices.filter { dateWords[it].containsMatchIn(query) }
        if (offsets == listOf(1, 2) && query.contains("day after tomorrow", true)) return today.plusDays(2)
        return offsets.singleOrNull()?.let { today.plusDays(it.toLong()) }
    }

    fun historyQuery(query: String, prior: JSONArray): String {
        if (query.length > 90 || !followUp.containsMatchIn(query)) return query
        // Only the last actual user message can resolve a reference. Exclude
        // clock prefixes, tool results, retrieved material and model speculation.
        for (i in prior.length() - 1 downTo 0) {
            val row = prior.optJSONObject(i) ?: continue
            if (row.optString("role") != "user") continue
            val raw = row.opt("content") as? String ?: break
            val previous = raw.substringAfterLast("\n\n用户消息：").trim()
            if (previous.startsWith('[') || previous.length !in 3..180) break
            return "$query $previous"
        }
        return query
    }

    data class Appointment(val title: String, val time: String, val ref: SourceRef)

    fun matches(query: String, wanted: LocalDate, rows: JSONArray, recurring: Boolean, zone: ZoneId): List<Appointment> {
        val hints = terms(query)
        val noun = shortNoun.find(query)?.groupValues?.get(1)
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            if (!usable(row)) return@mapNotNull null
            val at = row.optLong(if (recurring) "nextAt" else "at")
            val local = Instant.ofEpochMilli(at).atZone(zone)
            if (local.toLocalDate() != wanted) return@mapNotNull null
            val title = row.optString("text").trim()
            if (title.isEmpty() || (noun == null || !title.endsWith(noun)) && matched(hints, title).isEmpty()) return@mapNotNull null
            val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            Appointment(title.take(120), format.format(local), SourceRef(if (recurring) "routines" else "reminders", id, revision(row)))
        }.sortedBy { it.time }
    }

    fun usable(row: JSONObject) = row.optString("state") == "scheduled" &&
        !row.optBoolean("entrust") && !row.optBoolean("linkedItem")
    fun revision(row: JSONObject): String = CompanionKnowledgeWrite.revision(row.toString())
}
