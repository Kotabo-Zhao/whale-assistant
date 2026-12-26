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
    fun clearWork(id: String) = Unit
    fun sessions(): Set<String> = emptySet()
    fun export(session: String, row: JSONObject): String? = null
    fun prepare(session: String, row: JSONObject) = false
    fun scheduling(block: () -> Unit) = block()
    fun reviewed(row: JSONObject): String? = null
    fun resolveApp(label: String): String? = null
    fun available(row: JSONObject) = true
    fun linked(row: JSONObject): JSONObject? = null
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
        val before = read(session)
        check(prefs.edit().putString(session, raw).commit())
        runCatching { EntrustLinks.taskChanges(app,before,raw) }
        runCatching { EntrustWork.wake(app) }
    }
    override fun clearWork(id: String) = EntrustWork.clear(app,id)
    override fun sessions() = prefs.all.keys
    override fun export(session: String, row: JSONObject) = runCatching {
        EntrustTimeline.export(app,JSONObject().put("session",session).put("id",row.getString("id"))
            .put("version",row.optJSONArray("updates")?.length() ?: 0)).getString("fileName")
    }.getOrNull()
    override fun scheduling(block: () -> Unit) = synchronized(EntrustWork,block)
    override fun prepare(session: String, row: JSONObject) = runCatching {
        EntrustWork.schedule(app,session,row.getString("id"),row.optJSONArray("updates")?.length() ?: 0)
            .getString("state") == "pending"
    }.getOrDefault(false)
    override fun linked(row: JSONObject): JSONObject? = runCatching {
        val copy = JSONObject(row.toString())
        EntrustLinks.attach(app,listOf(copy))
        copy.optJSONObject("link")
    }.getOrNull()
    override fun resolveApp(label: String) = EntrustDispatch.resolve(app,label)
    override fun available(row: JSONObject) = EntrustWork.available(app,row)
    override fun reviewed(row: JSONObject): String? {
        val copy = JSONObject(row.toString())
        EntrustWork.attach(app,copy)
        return copy.optJSONObject("work")?.optString("text")?.takeIf { it.isNotBlank() }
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
    private var others = emptyList<JSONObject>()
    private val owners = mutableMapOf<String,String>()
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
        if (r.optInt("minutes") > 0) append(" · ${r.optInt("minutes")} 分钟")
        if (r.optString("total").isNotEmpty()) append("\n\n" + r.getString("total"))
        if (others.any { EntrustTimeline.overlap(it,r) }) append("\n\n与其他对话的托付时间冲突。")
        val conflicts = open.filter { it.id != r.id && EntrustTimeline.overlap(it,r) }
        if (conflicts.isNotEmpty()) append("\n\n同一时间还有${conflicts.joinToString("、") { "「${it.title}」" }}，请确认优先级。")
        if (conflicts.isNotEmpty() || others.any { EntrustTimeline.overlap(it,r) }) {
            EntrustTimeline.nextOpening(r,open + others,System.currentTimeMillis())?.let {
                append("\n\n按已有托付，${display(it)} 可以排下这件事，尚未改期。")
            }
        }
        if (!r.has("research") || due > 0) append("\n\n" + alarm(r, arm))
    }

    private fun agenda(): Pair<String,List<String>> {
        val ordered = open.sortedBy { if (it.time == 0L) Long.MAX_VALUE else it.time }
        val groups = ordered.groupBy { it.time }
        val text = buildString {
            append("还有 ${ordered.size} 件事在跟进。")
            groups.forEach { (time, items) ->
                val label = if (time > 0) display(time) else "时间待定"
                val conflict = if (items.any { a -> (open + others).any { b -> a !== b && EntrustTimeline.overlap(a,b) } }) " · 时间冲突" else ""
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

    /** Check just this session before skipping planning. Corrupt state needs the full handler. */
    fun hasOpen(session: String): Boolean = runCatching {
        val stored = JSONArray(storage.read(session))
        (0 until stored.length()).any { stored.getJSONObject(it).optString("state") == "open" }
    }.getOrDefault(true)

    /** Cross-chat follow-ups must retain the original planner and its scoped item IDs. */
    fun hasOpenForAssistant(session: String): Boolean = runCatching {
        hasOpen(session) || storage.sessions().any { it != session && hasOpen(it) }
    }.getOrDefault(true)

    private fun readRows(session: String) {
        val stored = JSONArray(storage.read(session))
        rows.clear()
        owners.clear()
        others = (storage.sessions() - session).flatMap { owner ->
            val list = JSONArray(storage.read(owner))
            (0 until list.length()).map { list.getJSONObject(it) }.onEach { owners[it.id] = owner }
                .filter { it.getString("state") == "open" }
        }
        for (i in 0 until stored.length()) rows.add(stored.getJSONObject(i))
    }

    fun decide(session: String, message: String, previous: String, images: List<String>,
               infer: (String) -> String): JSONObject? {
        if (images.size > 3 || message.length > 5000 || message.isBlank()) return null
        readRows(session)
        val ocr = images.map { data ->
            runCatching { storage.screenshot(data) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        }.joinToString("\n")
        if (ocr.length > 5000) return null
        val questions = open.mapNotNull { row ->
            storage.linked(row)?.takeIf { it.optString("question").isNotBlank() }?.let {
                JSONObject().put("id",row.code).put("question",it.getString("question"))
            }
        }
        val context = JSONObject().put("pendingQuestions",JSONArray(questions)).put("now", ZonedDateTime.now().withNano(0).toString())
            .put("items", JSONArray(open.map { JSONObject().put("id", it.code).put("title",it.title).put("review",it.optBoolean("review")).put("executable",it.has("execution"))
                .put("time", if (it.time > 0) display(it.time) else "") }))
            .put("previousUserMaterial", previous.take(1600)).put("ocr",ocr).put("user",message)
        var decision = EntrustPolicy.parse(infer(context.toString()), message)
        val linked = setOf("brief","export","move","revise","done","cancel","remind")
        if (decision.getString("action") in linked && others.isNotEmpty() &&
            open.none { it.code == decision.optString("id") }) {
            val index = (open + others).take(100)
            context.put("items",JSONArray(index.map { JSONObject().put("id",it.code).put("title",it.title).put("review",it.optBoolean("review")).put("executable",it.has("execution"))
                .put("time",if (it.time > 0) display(it.time) else "") }))
            val matched = EntrustPolicy.parse(infer(context.toString()),message)
            if (matched.getString("action") == decision.getString("action") &&
                index.count { it.code == matched.optString("id") } == 1) decision = matched
            else return JSONObject().put("action","list")
        }
        decision.put("button",false).put("user",message)
        listOf("recover","resolved","continuation","revision","rebuilt","source","watch","deviceReader","newReport","linkedVersion").forEach { decision.remove(it) }
        if (decision.getString("action") == "chat") return null
        val source = listOf(if (decision.optBoolean("usePrevious")) previous.take(1600) else "", message, ocr)
            .filter { it.isNotBlank() }.joinToString("\n")
        if (decision.getString("action") in setOf("revise","move")) {
            val target = (open + others).singleOrNull { it.code == decision.optString("id") } ?: return decision
            val related = if (decision.optBoolean("useLinkedFact")) storage.linked(target) else null
            if (related != null) decision.put("linkedVersion",related.getString("token"))
            val history = target.optJSONArray("updates") ?: JSONArray()
            decision.put("revision",history.length())
            decision.put("source",source)
            if (history.length() >= 24 || source == history.optString(history.length()-1) || sensitive(source)) return decision
            val inputs = JSONObject().put("operation","rebuild").put("original",target.getString("source"))
                .put("updates",history.put(source)).put("now",context.getString("now"))
                .put("previousMaterial",EntrustReplan.project(target,related).getString("brief"))
                .put("referenceOnly",related?.optString("quote"))
            runCatching {
                val raw = infer(inputs.toString()).trim().removePrefix("```json").removePrefix("```").removeSuffix("```")
                decision.put("rebuilt",JSONObject(raw))
            }
        }
        return decision.put("source",source).put("button",false).put("user",message)
    }

    private fun sensitive(source: String) = CompanionStore.sensitive(source
        .replace(Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}"""), "日期")
        .replace(Regex("""(?<![\d.])\d{4,8}(?:\.\d{1,2})?\s*元"""), "金额"))

    fun handoff(session: String, message: String, report: String, route: JSONObject, binding: JSONObject? = null,
                infer: (String) -> String, stopped: () -> Boolean): Pair<String,List<String>> {
        val source = "$message\n\n查阅结果\n$report"
        val fallback = "查阅结果已保留在对话中，未新建后续托付。" to emptyList<String>()
        if (source.length > 5000 || sensitive(source) || stopped()) return fallback
        val draft = runCatching {
            val input = JSONObject().put("operation","handoff").put("user",message).put("verifiedReport",report)
            JSONObject(infer(input.toString()).trim().removePrefix("```json").removePrefix("```").removeSuffix("```"))
        }.getOrNull() ?: return fallback
        val next = runCatching { EntrustPolicy.material(draft,source) }.getOrNull() ?: return fallback
        next.put("action","create").put("source",source).put("review",draft.optBoolean("review"))
        if (route.optString("action") == "read" && binding?.optString("reader") in EntrustOperations.readers)
            next.put("deviceReader",binding!!.getString("reader"))
        if (binding != null && route.optString("action") in setOf("inspect","explore")) {
            val plan = JSONObject()
            for (key in listOf("action","steps","routes","appQuote","via","targets","inside","readQuote","returnHome")) {
                if (route.has(key)) plan.put(key,route.get(key))
            }
            plan.put("surface",binding.getString("displayMode"))
            next.put("watch",JSONObject().put("plan",plan).put("question",message)
                .put("packages",binding.getJSONObject("packages")).put("report",report))
        }
        if (route.optString("timeQuote").isNotEmpty() && message.contains(route.optString("timeQuote"))) {
            for (field in listOf("timeQuote","start","uniqueTime")) next.put(field,route.opt(field))
        }
        return run(session,next,stopped)
    }

    fun watch(session: String, code: String): JSONObject? {
        readRows(session)
        return open.singleOrNull { it.code == code && it.has("watch") }
    }

    fun refresh(session: String, row: JSONObject, report: String, infer: (String) -> String,
                stopped: () -> Boolean): Pair<String,List<String>> {
        val previous = row.getJSONObject("watch").getString("report")
        val chips = listOf("brief|${row.code}|查看材料")
        if (report == previous) return "本次查阅结果没有变化，原材料已保留。" to chips
        val source = "重新查阅的结果（仅作资料）\n$report"
        val updates = row.optJSONArray("updates") ?: JSONArray()
        val revision = updates.length()
        val fallback = "新结果未能合并，保留了原材料。" to chips
        if (report.isBlank() || sensitive(source) || source.length > 5000 || revision >= 24 || stopped()) return fallback
        val inputs = JSONObject().put("operation","rebuild").put("original",row.getString("source"))
            .put("updates",JSONArray(updates.toString()).put(source)).put("now",ZonedDateTime.now().toString())
            .put("previousMaterial",storage.reviewed(row) ?: row.getString("brief"))
        val rebuilt = runCatching {
            JSONObject(infer(inputs.toString()).trim().removePrefix("```json").removePrefix("```").removeSuffix("```"))
        }.getOrNull() ?: return fallback
        val next = JSONObject().put("action","revise").put("id",row.code).put("revision",revision)
            .put("source",source).put("rebuilt",rebuilt).put("newReport",report)
        return run(session,next,stopped)
    }

    private fun materialize(input: JSONObject, source: String, now: ZonedDateTime): JSONObject {
        require(source.length in 4..5000 && !sensitive(source))
        return EntrustPolicy.material(input,source)
            .put("minutes", EntrustTimeline.duration(input,source) ?: 0)
            .put("total", EntrustTimeline.calculation(input,source))
            .put("touched",System.currentTimeMillis()).put("id", UUID.randomUUID().toString()).put("source",source).put("state","open")
            .put("reviewLead",EntrustTimeline.reviewLead(input,source) ?: 0)
            .put("review",input.optBoolean("review") || EntrustTimeline.reviewLead(input,source) != null)
            .put("due", EntrustPolicy.due(input,source,now) ?: 0L)
    }

    // Validate every item before the single journal write. Reminders belong to individual items.
    private fun batch(session: String, decision: JSONObject, stopped: () -> Boolean): Pair<String,List<String>> {
        val source = decision.getString("source")
        val now = ZonedDateTime.now()
        val group = UUID.randomUUID().toString()
        val additions = mutableListOf<JSONObject>()
        val items = runCatching {
            val entries = decision.getJSONArray("entries")
            require(entries.length() in 2..24)
            val seen = mutableSetOf<String>()
            (0 until entries.length()).map { i ->
                val input = entries.getJSONObject(i)
                val quote = input.getString("sourceQuote").trim()
                require(source.contains(quote) && seen.add(quote))
                open.singleOrNull { it.getString("source") == quote } ?:
                    materialize(input,quote,now).put("group",group).also {
                        if (input.optBoolean("uniqueTime")) require(it.time > 0)
                        EntrustDispatch.bind(input,it,decision.optString("user"),storage::resolveApp)
                        additions.add(it)
                    }
            }.also { EntrustQueue.bind(entries,it,additions,open,decision.optString("user")) }
        }.getOrNull() ?: return "有事项没能和原文核对上，这批暂未新建。" to emptyList()
        if (open.size + additions.size > 24) return "当前对话放不下这些事项，这批暂未新建。" to emptyList()
        if (stopped()) return "已停止。" to emptyList()
        if (additions.isNotEmpty()) {
            rows.addAll(additions)
            save(session)
        }
        val statuses = items.filter { it.time > 0 }.map { alarm(it,true) }.distinct()
        storage.scheduling { additions.filter { it.optBoolean("review") }.forEach { storage.prepare(session,it) } }
        val ordered = items.sortedBy { if (it.time == 0L) Long.MAX_VALUE else it.time }
        val result = buildString {
            append("正在跟进这 ${items.size} 件事。")
            for (item in ordered) {
                append("\n\n• ").append(if (item.time > 0) display(item.time) else "时间待定").append(" · ").append(item.title)
                val overlap = (open + others).filter { it.id != item.id && EntrustTimeline.overlap(it,item) }
                if (overlap.isNotEmpty()) append("（和${overlap.first().title}时间冲突）")
                if (item.optString("missing").isNotBlank()) append("\n待确认 · ").append(item.optString("missing"))
            }
            if (statuses.isNotEmpty()) append("\n\n").append(statuses.joinToString(" "))
        }
        return result to ordered.map { "brief|${it.code}|${it.title}" }
    }

    fun startExecution(session: String, decision: JSONObject, stopped: () -> Boolean): EntrustExecution? = synchronized(busy) {
        readRows(session)
        if (stopped()) return null
        val lookups = if (decision.has("lookups")) runCatching {
            EntrustMaterials.requests(decision.getJSONArray("lookups"),decision.getString("user"))
        }.getOrNull() ?: return null else null
        val apps = decision.optJSONArray("formApps")
        val destinations = decision.optJSONArray("writeApps") ?: JSONArray()
        if (apps != null && !EntrustForms.targetsAllowed(apps,destinations)) return null
        if (decision.has("formApps") && (apps == null || !EntrustForms.authorized(apps,decision.optString("user")))) return null
        val row = when (decision.getString("action")) {
            "execute" -> {
                val source = decision.getString("source")
                if (open.size >= 24 || source.length !in 4..5000 || sensitive(source) ||
                    open.any { it.getString("source") == source }) return null
                val plan = JSONObject().put("title",decision.optString("title"))
                    .put("checklist",decision.optString("checklist")).put("brief","尚未取得执行结果。")
                    .put("missing",decision.optString("missing"))
                val item = runCatching { materialize(plan,source,ZonedDateTime.now()) }.getOrNull() ?: return null
                val routine = decision.optString("routine").trim()
                if (routine.length in 2..48 && !sensitive(routine))
                    item.put("routineKey",CompanionKnowledgeWrite.revision(routine))
                rows.add(item)
                item
            }
            "resume" -> open.singleOrNull { it.code == decision.optString("id") && (it.has("execution") || !decision.optBoolean("button")) }
                ?: return null
            else -> return null
        }
        if (EntrustDispatch.hasForms(row) || EntrustExecution.running(row.id) || !storage.available(row)) return null
        val recovering = decision.has("recover")
        if (recovering && (EntrustRecovery.resumeToken(row,System.currentTimeMillis()) != decision.getString("recover") ||
            storage.linked(row)?.optString("question").orEmpty().isNotBlank())) return null
        if (decision.has("resolved")) {
            val record = row.optJSONObject("execution") ?: return null
            if (record.optString("recoveryId") != decision.getString("resolved") || !record.has("pendingField")) return null
            val mark = record.getJSONObject("pendingField")
            record.put("handled",mark).remove("pendingField")
        }
        if (decision.has("continuation") && row.optJSONObject("execution")?.optString("continuation") !=
            decision.getString("continuation")) return null
        val linked = storage.linked(row)
        val reviewed = storage.reviewed(row)
        val change = decision.optString("source")
        if (decision.optString("action") == "resume" && change.isNotBlank()) {
            val updates = row.optJSONArray("updates") ?: JSONArray()
            if (sensitive(change) || change.length > 5000 || updates.length() >= 24) return null
            storage.reviewed(row)?.let { row.put("brief",it) }
            row.put("updates",updates.put(change)).put("touched",System.currentTimeMillis())
        }
        if (apps != null) row.put("formApps",apps).put("writeApps",destinations)
        if (lookups != null) {
            row.put("lookups",lookups)
            if (!row.has("formApps")) row.put("formApps",JSONArray()).put("writeApps",JSONArray())
        }
        val user = decision.optString("user")
        if (decision.getString("action") == "execute" && (lookups != null || apps != null)) {
            ForegroundTransfer.plan(decision,user,lookups ?: JSONArray(),destinations)?.let { row.put("foregroundTransfer",it) }
        }
        val due = EntrustPolicy.due(decision,user,ZonedDateTime.now())
        if (due != null) row.put("due",due)
        EntrustTimeline.reviewLead(decision,user)?.takeIf { row.time > 0 }?.let {
            row.put("reviewLead",it).put("review",true)
        }
        val exportQuote = decision.optString("exportQuote")
        if (row.has("formApps") && exportQuote.isNotBlank() && decision.optString("user").contains(exportQuote))
            row.put("formExport",true)
        val version = storage.read(session)
        var first = true
        val execution = EntrustExecution(row.id,EntrustReplan.project(JSONObject(row.toString()),linked).put("contextLink",linked).put("reviewed",reviewed)) { progress ->
            synchronized(busy) checkpoint@{
                if (first) {
                    if (storage.read(session) != version) return@checkpoint false
                    first = false
                } else readRows(session)
                val current = open.singleOrNull { it.id == row.id } ?: return@checkpoint false
                current.put("execution",progress)
                save(session)
                true
            }
        }
        if (!execution.begin(recovering)) return null
        val revised = change.isNotBlank() && decision.optString("action") == "resume"
        if (revised) runCatching { storage.clearWork(row.id) }
        if (due != null) runCatching { storage.remove(row.id); alarm(row,true) }
        if ((revised || decision.optString("action") == "execute") && row.optInt("reviewLead") > 0 && row.time > 0)
            runCatching { storage.prepare(session,row) }
        execution
    }

    fun run(origin: String, decision: JSONObject, stopped: () -> Boolean): Pair<String, List<String>> =
        synchronized(busy) { runLocked(origin,decision,stopped) }

    private fun runLocked(origin: String, decision: JSONObject, stopped: () -> Boolean): Pair<String, List<String>> {
        fun reply(s: String, vararg chips: String) = s to chips.toList()
        val research = decision.getString("action") == "research"
        val action = if (research) "create" else decision.getString("action")
        val body = decision.optString("source")
        if (!busy.compareAndSet(false, true)) return reply("正在整理上一件托付，请稍后再试。")
        try {
            readRows(origin)
            val code = decision.optString("id")
            val session = if (action !in setOf("create","batch","list","undo") && code.isNotBlank()) {
                val target = (open + others).singleOrNull { it.code == code }
                    ?: return reply("没找到唯一对应的托付。","list|00000000|查看待办")
                owners[target.id] ?: origin
            } else origin
            if (session != origin) readRows(session)
            if (stopped()) return reply("已停止。")
            if (action == "batch") return batch(origin,decision,stopped)
            if (action == "list") {
                rows.addAll(others)
                others = emptyList()
                if (open.isEmpty()) return reply("没有未完成的托付。")
                return agenda()
            }
            if (action == "undo" && decision.optBoolean("button")) {
                val owner = if (rows.any { it.code == code }) session else
                    owners.filterKeys { it.take(8) == code }.values.singleOrNull() ?: return reply("没找到对应的托付。")
                if (owner != session) readRows(owner)
                val closed = rows.singleOrNull { it.code == decision.getString("id") && it.getString("state") != "open" }
                    ?: return reply("这件事的状态已经变化。")
                if (open.size >= 24) return reply("当前待办已满，请先处理一件。")
                closed.put("state","open").put("touched",System.currentTimeMillis())
                save(owner)
                if (closed.optBoolean("review")) storage.prepare(owner,closed)
                return reply("已恢复跟进。\n\n" + summary(closed, true), "brief|${closed.code}|查看材料")
            }
            var created = false
            val row = if (action == "create") {
                val source = body
                if (source.length !in 4..5000) return reply("请把通知文字或截图和「交给你了」一起发来，文字限 5000 字。")
                if (sensitive(source)) return reply("内容可能含敏感信息，请脱敏后再托付。")
                val same = open.find { it.getString("source") == source }
                if (same != null) same else {
                    if (open.size >= 24) return reply("这段对话有 24 件待办，请先处理其中一件。")
                    val now = ZonedDateTime.now()
                    if (stopped()) return reply("已停止。")
                    val material = try {
                        (if (research) {
                            val scope = decision.getString("channel")
                            require(scope in EntrustResearch.channels)
                            val plan = JSONObject().put("title",decision.getString("title"))
                                .put("checklist",decision.getString("checklist")).put("brief","还没有取得可核实的结果。")
                            materialize(plan,source,now).put("research",scope).put("review",true)
                        } else materialize(decision,source,now))
                            .also {
                                EntrustDispatch.bind(decision,it,decision.optString("user"),storage::resolveApp)
                                EntrustQueue.bind(JSONArray().put(decision),listOf(it),listOf(it),open,decision.optString("user"))
                            }
                    } catch (_: Exception) {
                        return reply(if (stopped()) "已停止。" else "没能生成可靠的准备材料，未新建托付。请检查模型和网络后重试。")
                    }
                    if (stopped()) return reply("已停止。")
                    decision.optString("deviceReader").takeIf { it in EntrustOperations.readers }?.let { material.put("deviceReader",it) }
                    decision.optJSONObject("watch")?.let { material.put("watch",it) }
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
                    val next = if (action in setOf("move","revise","export")) "brief" else action
                    return "你指的是哪一件？" to options.map { "$next|${it.code}|${it.title}" }
                }
                options.single()
            }
            val id = row.code
            if (EntrustExecution.running(row.id) && action != "brief") return reply("这件事正在办理，可以先停止当前执行。")
            if (stopped()) return reply("已停止。")
            when (action) {
                "export" -> {
                    if (decision.optString("id") != id) return reply("要保存哪一份材料？", "list|00000000|查看待办")
                    val file = storage.export(session,row) ?: return reply("没有保存成功，原稿仍在。","brief|$id|查看材料")
                    return reply("「${row.title}」已保存到下载目录 WhaleAssistant/$file。","brief|$id|查看材料")
                }
                "done", "cancel" -> {
                    if (!decision.optBoolean("button") && decision.optString("id").isBlank()) {
                        val label = if (action == "done") "已办完" else "不再跟进"
                        return reply("确认将「${row.title}」标为$label？", "$action|$id|$label")
                    }
                    storage.reviewed(row)?.let { row.put("finalDraft",it) }
                    if (EntrustDispatch.hasForms(row)) row.remove("operations")
                    storage.remove(row.id)
                    storage.clearWork(row.id)
                    row.put("state", action).put("touched",System.currentTimeMillis())
                    save(session)
                    val status = if (action == "done") "已办完" else "已取消"
                    val result = "「${row.title}」$status，不再跟进。还有 ${open.size + others.size} 件待办。"
                    return reply(result, "undo|$id|撤销", "list|00000000|查看待办")
                }
                "move", "revise" -> {
                    if (decision.optString("id") != id) return reply("需要更新哪件事？", "list|00000000|查看待办")
                    val history = row.optJSONArray("updates") ?: JSONArray()
                    if (decision.has("linkedVersion") && storage.linked(row)?.optString("token") != decision.getString("linkedVersion"))
                        return reply("关联资料已经变化，原安排已保留。","brief|$id|查看材料")
                    if (body.isNotBlank() && history.optString(history.length()-1) == body)
                        return reply("这次变化已经记下了。", "brief|$id|查看材料")
                    if (history.length() != decision.optInt("revision",0)) return reply("资料刚有变化，请核对后再更新。","brief|$id|查看材料")
                    if (body.length > 5000 || sensitive(body) || history.length() >= 24) return reply("更新可能含敏感信息或超过容量，原材料已保留。")
                    val due = EntrustPolicy.due(decision, body.ifBlank { decision.optString("user") }, ZonedDateTime.now())
                    if ((action == "move" || decision.optBoolean("uniqueTime")) && due == null)
                        return reply("请给一个明确的未来时间，原安排已保留。")
                    val updates = history.put(body.ifBlank { decision.optString("user") })
                    val evidence = row.getString("source") + "\n" + (0 until updates.length()).joinToString("\n") { updates.getString(it) }
                    if (decision.has("revision") || action == "revise") {
                        val next = try {
                            val rebuilt = decision.getJSONObject("rebuilt")
                            val total = EntrustTimeline.calculation(rebuilt,evidence)
                            require(total.isNotBlank() || row.optString("total").isBlank())
                            EntrustPolicy.material(rebuilt,evidence).put("total",total)
                        } catch (_: Exception) {
                            return reply("没能核实这次更新，原安排和材料已保留。","brief|$id|查看材料")
                        }
                        for (key in listOf("brief","checklist","missing","place","total","method")) row.put(key,next.getString(key))
                    }
                    if (stopped()) return reply("已停止。")
                    if (decision.has("newReport")) row.getJSONObject("watch").put("report",decision.getString("newReport"))
                    if (EntrustDispatch.hasForms(row)) row.remove("operations")
                    row.remove("finalDraft")
                    if (decision.optBoolean("review") || storage.reviewed(row) != null) row.put("review",true)
                    EntrustTimeline.reviewLead(decision,body)?.let { row.put("reviewLead",it).put("review",true) }
                    row.put("updates",updates).put("touched",System.currentTimeMillis())
                    EntrustTimeline.duration(decision,body)?.let { row.put("minutes",it) }
                    val moved = due != null && due != row.time
                    if (moved) row.put("due",due)
                    save(session)
                    storage.clearWork(row.id)
                    if (moved) storage.remove(row.id)
                }
                "create","brief","remind" -> Unit
                else -> return reply("请查看当前托付。", "我托付了哪些事")
            }
            val review = (created || action == "revise" || action == "move") &&
                row.optBoolean("review") && storage.prepare(session,row)
            if (row.has("research") && action == "create") {
                val line = when {
                    !created -> "「${row.title}」已经接下了，进度保留在原任务中。"
                    review -> "「${row.title}」交给我。你可以先忙，结果会放回这里。"
                    else -> "「${row.title}」已记下，但后台没能启动，可以在托付里重试。"
                }
                return reply(line,"cancel|$id|不再跟进")
            }
            val link = if (action == "brief") storage.linked(row) else null
            val view = EntrustReplan.project(row,link)
            val text = buildString {
                if (action == "create" && !created) append("这件事已经在跟进。\n\n")
                append(summary(view, created || action == "move" || action == "revise" || action == "remind"))
                if (action in setOf("create","brief","revise","move")) {
                    append("\n\n**准备清单**\n\n" + view.getString("checklist"))
                    if (view.getString("missing").isNotBlank()) append("\n\n**待确认**\n\n" + view.getString("missing"))
                    if (view !== row) {
                        append("\n\n**按新进展调整**\n\n").append(link!!.getString("change")).append("\n\n").append(view.getString("brief"))
                        link.optString("fresh").takeIf { it.isNotBlank() }?.let { append("\n\n**补查结果**\n\n").append(it) }
                    } else if (action == "brief" && row.has("execution")) append("\n\n**最近一次执行反馈**\n\n" +
                        row.getJSONObject("execution").optString("result",row.getString("brief")))
                    else if (action == "brief") append((if (row.has("research")) "\n\n**查阅结果**\n\n" else "\n\n**准备材料 · 草稿**\n\n") + (storage.reviewed(row) ?: row.optString("finalDraft",row.getString("brief"))))
                    else if (review && EntrustTimeline.reviewAt(row) > System.currentTimeMillis())
                        append("\n\n已安排从${display(EntrustTimeline.reviewAt(row))}起联网复核材料。")
                    else if (review) append("\n\n我会在后台复核，稍后查看材料就能拿到更新稿。")
                    else append("\n\n准备材料已备好。")
                    if (view === row) link?.let { link ->
                        append("\n\n**新进展**\n\n").append(link.getString("change"))
                        append("\n\n").append(link.getString("draft"))
                        if (link.optString("question").isNotBlank()) append("\n\n").append(link.getString("question"))
                    }
                    if (action == "brief") row.optJSONArray("updates")?.let { updates ->
                        append("\n\n**后续变化**\n\n" + (0 until updates.length()).joinToString("\n") { "> " + updates.getString(it) })
                    }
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

    companion object { internal val busy = java.util.concurrent.atomic.AtomicBoolean() }
}
