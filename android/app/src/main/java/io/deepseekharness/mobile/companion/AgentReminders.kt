package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** The model supplies structured fields. The phone owns the clock, time zone and persisted schedule. */
internal data class ReminderRequest(
    val text: String,
    val at: Long,
    val time: LocalTime? = null,
    val weekday: Int = 0,
    val relative: Boolean = false,
    val ref: String = "",
) {
    val recurring get() = time != null

    companion object {
        private val keys = setOf("text", "date", "time", "delayMinutes", "repeat", "weekday", "ref")
        fun date(raw: String, today: LocalDate): LocalDate = when (raw) {
            "today" -> today
            "tomorrow" -> today.plusDays(1)
            else -> try { LocalDate.parse(raw) } catch (_: DateTimeParseException) {
                throw IllegalArgumentException("日期应为 today、tomorrow 或 YYYY-MM-DD")
            }
        }

        /** Shift a reviewed record, never the device's current time. Keep its original title and cycle. */
        fun shifted(args: JSONObject, source: JSONObject, now: Long, zone: ZoneId): ReminderRequest {
            require(args.keys().asSequence().all { it in setOf("text", "shiftMinutes", "ref") }) {
                "相对原提醒改期只需要 ref 和 shiftMinutes，不要同时指定新日期、周期或延时"
            }
            val ref = args.optString("ref").trim()
            require(ref.matches(Regex("[a-f0-9]{20}")) && ref == reference(source)) { "原提醒已变化，请重新查询" }
            require(PersonalQuery.usable(source)) { "这条提醒当前不可改期，请重新查询" }
            val delta = args.optString("shiftMinutes").toLongOrNull()
            require(delta != null && delta != 0L && delta in -525600..525600) { "请给出提前或延后的整数分钟数" }
            val text = source.getString("text")
            if (!source.has("nextAt")) {
                val original = source.getLong("at")
                val at = original + delta * 60_000L
                require(original > now && CompanionReminderPolicy.isFuture(at, now)) { "调整后的时间已过或太近，原提醒未变" }
                return ReminderRequest(text, at, ref = ref)
            }
            val weekday = source.getInt("weekday")
            val period = if (weekday == 0) 1440L else 7 * 1440L
            require(kotlin.math.abs(delta) < period) { "改期跨度超过重复周期，请提供新的重复时刻" }
            val base = source.getInt("hour") * 60 + source.getInt("minute")
            val shifted = base + delta.toInt()
            val minute = Math.floorMod(shifted, 1440)
            val time = LocalTime.of(minute / 60, minute % 60)
            val day = if (weekday == 0) 0 else Math.floorMod(weekday - 1 + Math.floorDiv(shifted, 1440), 7) + 1
            val next = CompanionRecurringPolicy.next(now, time.hour, time.minute, day, zone)
            return ReminderRequest(text, next, time, day, ref = ref)
        }

        fun reference(row: JSONObject) = CompanionMemorySuppression.digest(row.toString()).take(20)

        fun parse(args: JSONObject, now: Long, zone: ZoneId, requestedAt: Long = now): ReminderRequest {
            require(args.keys().asSequence().all { it in keys }) { "不支持这种提醒条件。只能按明确的日期和时间或分钟数提醒。" }
            val text = (args.opt("text") as? String)?.trim().orEmpty()
            require(text.length in 1..200 && text.none { it.isISOControl() }) { "请提供简短的提醒内容" }
            val ref = args.optString("ref").trim()
            if (args.has("ref")) require(ref.matches(Regex("[a-f0-9]{20}"))) { "请先查找要修改的原提醒" }
            val repeat = args.optString("repeat", "once")
            require(repeat in setOf("once", "daily", "weekly")) { "只支持单次、每天和每周提醒" }
            require((repeat == "weekly") == args.has("weekday")) { "仅每周提醒需要指定星期几" }
            if (args.has("delayMinutes")) {
                require(!args.has("time") && !args.has("date") && repeat == "once") { "相对时间不能同时指定日期、时刻或周期" }
                val minutes = args.optString("delayMinutes").toLongOrNull()
                require(minutes != null && minutes in 1..525600) { "请指定 1 到 525600 之间的整数分钟" }
                val due = requestedAt + minutes * 60_000L
                require(CompanionReminderPolicy.isFuture(due, now)) { "所说的时间已过或太近，未创建提醒，请确认新的时间" }
                return ReminderRequest(text, due, relative = true, ref = ref)
            }
            val clock = args.optString("time")
            require(clock.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) { "缺少明确的时间，请询问用户几点提醒" }
            val time = LocalTime.parse(clock)
            if (repeat != "once") {
                require(!args.has("date")) { "重复提醒按每天或星期几触发，不支持指定开始日期" }
                val weekday = if (repeat == "weekly") {
                    val day = args.optString("weekday").toIntOrNull()
                    require(day != null && day in 1..7) { "每周提醒需要星期一至星期日，对应 1 到 7" }
                    day
                } else 0
                return ReminderRequest(text, CompanionRecurringPolicy.next(now, time.hour, time.minute, weekday, zone), time, weekday, ref = ref)
            }
            val today = Instant.ofEpochMilli(requestedAt).atZone(zone).toLocalDate()
            val local = date(args.optString("date"), today).atTime(time)
            val offsets = zone.rules.getValidOffsets(local)
            require(offsets.size == 1) { "当地时钟在该时间跳转，请另选明确的时刻" }
            val at = local.toInstant(offsets.single()).toEpochMilli()
            require(CompanionReminderPolicy.isFuture(at, now)) { "这个时间已过或太近，请核对新的提醒时间" }
            return ReminderRequest(text, at, ref = ref)
        }
    }
}

