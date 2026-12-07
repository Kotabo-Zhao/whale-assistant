package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** 重复请求的本机记录。只保存指纹和次数，不保存原文。 */
internal object OfferRoutineStore {
    private const val PREFS = "whale_offer_routine_v1"
    private const val KEY = "signals"
    private const val KEY_PENDING = "pending"

    fun consume(context: Context, message: String, nowMs: Long = System.currentTimeMillis()): WhaleNativeAgentEngine.ChatResult? {
        val text = message.trim()
        val pending = readPending(context) ?: return null
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMs }
        return when (text) {
            OfferRoutinePolicy.ACCEPT -> {
                val hour = pending.hours.lastOrNull() ?: 8
                val delay = OfferRoutinePolicy.minutesUntilHour(
                    calendar.get(Calendar.HOUR_OF_DAY),
                    calendar.get(Calendar.MINUTE),
                    hour,
                )
                val created = runCatching {
                    WhaleScheduledTaskManager.create(
                        context,
                        title = "例行：${pending.fingerprint.substringBefore('|')}",
                        task = "这是主人确认过的例行，只做这一件事：${pending.fingerprint}。不要扩大范围，也不要额外发消息给别人。",
                        delayMinutes = delay,
                        cadence = "daily",
                    )
                }.getOrNull()
                val taskId = created?.optString("id").orEmpty()
                val next = pending.copy(acceptedTaskId = taskId, acceptedAt = nowMs, offeredAt = pending.offeredAt ?: nowMs)
                writePending(context, null)
                upsert(context, next)
                ActivityLogStore.append(
                    context,
                    ActivityLogPolicy.Entry(
                        id = "offer-accept-$nowMs",
                        at = nowMs,
                        actor = "routine",
                        what = "按你的确认加了一条例行：${pending.fingerprint}",
                        undoToken = taskId,
                        undoKind = "routine",
                    ),
                )
                local("好，我按每天 $hour 点左右做这件事。想取消就说「${OfferRoutinePolicy.UNDO}」。")
            }
            OfferRoutinePolicy.DECLINE -> {
                upsert(context, OfferRoutinePolicy.decline(pending))
                writePending(context, null)
                local("好，这类我不再提议。")
            }
            OfferRoutinePolicy.UNDO -> {
                val latest = readAll(context).maxByOrNull { it.acceptedAt }
                if (latest == null || latest.acceptedTaskId.isEmpty() || nowMs - latest.acceptedAt > MemoryTrashPolicy.TTL_MS) {
                    local("没有刚设好、还能取消的例行。")
                } else {
                    WhaleScheduledTaskManager.cancel(context, latest.acceptedTaskId)
                    upsert(context, latest.copy(acceptedTaskId = "", declined = true))
                    local("已取消这条例行。")
                }
            }
            else -> null
        }
    }

    fun observe(context: Context, message: String, result: WhaleNativeAgentEngine.ChatResult, nowMs: Long = System.currentTimeMillis()): WhaleNativeAgentEngine.ChatResult {
        if (result.cancelled || result.mode == "routine_offer") return result
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMs }
        val current = readAll(context).firstOrNull { it.fingerprint == OfferRoutinePolicy.fingerprint(message) }
        val next = OfferRoutinePolicy.observe(current, message, calendar.get(Calendar.HOUR_OF_DAY), nowMs) ?: return result
        if (!OfferRoutinePolicy.shouldOffer(next)) {
            upsert(context, next)
            return result
        }
        val offered = OfferRoutinePolicy.markOffered(next, nowMs)
        upsert(context, offered)
        writePending(context, offered)
        return result.copy(
            reply = result.reply.trimEnd() + "\n\n" + OfferRoutinePolicy.offerLine(offered),
            suggestions = listOf(OfferRoutinePolicy.ACCEPT, OfferRoutinePolicy.DECLINE),
            mode = "routine_offer_attached",
        )
    }

    private fun local(reply: String) = WhaleNativeAgentEngine.ChatResult(
        reply = reply,
        steps = emptyList(),
        model = "local",
        elapsedMs = 0L,
        mode = "routine_offer",
    )

    private fun readAll(context: Context): List<OfferRoutinePolicy.Signal> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<OfferRoutinePolicy.Signal>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fp = o.optString("fingerprint")
            if (fp.isBlank()) continue
            val hours = ArrayList<Int>()
            val hourArr = o.optJSONArray("hours")
            if (hourArr != null) for (h in 0 until hourArr.length()) hours += hourArr.optInt(h)
            out += OfferRoutinePolicy.Signal(
                fingerprint = fp,
                count = o.optInt("count"),
                hours = hours,
                offeredAt = o.optLong("offeredAt").takeIf { o.has("offeredAt") && !o.isNull("offeredAt") && o.optLong("offeredAt") > 0L },
                declined = o.optBoolean("declined"),
                acceptedTaskId = o.optString("acceptedTaskId"),
                acceptedAt = o.optLong("acceptedAt"),
            )
        }
        return out
    }

    private fun upsert(context: Context, signal: OfferRoutinePolicy.Signal) {
        val next = readAll(context).filterNot { it.fingerprint == signal.fingerprint } + signal
        val arr = JSONArray()
        next.takeLast(24).forEach { item ->
            val hours = JSONArray()
            item.hours.forEach { hours.put(it) }
            arr.put(
                JSONObject()
                    .put("fingerprint", item.fingerprint)
                    .put("count", item.count)
                    .put("hours", hours)
                    .put("offeredAt", item.offeredAt ?: JSONObject.NULL)
                    .put("declined", item.declined)
                    .put("acceptedTaskId", item.acceptedTaskId)
                    .put("acceptedAt", item.acceptedAt),
            )
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    private fun readPending(context: Context): OfferRoutinePolicy.Signal? {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING, null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val fp = o.optString("fingerprint")
        if (fp.isBlank()) return null
        val hours = ArrayList<Int>()
        val hourArr = o.optJSONArray("hours")
        if (hourArr != null) for (h in 0 until hourArr.length()) hours += hourArr.optInt(h)
        return OfferRoutinePolicy.Signal(fp, o.optInt("count"), hours, o.optLong("offeredAt").takeIf { it > 0L }, o.optBoolean("declined"))
    }

    private fun writePending(context: Context, signal: OfferRoutinePolicy.Signal?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (signal == null) {
            prefs.edit().remove(KEY_PENDING).apply()
            return
        }
        val hours = JSONArray()
        signal.hours.forEach { hours.put(it) }
        prefs.edit().putString(
            KEY_PENDING,
            JSONObject()
                .put("fingerprint", signal.fingerprint)
                .put("count", signal.count)
                .put("hours", hours)
                .put("offeredAt", signal.offeredAt ?: 0L)
                .put("declined", signal.declined)
                .toString(),
        ).apply()
    }
}
