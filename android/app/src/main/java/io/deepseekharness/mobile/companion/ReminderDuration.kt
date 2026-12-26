package io.deepseekharness.mobile.companion

/** Convert one unambiguous duration. This never chooses an action, title or record. */
internal object ReminderDuration {
    private const val NUM = """(?:[0-9]{1,6}|[零一二两三四五六七八九十]{1,3})"""
    private val amount = Regex(
        """(?<![\d.零一二两三四五六七八九十])(?:($NUM)\s*个?\s*(半)?\s*(?:小时|钟头)(?:\s*($NUM)\s*分钟)?|半个?(?:小时|钟头)|($NUM)\s*(分钟|刻钟))""",
    )
    private val englishAmount = Regex(
        """(?<![A-Za-z0-9.])(?:(?:a\s+)?(half|quarter)\s+(?:of\s+)?(?:an?\s+)?hours?|(\d{1,6}|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|sixty|an?)\s*(mins?|minutes?|hours?|hrs?|days?|weeks?))(?![A-Za-z])""",
        RegexOption.IGNORE_CASE,
    )
    private val numbers = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15,
        "twenty" to 20, "thirty" to 30, "forty" to 40, "sixty" to 60)
    private val push = Regex("""(?:推迟|推後|推后|延后|延迟|顺延|(?:往|向)后(?:挪|移|推|延|调)?|调晚|挪后|晚一点|(?<!明|昨|今|早)晚)(?:了|个)?\s*$|\b(?:delay|postpone|push(?:\s+back)?|put\s+off)\b[^.,!?]{0,80}$|\bback(?:\s+by)?\s*$""", RegexOption.IGNORE_CASE)
    private val pull = Regex("""(?:提前|提早|(?:往|向)前(?:挪|移|推|调)?|调早|挪前|早一点|(?<!明|昨|今|一)早)(?:了|个)?\s*$|\b(?:bring\s+forward|move\s+up|earlier|forward)(?:\s+by)?\s*$""", RegexOption.IGNORE_CASE)
    private val moving = Regex("""\b(?:shift|move|push|postpone|delay|change|reschedule|make|bring|reminder|alarm)\b""", RegexOption.IGNORE_CASE)
    private val later = Regex("""^\s*(?:later|back)\b""", RegexOption.IGNORE_CASE)
    private val earlier = Regex("""^\s*(?:earlier|sooner|forward)\b""", RegexOption.IGNORE_CASE)
    private val negated = Regex("""(?:别|不要|不用|不必|取消)(?:再|给我|帮我|把.{0,16}?)?(?:提前|改|延|推|挪|往|向|调|提醒我|叫我|设(?:置)?提醒)|\b(?:do not|don['’]t|never)\s+(?:ever\s+)?(?:move|delay|postpone|push|change|reschedule|remind|set\s+(?:(?:an?|the)\s+)?(?:alarm|reminder|timer))\b""", RegexOption.IGNORE_CASE)
    private val before = Regex("""(?:过|等|再|倒计时|定时|计时)\s*$""")
    private val after = Regex("""^\s*(?:钟)?(?:之|以)?后""")
    private val only = Regex("""^(?:吧|就好|即可|就行)?[！。!，,. ]*$""")

    private fun number(text: String): Int? {
        text.toIntOrNull()?.let { return it }
        if (text == "两") return 2
        val digits = "零一二三四五六七八九"
        if (text.length == 1 && text[0] in digits) return digits.indexOf(text[0])
        val parts = text.split('十')
        if (parts.size != 2 || parts.any { it.length > 1 || it.isNotEmpty() && it[0] !in digits }) return null
        val tens = parts[0].firstOrNull()?.let { digits.indexOf(it) } ?: 1
        val units = parts[1].firstOrNull()?.let { digits.indexOf(it) } ?: 0
        return tens * 10 + units
    }

    private data class Span(val prefix: String, val suffix: String, val value: Int)
    private val timerStart = Regex("""\b(?:in|after|timer\s+for)\s*$""", RegexOption.IGNORE_CASE)
    private val timerEnd = Regex("""^\s*(?:from now|later)\b""", RegexOption.IGNORE_CASE)

    fun negatesChange(text: String): Boolean = negated.containsMatchIn(text) || hypothetical.containsMatchIn(text)

    private val hypothetical = Regex("""(?:如果|要是|假如|假设|能否告诉我|想知道|会是几点|会变成|会不会|变成几点|是几点[？?]?$)|\b(?:if (?:i|we|you)|what (?:time|if)|would (?:that|it) be)\b""", RegexOption.IGNORE_CASE)

    fun shift(text: String): Int? {
        val span = span(text) ?: return null
        if (negatesChange(text)) return null
        val move = moving.containsMatchIn(span.prefix)
        val laterTime = push.containsMatchIn(span.prefix) || move && later.containsMatchIn(span.suffix)
        val earlierTime = pull.containsMatchIn(span.prefix) || move && earlier.containsMatchIn(span.suffix)
        if (laterTime == earlierTime) return null
        return if (laterTime) span.value else -span.value
    }

    fun minutes(text: String): Int? {
        if (negatesChange(text)) return null
        val span = span(text) ?: return null
        if (!before.containsMatchIn(span.prefix) && !after.containsMatchIn(span.suffix) &&
            !timerStart.containsMatchIn(span.prefix) && !timerEnd.containsMatchIn(span.suffix) &&
            !(span.prefix.isEmpty() && only.matches(span.suffix))) return null
        return span.value
    }

    private fun span(text: String): Span? {
        val clean = text.trim()
        val chinese = amount.findAll(clean).take(2).toList()
        val english = englishAmount.findAll(clean).take(2).toList()
        if (chinese.size + english.size != 1) return null
        val match = (chinese + english).single()
        val prefix = clean.take(match.range.first)
        val suffix = clean.drop(match.range.last + 1)
        if (english.isNotEmpty()) {
            val (fraction, count, unit) = match.destructured
            val minutes = when (fraction.lowercase()) {
                "half" -> 30
                "quarter" -> 15
                else -> {
                    val n = count.toIntOrNull() ?: numbers[count.lowercase()] ?: return null
                    val factor = when (unit.lowercase().first()) { 'h' -> 60; 'd' -> 1440; 'w' -> 10080; else -> 1 }
                    if (n !in 1..(525600 / factor)) return null
                    n * factor
                }
            }
            return Span(prefix, suffix, minutes)
        }
        val (hours, half, extra, units, unit) = match.destructured
        val minutes = when {
            hours.isNotEmpty() -> {
                val tail = if (extra.isNotEmpty()) number(extra) ?: return null else 0
                if (tail !in 0..59 || half.isNotEmpty() && tail != 0) return null
                (number(hours) ?: return null) * 60 + (if (half.isNotEmpty()) 30 else tail)
            }
            units.isNotEmpty() -> (number(units) ?: return null) * (if (unit == "刻钟") 15 else 1)
            else -> 30
        }
        return Span(prefix, suffix, minutes).takeIf { minutes in 1..525600 }
    }
}
