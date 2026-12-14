package io.deepseekharness.mobile.companion

import android.app.NotificationManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal interface EntrustStorage {
    fun read(session: String): String
    fun write(session: String, raw: String)
    fun screenshot(data: String): String
    fun enabled(): Boolean
    fun reminder(id: String): JSONObject?
    fun schedule(id: String, at: Long)
    fun remove(id: String)
}

private class PhoneEntrustStorage(private val app: Context) : EntrustStorage {
    private val prefs = app.getSharedPreferences("whale_entrust_v1", 0)
    private val reminders = CompanionReminder(app)
    override fun read(session: String) = prefs.getString(session, "[]") ?: "[]"
    override fun write(session: String, raw: String) {
        check(prefs.edit().putString(session, raw).commit())
    }
    override fun enabled(): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java)
        return manager?.areNotificationsEnabled() == true &&
            manager.getNotificationChannel("companion_reminders")?.importance != NotificationManager.IMPORTANCE_NONE
    }
    override fun reminder(id: String): JSONObject? {
        val items = reminders.list()
        return (0 until items.length()).map { items.getJSONObject(it) }.find { it.optString("id") == id }
    }
    override fun schedule(id: String, at: Long) = reminders.entrust(id, at)
    override fun remove(id: String) { reminders.remove(id) }

    override fun screenshot(data: String): String {
        require(data.startsWith("data:image/") && data.length <= 12_000_000 && data.contains(";base64,"))
        val bytes = Base64.decode(data.substringAfter(","), Base64.DEFAULT)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth > 0 && options.outHeight > 0 && options.outWidth.toLong() * options.outHeight <= 60_000_000)
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2600) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        options.inJustDecodeBounds = false
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        return try { WhaleImageText.read(bitmap) } finally { bitmap.recycle() }
    }

}

