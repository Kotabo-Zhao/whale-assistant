package io.deepseekharness.mobile.companion

/** 断网时先把要交给模型的请求排进本地队列，联网后只自动跑一次并提醒一次。 */
internal object OfflineQueuePolicy {
    const val CAP = 8

    data class Item(val id: String, val text: String, val enqueuedAt: Long)

    fun shouldQueue(online: Boolean, message: String): Boolean = !online && message.isNotBlank()

    fun enqueue(items: List<Item>, text: String, nowMs: Long, id: String): List<Item> {
        val clean = text.trim()
        if (clean.isEmpty()) return items
        val withoutDup = items.filterNot { it.text == clean }
        return (withoutDup + Item(id, clean, nowMs)).takeLast(CAP)
    }

    fun poll(items: List<Item>): Pair<Item?, List<Item>> {
        if (items.isEmpty()) return null to items
        return items.first() to items.drop(1)
    }
}
