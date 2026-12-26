package io.deepseekharness.mobile.companion

/** Local read-only shortcuts and inference defaults. All other requests reach a tool-capable model. */
internal object EverydayConversation {
    private val battery = Regex(
        """(?:(?:麻烦|请)?(?:看一下|看看|查一下|告诉我|帮我看看|帮我查一下)?(?:现在|当前|此刻)?(?:我的?|这台|本机)?(?:手机|设备|平板|掌机)?(?:的)?(?:剩余|剩下的)?电量(?:现在)?(?:还剩下?|剩下?|还有|有|是)?(?:多少|几格|百分之几)?(?:了|啊|呢|呀|吗)?|(?:what(?:'s| is) (?:my |the )?)?(?:phone )?battery(?: level| percentage)?)""",
        RegexOption.IGNORE_CASE,
    )
    private val volume = Regex(
        """(?:(?:请|帮我)?(?:看看|看一下|查一下)?(?:现在|当前)?(?:手机|设备|本机)?(?:的)?(?:媒体)?音量(?:有|是|开到|调到)?(?:多少|多大)?(?:了|啊|呢|呀|吗)?|(?:what(?:'s| is) (?:my |the )?)?(?:media )?volume(?: level)?)""",
        RegexOption.IGNORE_CASE,
    )

    /** Full utterances only. Never turn partial matches, quotes or conditions into a command. */
    fun reading(text: String): String? {
        val value = text.trim().trimEnd('？','。','！','?','!','.').trim()
        if (value.length !in 2..60 || value.any { it == '\n' || it == '\r' }) return null
        return when {
            battery.matches(value) -> "battery"
            volume.matches(value) -> "volume"
            else -> null
        }
    }

    fun effort(query: String, selected: ThinkingEffort?): ThinkingEffort {
        if (selected != null) return selected
        return if (query.any(Char::isDigit) || query.contains(Regex("多少|几[个只张斤件袋元]|计算|换算|加减|等于|[+×÷=]")))
            ThinkingEffort.LOW else ThinkingEffort.NONE
    }
}
