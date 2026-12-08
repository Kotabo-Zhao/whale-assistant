package io.deepseekharness.mobile.companion

/**
 * 气泡和主对话共用的顺序：已发送的行保持原顺序，仍在输出的助手行放到这些行之后。
 * 这样用户在本轮未完成时插话，后到的助手回复不会画在那条消息上面。
 */
internal object ChatTranscriptOrder {
    data class Item(
        val id: String,
        val role: String,
        val open: Boolean = false,
    )

    fun order(items: List<Item>): List<Item> =
        pinOpenAssistantsLast(items) { it.role == "assistant" && it.open }

    fun <T> pinOpenAssistantsLast(items: List<T>, isOpenAssistant: (T) -> Boolean): List<T> {
        val settled = ArrayList<T>(items.size)
        val open = ArrayList<T>()
        for (item in items) {
            if (isOpenAssistant(item)) open.add(item) else settled.add(item)
        }
        if (open.isEmpty()) return settled
        settled.addAll(open)
        return settled
    }
}
