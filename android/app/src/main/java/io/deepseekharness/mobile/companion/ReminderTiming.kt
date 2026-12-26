package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

/**
 * The model chooses the action and converts the time. Never use a time from the system
 * clock, a retrieved document, or a tool result as evidence that the user specified one.
 */
internal class ReminderTiming(initial: String, prior: JSONArray) {
    private val latest = mutableListOf(initial)
    private val reply = prior.optJSONObject(prior.length() - 1)?.takeIf {
        it.optString("role") == "assistant" && !it.has("tool_calls")
    }?.optString("content").orEmpty().substringBefore("<!--whale_next").trim()

    fun add(notes: List<String>) { latest.addAll(notes) }

    fun prepare(raw: String): String? {
        val args = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val source = latest.last().trim()
        // A short model can paraphrase a duration or supply only today's date.
        // Ground the result in a single definite user interval. Never convert a
        // recurring schedule, an edit, or an event time into a new timer.
        if (!args.has("ref") && !args.has("shiftMinutes") && args.optString("repeat", "once") == "once" &&
            !args.has("weekday") && !clock.containsMatchIn(source) && !otherAnchor.containsMatchIn(source) && !eventAnchor.containsMatchIn(source)) {
            ReminderDuration.minutes(source)?.let { minutes ->
                args.remove("date")
                args.remove("time")
                args.remove("timeQuote")
                return args.put("delayMinutes", minutes).toString()
            }
        }
        if (!supports(raw)) return null
        args.remove("timeQuote")
        return args.toString()
    }

    fun supports(raw: String): Boolean {
        val args = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val source = latest.last().trim()
        // An explicit answer can adopt the time in the immediately preceding question.
        val proposed = if (confirm.matches(source) && reply.length <= 240 && reply.endsWithQuestion()) reply else ""
        val quote = args.optString("timeQuote").trim()
        val evidence = when {
            quote.isBlank() -> source
            source.contains(quote) || proposed.contains(quote) -> quote
            else -> return false
        }
        val proof = if (quote.isEmpty() && proposed.isNotBlank()) proposed else evidence
        val duration = args.has("delayMinutes") || args.has("shiftMinutes")
        if (!duration) return clock.containsMatchIn(proof)
        if (eventAnchor.containsMatchIn(source)) return false
        if (interval.containsMatchIn(proof)) {
            return english.containsMatchIn(proof) || ReminderDuration.minutes(if (proposed.isBlank()) source else proposed) != null
        }
        return false
    }

    private fun String.endsWithQuestion() = endsWith('？') || endsWith('?')

    private companion object {
        val eventAnchor = Regex("""(?:下班|结束|到家|放学|到达|开会|起床|出发|登机)(?:后|前|之|过|再|的|\s|[零〇一两二三四五六七八九十0-9半])|(?:when|after) I (?:arrive|finish|get|leave)""", RegexOption.IGNORE_CASE)
        val english = Regex("""[a-z]+""", RegexOption.IGNORE_CASE)
        val otherAnchor = Regex("""明早|明晚|明天|后天|每天|每周|下周|提前|推迟|延后|倒推|到达|结束后|下班后|到家后|如果|(?:出发|开始|到家|下班|起床|结束|开会)前""")
        const val NUMBER = """(?:[0-9０-９]+|[零〇一两二三四五六七八九十百千半]+)"""
        val interval = Regex(
            """$NUMBER\s*(?:个?半?(?:小时|钟头)|分(?:钟)?(?:后|以后|之后|以内|前)|分钟|刻钟|天后|周后)|\b(?:\d+|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|sixty|half|quarter|an?)\s*(?:of )?(?:an? )?(?:mins?|minutes?|hours?|hrs?|days?|weeks?)\b""",
            RegexOption.IGNORE_CASE,
        )
        val clock = Regex(
            """$NUMBER\s*(?:[:：]\s*[0-9０-９]{2}|点(?!儿|心|赞|击|开)|时(?!间|候|长))|正午|午夜|零点|\b(?:noon|midnight|\d{1,2}\s*(?:a\.?m|p\.?m)|at (?:\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve))\b""",
            RegexOption.IGNORE_CASE,
        )
        val confirm = Regex("""(?:好(?:的|呀|啊)?|可以|对(?:的)?|是的|就这样|没错|行|确定|确认|嗯+|ok(?:ay)?|yes(?: please)?|sure|please do)[！!，,。. ]*""", RegexOption.IGNORE_CASE)
    }
}