/** The model proposes a typed decision. Only this executor mutates local state. */
internal class EntrustEngine(private val storage: EntrustStorage) {
    constructor(context: Context) : this(PhoneEntrustStorage(context))
    private val rows = mutableListOf<JSONObject>()
    private val open get() = rows.filter { it.getString("state") == "open" }
    private val JSONObject.id get() = getString("id")
    private val JSONObject.code get() = id.take(8)
    private val JSONObject.title get() = getString("title")
    private val JSONObject.time get() = optLong("due")
    private fun display(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))

    private fun save(session: String) {
        val raw = JSONArray(rows).toString()
        storage.write(session, raw)
        check(storage.read(session) == raw)
    }

    private fun alarm(r: JSONObject, arm: Boolean): String {
        if (r.time == 0L) return "时间还没定，告诉我几点开始，我再安排提醒。"
        val at = r.time - 600000L
        val enabled = storage.enabled()
        val old = storage.reminder(r.id)
        if (old?.optLong("at") == at && old.optString("state") == "delivered") return "已送达提醒。"
        if (!enabled) return "通知未开启，暂时无法提醒。"
        if (old?.optLong("at") == at && old.optString("state") == "scheduled" && at > System.currentTimeMillis())
            return "已安排提前 10 分钟提醒。"
        if (!CompanionReminderPolicy.isFuture(at, System.currentTimeMillis())) return "已过提前提醒时间。"
        if (!arm) return "尚未安排提醒，可回复「恢复托付提醒」。"
        return try {
            storage.schedule(r.id, at)
            "已安排提前 10 分钟提醒。"
        } catch (_: Exception) { "提醒未设成功，准备材料已保留。" }
    }

    private fun summary(r: JSONObject, arm: Boolean = false) = buildString {
        val due = r.time
        val place = r.optString("place")
        append("**${r.title}**")
        if (due > 0) append(" · ${display(due)}")
        if (place.isNotBlank()) append(" · $place")
        val conflicts = open.filter { it.id != r.id && due > 0 && it.time == due }
        if (conflicts.isNotEmpty()) append("\n\n同一时间还有${conflicts.joinToString("、") { "「${it.title}」" }}，请确认优先级。")
        append("\n\n" + alarm(r, arm))
    }

    private fun agenda(): Pair<String,List<String>> {
        val ordered = open.sortedBy { if (it.time == 0L) Long.MAX_VALUE else it.time }
        val groups = ordered.groupBy { it.time }
        val text = buildString {
            append("还有 ${ordered.size} 件事在跟进。")
            groups.forEach { (time, items) ->
                val label = if (time > 0) display(time) else "时间待定"
                val conflict = if (time > 0 && items.size > 1) " · 时间冲突" else ""
                append("\n\n**$label$conflict**")
                items.forEach { item ->
                    append("\n- " + item.title)
                    if (item.optString("place").isNotBlank()) append(" · " + item.getString("place"))
                }
            }
            if (!storage.enabled() && ordered.any { it.time > System.currentTimeMillis() }) {
                append("\n\n通知未开启，暂时无法提醒。")
            }
        }
        return text to ordered.map { "brief|${it.code}|${it.title}" }
    }

    private fun readRows(session: String) {
        val stored = JSONArray(storage.read(session))
        rows.clear()
        for (i in 0 until stored.length()) rows.add(stored.getJSONObject(i))
    }

    fun decide(session: String, message: String, previous: String, images: List<String>,
               infer: (String) -> String): JSONObject? {
        if (images.size > 1 || message.length > 5000 || message.isBlank()) return null
        readRows(session)
        val ocr = images.singleOrNull()?.let { runCatching { storage.screenshot(it) }.getOrNull() ?: return null }.orEmpty()
        if (ocr.length > 5000) return null
        val context = JSONObject().put("now", ZonedDateTime.now().withNano(0).toString())
            .put("items", JSONArray(open.map { JSONObject().put("id", it.code).put("title",it.title)
                .put("time", if (it.time > 0) display(it.time) else "") }))
            .put("previousUserMaterial", previous.take(1600)).put("ocr",ocr).put("user",message)
        val decision = EntrustPolicy.parse(infer(context.toString()), message)
        if (decision.getString("action") == "chat") return null
        val source = listOf(if (decision.optBoolean("usePrevious")) previous.take(1600) else "", message, ocr)
            .filter { it.isNotBlank() }.joinToString("\n")
        return decision.put("source",source).put("button",false).put("user",message)
    }

    fun run(session: String, decision: JSONObject, stopped: () -> Boolean): Pair<String, List<String>> {
        fun reply(s: String, vararg chips: String) = s to chips.toList()
        val action = decision.getString("action")
        val body = decision.optString("source")
        if (!busy.compareAndSet(false, true)) return reply("正在整理上一件托付，请稍后再试。")
        try {
            readRows(session)
            if (stopped()) return reply("已停止。")
            if (action == "list") {
                if (open.isEmpty()) return reply("这段对话里没有未完成的托付。")
                return agenda()
            }
            if (action == "undo" && decision.optBoolean("button")) {
                val closed = rows.singleOrNull { it.code == decision.getString("id") && it.getString("state") != "open" }
                    ?: return reply("这件事的状态已经变化。")
                if (open.size >= 24) return reply("当前待办已满，请先处理一件。")
                closed.put("state","open")
                save(session)
                return reply("已恢复跟进。\n\n" + summary(closed, true), "brief|${closed.code}|查看材料")
            }
            var created = false
            val row = if (action == "create") {
                val source = body
                if (source.length !in 4..5000) return reply("请把通知文字或截图和「交给你了」一起发来，文字限 5000 字。")
                if (CompanionStore.sensitive(source.replace(Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}"""), "日期"))) return reply("内容可能含敏感信息，请脱敏后再托付。")
                val same = open.find { it.getString("source") == source }
                if (same != null) same else {
                    if (open.size >= 24) return reply("这段对话有 24 件待办，请先处理其中一件。")
                    val now = ZonedDateTime.now()
                    if (stopped()) return reply("已停止。")
                    val material = try {
                        EntrustPolicy.material(decision, source)
                    } catch (_: Exception) {
                        return reply(if (stopped()) "已停止。" else "没能生成可靠的准备材料，未新建托付。请检查模型和网络后重试。")
                    }
                    if (stopped()) return reply("已停止。")
                    material.put("id", UUID.randomUUID().toString()).put("source", source).put("state","open")
                        .put("due", EntrustPolicy.due(decision, source, now) ?: 0L)
                    rows.add(material)
                    save(session)
                    created = true
                    material
                }
            } else {
                val code = decision.optString("id").takeIf { it.isNotBlank() }
                val options = open.filter { code == null || it.code == code }
                if (options.isEmpty()) return reply("没找到对应的未完成托付。", "list|00000000|查看待办")
                if (options.size != 1) {
                    val next = if (action == "move") "brief" else action
                    return "你指的是哪一件？" to options.map { "$next|${it.code}|${it.title}" }
                }
                options.single()
            }
            val id = row.code
            if (stopped()) return reply("已停止。")
            when (action) {
                "done", "cancel" -> {
                    if (!decision.optBoolean("button") && decision.optString("id").isBlank()) {
                        val label = if (action == "done") "已办完" else "不再跟进"
                        return reply("确认将「${row.title}」标为$label？", "$action|$id|$label")
                    }
                    storage.remove(row.id)
                    row.put("state", action)
                    save(session)
                    val status = if (action == "done") "已办完" else "已取消"
                    return reply("「${row.title}」$status，不再跟进。还有 ${open.size} 件待办。", "undo|$id|撤销", "list|00000000|查看待办")
                }
                "move" -> {
                    val due = EntrustPolicy.due(decision, decision.optString("user"), ZonedDateTime.now())
                        ?: return reply("请给一个明确的未来时间，例如「托付改到 明天 15:30」。")
                    storage.remove(row.id)
                    row.put("due", due)
                    save(session)
                }
                "create","brief","remind" -> Unit
                else -> return reply("请查看当前托付。", "我托付了哪些事")
            }
            val text = buildString {
                if (action == "create" && !created) append("这件事已经在跟进。\n\n")
                append(summary(row, created || action == "move" || action == "remind"))
                if (action == "create" || action == "brief") {
                    append("\n\n**准备清单**\n\n" + row.getString("checklist"))
                    if (row.getString("missing").isNotBlank()) append("\n\n**待确认**\n\n" + row.getString("missing"))
                    if (action == "brief") append("\n\n**准备材料 · 草稿**\n\n" + row.getString("brief"))
                    else append("\n\n准备材料已备好。")
                    if (action == "brief") append("\n\n**原始通知**\n\n" + row.getString("source").lines().joinToString("\n") { "> $it" })
                }

            }
            val actions = mutableListOf("brief|$id|查看材料", "done|$id|已办完", "cancel|$id|不再跟进")
            if (action == "brief") actions.removeAt(0)
            if (row.time > System.currentTimeMillis() + 610000 && storage.reminder(row.id) == null && storage.enabled())
                actions.add("remind|$id|开启提醒")
            return text to actions
        } finally { busy.set(false) }
    }

    companion object { private val busy = java.util.concurrent.atomic.AtomicBoolean() }
}
