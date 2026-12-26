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

    fun shiftMinutes(): Int? = ReminderDuration.shift(latest.last())

    /** Only retry a *user requested* timer. Text in notes or tool output never triggers a retry. */
    fun requestedDelay(): Int? {
        val source = latest.last().trim()
        if (!timerRequest.containsMatchIn(source) || otherAnchor.containsMatchIn(source) ||
            eventAnchor.containsMatchIn(source) || clock.containsMatchIn(source) || indirect.containsMatchIn(source) ||
            shiftMinutes() != null) return null
        return ReminderDuration.minutes(source)
    }

    fun onlyOccurrence() = occurrence.containsMatchIn(latest.last())

    fun prepare(raw: String): String? {
        val args = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val source = latest.last().trim()
        if (ReminderDuration.negatesChange(source)) return null
        if (onlyOccurrence() && (args.optString("repeat", "once") != "once" ||
                args.optString("ref").isBlank() && editing.containsMatchIn(source))) return null
        val delta = shiftMinutes()
        if (delta != null) {
            val ref = args.optString("ref").trim()
            if (ref.isEmpty()) return null
            // An edit is a delta on the reviewed record. Discard any model-computed time or paraphrased title.
            return JSONObject().put("ref", ref).put("shiftMinutes", delta).toString()
        }
        if (args.has("shiftMinutes")) return null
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
        if (ReminderDuration.negatesChange(source)) return false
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
        if (args.has("shiftMinutes")) return args.optString("ref").isNotBlank() && shiftMinutes() != null
        if (shiftMinutes() != null) return false
        if (!duration) return clock.containsMatchIn(proof)
        if (eventAnchor.containsMatchIn(source)) return false
        if (interval.containsMatchIn(proof)) {
            return ReminderDuration.minutes(if (proposed.isBlank()) source else proposed) != null
        }
        return false
    }

    private fun String.endsWithQuestion() = endsWith('？') || endsWith('?')

    private companion object {
        val timerRequest = Regex("""(?:提醒我|叫我|喊我|通知我|定个?闹钟|设(?:个|置)?提醒)|\b(?:remind me|alert me|set (?:a |an )?(?:timer|reminder|alarm))\b""", RegexOption.IGNORE_CASE)
        val indirect = Regex("""(?:写(?:个|一|下)|翻译|举例|假如|假设|能否|谁能|怎么样|可以.{0,30}吗|告诉我怎么|别|不用|不需要|不要|无需|「|“|")|\b(?:translate|suppose|if|example|write|how (?:can|do|to))\b""", RegexOption.IGNORE_CASE)
        val editing = Regex("""改|挪|调到|推迟|提前|推后|延后|\b(?:shift|move|postpone|delay|change|reschedule)\b""", RegexOption.IGNORE_CASE)
        val occurrence = Regex("""(?:(?:只|仅)(?:把|将|调整|改动?|修改|挪动?|推迟|提前)?(?:今天|明天|今晚|明早|这(?:一)?次|本次|下一?次|当次|这周|本周)|这(?:一)?次(?:的|先|临时)?(?:把|改|挪|提前|推迟|延后)|其他(?:的)?(?:时间|日期|天)?(?:不变|照旧)|以后(?:还是|照旧))|\b(?:only|just|for)\s+(?:today|tomorrow|tonight|this (?:one|time|occurrence|week)|the next occurrence)\b|\b(?:today|tomorrow|tonight|this (?:time|one|week)) only\b""", RegexOption.IGNORE_CASE)
        val eventAnchor = Regex("""(?:下班|结束|到家|放学|到达|开会|起床|出发|登机)(?:后|前|之|过|再|的|\s|[零〇一两二三四五六七八九十0-9半])|(?:when|after) I (?:arrive|finish|get|leave)""", RegexOption.IGNORE_CASE)
        val otherAnchor = Regex("""明早|明晚|明天|后天|每天|每周|下周|提前|推迟|延后|往后|往前|顺延|倒推|到达|结束后|下班后|到家后|如果|(?:出发|开始|到家|下班|起床|结束|开会)前""")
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