internal class AgentReminders(context: Context) {
    private val app = context.applicationContext
    private val zone = ZoneId.systemDefault()
    private val once = CompanionReminder(app)
    private val routines = CompanionRecurringReminder(app)
    private val iso = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm", java.util.Locale.ROOT)
    private fun local(at: Long) = Instant.ofEpochMilli(at).atZone(zone)
    private fun health() = CompanionReminderHealth.read(app).name

    // Use only standalone reminders. Task sources and entrust records have their own access rules.
    private fun records(recurring: Boolean): List<JSONObject> {
        val rows = if (recurring) routines.list() else once.list()
        return (0 until rows.length()).map { rows.getJSONObject(it) }.filter {
            it.optString("state") == "scheduled" && !it.optBoolean("entrust") && !it.optBoolean("linkedItem")
        }
    }

    private fun due(row: JSONObject) = row.getLong(if (row.has("nextAt")) "nextAt" else "at")

    private fun summary(row: JSONObject, occurrence: Long = due(row)): JSONObject {
        val weekday = row.optInt("weekday")
        return JSONObject().put("ref", ReminderRequest.reference(row)).put("text", row.getString("text"))
            .put("localTime", iso.format(local(occurrence)))
            .put("repeat", if (!row.has("nextAt")) "once" else if (weekday == 0) "daily" else "weekly")
            .apply { if (weekday != 0) put("weekday", weekday) }
    }

    fun isSeries(ref: String) = ref.isNotBlank() && records(true).any { ReminderRequest.reference(it) == ref }

    fun list(args: JSONObject): JSONObject {
        require(args.keys().asSequence().all { it == "query" || it == "date" || it == "offset" }) { "只能按日期、关键词和分页位置查询提醒" }
        val clock = local(System.currentTimeMillis())
        val query = args.optString("query").trim()
        val day = args.optString("date").takeIf { it.isNotBlank() }?.let { ReminderRequest.date(it, clock.toLocalDate()) }
        val offset = args.optString("offset", "0").toIntOrNull()
        require(offset != null && offset >= 0 && query.length <= 200)
        val entries = (records(false) + records(true)).mapNotNull { row ->
            if (!row.getString("text").contains(query, ignoreCase = true)) return@mapNotNull null
            val next = due(row)
            val at = if (day == null || local(next).toLocalDate() == day) next else {
                if (!row.has("nextAt") || day < local(next).toLocalDate()) return@mapNotNull null
                val weekday = row.getInt("weekday")
                if (weekday != 0 && weekday != day.dayOfWeek.value) return@mapNotNull null
                day.atTime(row.getInt("hour"), row.getInt("minute")).atZone(zone).toInstant().toEpochMilli()
            }
            at to summary(row, at)
        }.sortedBy { it.first }
        val items = JSONArray()
        entries.drop(offset).take(20).forEach { items.put(it.second) }
        return JSONObject().put("now", iso.format(clock)).put("zone", zone.id)
            .put("notificationStatus", health()).put("items", items)
            .put("nextOffset", if (entries.size - offset > 20) offset + 20 else JSONObject.NULL)
    }

    fun set(args: JSONObject, requestedAt: Long? = null): JSONObject = synchronized(lock) {
        val now = System.currentTimeMillis()
        val shift = args.has("shiftMinutes")
        val planned = if (shift) null else ReminderRequest.parse(args, now, zone, requestedAt ?: now)
        val pool = if (planned != null) records(planned.recurring) else records(false) + records(true)
        val key = args.optString("ref").trim()
        val existing = if (!shift && key.isEmpty()) null else requireNotNull(pool.singleOrNull { ReminderRequest.reference(it) == key }) {
            "原提醒已改变或周期类型不匹配，请重新查询，勿另建一条"
        }
        val request = planned ?: ReminderRequest.shifted(args, requireNotNull(existing), now, zone)
        val same = pool.firstOrNull { row ->
            if (request.recurring != row.has("nextAt")) return@firstOrNull false
            row.getString("text") == request.text && if (request.time == null) {
                kotlin.math.abs(due(row) - request.at) <= if (request.relative) 30_000L else 0L
            } else row.getInt("hour") == request.time.hour && row.getInt("minute") == request.time.minute &&
                row.getInt("weekday") == request.weekday
        }
        require(same == null || existing == null || same === existing) { "已有相同提醒，未覆盖原提醒" }
        val time = request.time
        val id = when {
            same != null -> same.getString("id")
            existing != null -> {
                val id = existing.getString("id")
                if (time == null) once.editReviewed(id, existing.toString(), request.text, request.at)
                else check(routines.edit(id, existing.toString(), request.text, time.hour, time.minute, request.weekday)) {
                    "提醒已变化，请重新查询"
                }
                id
            }
            time != null -> routines.add(request.text, time.hour, time.minute, request.weekday).getString("id")
            else -> once.add(request.text, request.at).getString("id")
        }
        val written = records(request.recurring).singleOrNull { it.getString("id") == id }
        check(written != null && written.getString("text") == request.text &&
            due(written) == (same?.let(::due) ?: request.at)) { "请重新查询核对提醒，勿重复添加" }
        summary(written).put("id", id).put("kind", if (request.recurring) "routines" else "reminders")
            .put("change", if (same != null) "unchanged" else if (existing == null) "created" else "updated")
            .put("notificationStatus", health()).put("zone", zone.id)
    }

    private companion object { val lock = Any() }
}
