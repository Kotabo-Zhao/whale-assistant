package io.deepseekharness.mobile.companion

import android.content.Context
import android.content.ContentValues
import android.provider.MediaStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

internal object EntrustTimeline {
    fun overlap(a: JSONObject, b: JSONObject): Boolean {
        fun end(r: JSONObject) = r.optLong("due") + maxOf(1L, r.optInt("minutes") * 60000L)
        return a.optLong("due") > 0 && b.optLong("due") > 0 &&
            a.optLong("due") < end(b) && b.optLong("due") < end(a)
    }

    // Suggest a same-day opening only when a complete interval is known.
    fun nextOpening(row: JSONObject, open: List<JSONObject>, now: Long): Long? {
        val start = row.optLong("due")
        val duration = row.optInt("minutes") * 60000L
        if (start <= now || duration <= 0) return null
        val zone = ZoneId.systemDefault()
        val end = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        var candidate = start
        for (other in open.sortedBy { it.optLong("due") }) {
            if (other === row || other.optLong("due") <= 0) continue
            val at = other.optLong("due")
            val until = at + other.optInt("minutes") * 60000L
            if (at >= candidate + duration) break
            if (at >= candidate && until <= at) return null
            if (until > candidate) candidate = until
        }
        return candidate.takeIf { it > start && it + duration <= end }
    }

    fun reviewLead(input: JSONObject, source: String): Int? {
        val quote = input.optString("reviewQuote")
        return input.optInt("reviewLeadMinutes").takeIf { it in 1..43200 && quote.isNotBlank() && source.contains(quote) }
    }

    fun reviewAt(row: JSONObject): Long {
        val lead = row.optInt("reviewLead")
        return if (lead > 0 && row.optLong("due") > 0) row.optLong("due") - lead * 60000L else 0L
    }

    fun duration(d: JSONObject, source: String): Int? {
        val quote = d.optString("durationQuote")
        return d.optInt("durationMinutes").takeIf { it in 1..1440 && quote.isNotBlank() && source.contains(quote) }
    }

    // Evaluate a bounded sum of products. The model can select operands, never run code.
    fun calculation(d: JSONObject, source: String): String {
        val q = d.optJSONObject("calculation") ?: return ""
        fun operand(term: JSONObject): BigDecimal {
            val raw = term.getString("value")
            require(raw.matches(Regex("""[0-9]{1,9}(\.[0-9]{1,4})?""")))
            val quote = term.getString("quote")
            val number = Regex("""(?<![\d.,])${Regex.escape(raw)}(?![\d.,])""")
            require(quote.length in 1..100 && number.findAll(source).any { match ->
                number.findAll(quote).any { token ->
                    val start = match.range.first - token.range.first
                    start >= 0 && source.startsWith(quote,start)
                }
            })
            return raw.toBigDecimal()
        }
        val terms = q.getJSONArray("terms")
        require(terms.length() in 1..20)
        val unit = q.optString("unit")
        require(unit.length <= 8 && source.contains(unit))
        var total = BigDecimal.ZERO
        val expression = (0 until terms.length()).joinToString(" + ") { i ->
            val factors = terms.getJSONArray(i)
            require(factors.length() in 1..4)
            val values = (0 until factors.length()).map { operand(factors.getJSONObject(it)) }
            total += values.fold(BigDecimal.ONE, BigDecimal::multiply)
            values.joinToString(" × ") { it.toPlainString() }
        }
        val result = "$expression = ${total.toPlainString()} $unit"
        val cap = q.optJSONObject("limit") ?: return result
        val delta = operand(cap) - total
        val label = if (delta.signum() < 0) "超出上限" else "剩余"
        return "$result，$label ${delta.abs().toPlainString()} $unit"
    }

    fun deleteSession(context: Context, session: String) = synchronized(EntrustEngine.busy) {
        val prefs = context.getSharedPreferences("whale_entrust_v1",0)
        val rows = JSONArray(prefs.getString(session,"[]"))
        val alarms = CompanionReminder(context)
        for (i in 0 until rows.length()) {
            val id = rows.getJSONObject(i).getString("id")
            EntrustWork.clear(context,id)
            alarms.remove(id)
        }
        check(prefs.edit().remove(session).commit())
        EntrustExperience.forget(context,(0 until rows.length()).map { rows.getJSONObject(it).getString("id") })
        EntrustLinks.invalidate(context,"task",(0 until rows.length()).map { rows.getJSONObject(it).getString("id") })
    }

