package io.deepseekharness.mobile.companion

/** Convert one unambiguous duration. This never chooses an action, title or record. */
internal object ReminderDuration {
    private const val NUM = """(?:[0-9]{1,6}|[零一二两三四五六七八九十]{1,3})"""
    private val amount = Regex(
        """(?<![\d.零一二两三四五六七八九十])(?:($NUM)\s*个?\s*(半)?\s*(?:小时|钟头)(?:\s*($NUM)\s*分钟)?|半个?(?:小时|钟头)|($NUM)\s*(分钟|刻钟))""",
    )
    private val before = Regex("""(?:过|等|延后|往后|推迟|延|提前|再|晚|早|倒计时|定时|计时)\s*$""")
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

    fun minutes(text: String): Int? {
        val clean = text.trim()
        val match = amount.findAll(clean).take(2).toList().singleOrNull() ?: return null
        val prefix = clean.take(match.range.first)
        val suffix = clean.drop(match.range.last + 1)
        if (!before.containsMatchIn(prefix) && !after.containsMatchIn(suffix) &&
            !(prefix.isEmpty() && only.matches(suffix))) return null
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
        return minutes.takeIf { it in 1..525600 }
    }
}
