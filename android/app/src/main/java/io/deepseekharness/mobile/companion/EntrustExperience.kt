package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow

/** Local evidence, not a replay log. Each task contributes at most one vote per choice. */
internal class EntrustExperience private constructor(
    private val app: Context, private val task: String, private val scope: String
) {
    data class Choice(val context: String,val option: String)
    data class Score(val value: Double,val successes: Int,val failures: Int,val reason: String) {
        val trusted get() = successes >= 2 && value >= 1.25 && reason.isEmpty()
    }

    fun choice(kind: String,context: String,option: String) =
        Choice(hash(scope,kind,context),hash(option))

    fun record(choice: Choice,reason: String = "") = recordAll(listOf(choice),reason)

    fun recordAll(choices: List<Choice>,reason: String = "") {
        if (choices.isEmpty()) return
        if (!enabled(app)) return
        synchronized(lock) {
            runCatching {
                val now = System.currentTimeMillis()
                val keys = choices.toSet()
                val keep = load(app,now).filterNot { it.optString("task") == task &&
                    Choice(it.optString("context"),it.optString("option")) in keys }
                write(app,(keep + keys.map { event(task,it,reason,now) }).takeLast(512))
            }
        }
    }

    fun scores(choices: List<Choice>): List<Score> {
        if (choices.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val rows = if (enabled(app)) synchronized(lock) { load(app,now).filter { it.optString("task") != task } }
            else emptyList()
        val groups = rows.groupBy { Choice(it.optString("context"),it.optString("option")) }
        return choices.map { score(groups[it].orEmpty(),it,now) }
    }

    fun prefer(choice: Choice) = scores(listOf(choice)).single().trusted

    private fun orderChoices(labels: List<String>): List<Choice> {
        val key = JSONArray(labels.sorted()).toString()
        return labels.flatMap { label -> labels.indices.map { i -> choice("layout",key,JSONArray(listOf(label,i)).toString()) } }
    }

    fun layoutFeedback(fields: JSONArray,accepted: Boolean) {
        val labels = (0 until fields.length()).map { fields.getJSONObject(it).getString("label") }
        if (labels.size !in 2..16 || labels.distinct().size != labels.size) return
        val key = JSONArray(labels.sorted()).toString()
        val choices = labels.mapIndexed { i,label -> choice("layout",key,JSONArray(listOf(label,i)).toString()) }
        recordAll(choices,if (accepted) "" else "declined")
    }

    fun ordered(parts: JSONArray): JSONArray {
        if (parts.length() !in 2..16 || !enabled(app)) return parts
        val labels = (0 until parts.length()).map { parts.getJSONObject(it).getString("label") }
        val positions = preferredOrder(scores(orderChoices(labels)),labels.size) ?: return parts
        return JSONArray(positions.map { parts.getJSONObject(it) })
    }

    fun mappings(surface: String,items: JSONArray,labels: Map<String,String>): Map<Pair<String,Int>,Choice> {
        if (labels.isEmpty() || !enabled(app)) return emptyMap()
        val keys = (0 until items.length()).mapNotNull { i ->
            val field = items.getJSONObject(i)
            if (field.optString("kind") != "field" ||
                field.optString("id").isBlank() && field.optString("label").isBlank()) null
            else i to JSONArray(listOf(field.optString("class"),field.optString("id"),field.optString("label"))).toString()
        }
        if (keys.size !in 1..24) return emptyMap()
        val layout = hash(surface,JSONArray(keys.map { it.second }.sorted()).toString())
        val options = keys.filter { pair -> keys.count { it.second == pair.second } == 1 }
        return buildMap {
            for ((source,label) in labels) {
                val context = hash(scope,"mapping",layout,label)
                for ((index,key) in options) put(source to index,Choice(context,hash(key)))
            }
        }
    }

    fun recommendations(options: Map<Pair<String,Int>,Choice>): Map<String,Int> =
        uniqueMappings(options.keys.toList(),scores(options.values.toList()))

    /** A transition is scoped to a structural task and the actual previous outcome.
     * Only expose alternatives in the currently offered catalog, never arguments. */
    class Sequence(private val book: EntrustExperience,private val options: List<String>) {
        private var previous = "start"
        fun next(): String? {
            if (options.isEmpty()) return null
            val scores = book.scores(options.map { book.choice("transition",previous,it) })
            val ranked = options.indices.filter { scores[it].trusted }.sortedByDescending { scores[it].value }
            val best = ranked.firstOrNull() ?: return null
            if (ranked.size > 1 && scores[best].value - scores[ranked[1]].value < 0.25) return null
            return options[best]
        }

        fun observe(operation: String,status: String,ok: Boolean) {
            if (operation !in options || status in setOf("awaiting_approval","steer_interrupted","restricted",
                    "source_disabled","already_applied","verify_previous")) {
                previous = "untracked"
                return
            }
            val signal = if (status in setOf("partial","no_evidence","replan","alternate_needed",
                    "inspect_again","explicit_ref_needed")) status else if (ok) "ok" else "failed"
            if (previous != "untracked")
                book.record(book.choice("transition",previous,operation),if (signal == "ok") "" else signal)
            previous = "$operation/$signal"
        }
    }

    fun profile(): JSONObject {
        if (!enabled(app)) return JSONObject()
        return runCatching { preferences(CompanionMemoryStore(app).profile().getJSONArray("fields")) }
            .getOrDefault(JSONObject())
    }

    companion object {
        private val lock = Any()
        private const val KEY = "entrust_choices_v1"
        private const val DAY = 86400000L
        private fun prefs(app: Context) = WhaleAgentBrainEnhancer.ReflexionLessonStore.preferences(app)
        private fun hash(vararg values: String) = CompanionKnowledgeWrite.revision(JSONArray(values.toList()).toString())
        fun enabled(app: Context) = CompanionMemoryStore(app).enabled && CompanionStore(app).bubbleMemoryAccess &&
            !app.getSharedPreferences("companion_private_v1",0).getBoolean("automatic_memory_suppressed_all",false)

        fun forRow(app: Context,row: JSONObject): EntrustExperience {
            fun group(key: String): List<String> {
                val a = row.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).map { a.optJSONObject(it)?.optString("channel") ?: a.optString(it) }
                    .distinct().sorted()
            }
            val scope = hash(JSONArray(group("formApps")).toString(),JSONArray(group("writeApps")).toString(),
                JSONArray(group("lookups")).toString(),row.optString("routineKey"))
            return EntrustExperience(app.applicationContext,row.getString("id"),scope)
        }

        fun uniqueMappings(keys: List<Pair<String,Int>>,scores: List<Score>): Map<String,Int> {
            val qualified = keys.filterIndexed { index,_ -> scores.getOrNull(index)?.trusted == true }
            return qualified.filter { (source,index) ->
                qualified.count { it.first == source } == 1 && qualified.count { it.second == index } == 1
            }.toMap()
        }

        fun approvedLayout(parts: JSONArray,visible: List<String>): JSONArray? {
            if (parts.length() !in 2..16 || visible.size != parts.length() || visible.distinct().size != visible.size) return null
            val fields = (0 until parts.length()).map { parts.getJSONObject(it) }
            return JSONArray(visible.map { text -> fields.singleOrNull { it.getString("value") == text } ?: return null })
        }

        fun preferredOrder(scores: List<Score>,n: Int): List<Int>? {
            if (n !in 2..16 || scores.size != n*n) return null
            val order = (0 until n).map { position ->
                (0 until n).singleOrNull { scores[it*n+position].trusted } ?: return null
            }
            return order.takeIf { it.distinct().size == n }
        }

        fun preferences(fields: JSONArray): JSONObject {
            val result = JSONObject()
            for (i in 0 until fields.length()) {
                val row = fields.getJSONObject(i)
                val key = row.optString("field")
                val text = row.optString("value")
                if (key in setOf("communication","routine","language") && row.optString("state") == "confirmed" &&
                    text.isNotBlank() && !CompanionStore.sensitive(text)) result.put(key,text.take(240))
            }
            return result
        }

        fun event(task: String,choice: Choice,reason: String,now: Long): JSONObject =
            JSONObject().put("task",task).put("context",choice.context).put("option",choice.option)
                .put("reason",reason).put("at",now)

        fun score(rows: List<JSONObject>,choice: Choice,now: Long): Score {
            val samples = rows.filter {
                it.optString("context") == choice.context && it.optString("option") == choice.option &&
                    now-it.optLong("at") in 0L..90*DAY
            }.sortedByDescending { it.optLong("at") }.distinctBy { it.getString("task") }.take(12)
            val value = samples.sumOf {
                val weight = 0.5.pow((now-it.getLong("at")).toDouble()/(30*DAY))
                if (it.optString("reason").isEmpty()) weight else -1.5*weight
            }
            val n = samples.count { it.optString("reason").isEmpty() }
            return Score(value,n,samples.size-n,samples.firstOrNull()?.optString("reason").orEmpty())
        }

        private fun load(app: Context,now: Long): List<JSONObject> = runCatching {
            val arr = JSONArray(prefs(app).getString(KEY,"[]"))
            (0 until arr.length()).map { arr.getJSONObject(it) }.filter { now-it.optLong("at") in 0L..90*DAY }
        }.getOrDefault(emptyList())

        private fun write(app: Context,rows: List<JSONObject>) =
            prefs(app).edit().putString(KEY,JSONArray(rows).toString()).apply()

        fun forget(app: Context,ids: Collection<String>) = synchronized(lock) {
            write(app,load(app,System.currentTimeMillis()).filterNot { it.optString("task") in ids })
        }

        fun clear(app: Context) = synchronized(lock) {
            prefs(app).edit().remove(KEY).apply()
            app.getSharedPreferences("verified_navigation",0).edit().clear().apply()
        }
    }
}