    fun export(context: Context, request: JSONObject): JSONObject {
        require(android.os.Build.VERSION.SDK_INT >= 29)
        val items = desk(context,JSONArray().put(request.getString("session"))).getJSONArray("items")
        val row = (0 until items.length()).map { items.getJSONObject(it) }.single { it.getString("id") == request.getString("id") }
        require((row.optJSONArray("updates")?.length() ?: 0) == request.getInt("version"))
        val date = if (row.optLong("due") > 0) Instant.ofEpochMilli(row.getLong("due"))
            .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else ""
        val link = row.optJSONObject("link")
        val view = EntrustReplan.project(row,link)
        if (request.has("linkToken")) require(request.getString("linkToken") == link?.optString("token") && view !== row)
        val body = listOf(row.getString("title"), date, row.optString("place"), view.optString("total"),
            view.optString("checklist"), view.optString("missing").takeIf { it.isNotBlank() }?.let { "待确认 · $it" }.orEmpty(),
            row.optJSONObject("execution")?.optString("savedDraft").orEmpty(),
            if (view !== row) listOf(view.getString("brief"),link!!.optString("fresh")).filter(String::isNotBlank).joinToString("\n\n")
            else row.optJSONObject("execution")?.optString("result")?.takeIf { it.isNotBlank() } ?: row.optJSONObject("work")?.optString("text")?.takeIf { it.isNotBlank() } ?: row.optString("finalDraft",row.getString("brief"))).filter { it.isNotBlank() }.joinToString("\n\n")
        return exportText(context,body)
    }

    fun exportText(context: Context, body: String): JSONObject {
        if (android.os.Build.VERSION.SDK_INT < 29) error("系统版本不支持直接导出到下载目录")
        require(body.isNotBlank())
        val resolver = context.contentResolver
        val name = "Whale-${java.util.UUID.randomUUID().toString().take(8)}.txt"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,"text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/WhaleAssistant")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(body.toByteArray()) }
            check(requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { it.readText() } == body)
            check(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) }, null,null) == 1)
            return JSONObject().put("fileName",name)
        } catch (error: Exception) {
            resolver.delete(uri,null,null)
            throw error
        }
    }

    fun desk(context: Context, sessions: JSONArray): JSONObject {
        val prefs = context.getSharedPreferences("whale_entrust_v1",0)
        val items = mutableListOf<JSONObject>()
        for (session in (0 until sessions.length()).map { sessions.getString(it) }.distinct()) {
            val rows = JSONArray(prefs.getString(session,"[]"))
            for (i in 0 until rows.length()) items.add(rows.getJSONObject(i).put("session",session))
        }
        items.forEach { row ->
            EntrustWork.attachProgress(context,row)
            val run = row.optJSONObject("execution")
            if (run != null && (run.optString("state") == "running" || run.has("retryAfter")) && !EntrustExecution.running(row.getString("id"))) {
                val recovery = EntrustRecovery.resumeToken(row,System.currentTimeMillis())
                run.put("state","paused").put("recover",recovery)
            }
        }
        runCatching { EntrustLinks.attach(context,items) }
        val open = items.filter { it.optString("state") == "open" }
        val now = System.currentTimeMillis()
        EntrustQueue.order(items,now,EntrustWork.conditions(context)).forEachIndexed { rank,turn ->
            turn.row.put("rank",rank)
            if (turn.row.optJSONObject("work")?.optString("state") == "pending") turn.row.put("waitingFor",turn.wait)
        }
        open.forEach { r ->
            val conflict = open.any { it !== r && overlap(it,r) }
            r.put("conflict",conflict)
            if (conflict) nextOpening(r,open,now)?.let { r.put("opening",it) }
        }
        return JSONObject().put("items",JSONArray(items)).put("checking",EntrustLinks.checking(context))
    }
}
