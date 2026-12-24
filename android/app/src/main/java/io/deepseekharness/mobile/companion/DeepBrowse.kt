package io.deepseekharness.mobile.companion

import io.deepseekharness.mobile.accessibility.PageContinuity
import org.json.JSONArray
import org.json.JSONObject

/** Reads a named path, enumerates result details and checks every return against its parent. */
internal class DeepBrowse(
    private val io: (JSONObject) -> String?,
    private val resolve: (String,List<String>) -> Int?,
    private val guard: () -> Unit,
    private val chooseRegion: (List<String>) -> Int? = { null },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    data class Plan(val app: String,val via: List<String>,val targets: List<String>,val inside: List<String>) {
        companion object {
            fun routes(d: JSONObject, user: String): Map<String,Plan> {
                val plans = if (d.has("routes")) {
                    val inputs = d.getJSONArray("routes")
                    require(inputs.length() in 1..8)
                    (0 until inputs.length()).map { parse(inputs.getJSONObject(it),user) }
                } else listOf(parse(d,user))
                require(plans.sumOf { it.targets.size.coerceAtLeast(1) } <= 8)
                return plans.associateBy { it.app }.also { require(it.size == plans.size) }
            }

            fun parse(d: JSONObject,user: String): Plan {
                val app = d.getString("appQuote")
                require(app.length in 1..60 && user.contains(app))
                fun path(key: String, max: Int): List<String> {
                    val a = d.optJSONArray(key) ?: return emptyList()
                    require(a.length() <= max)
                    return (0 until a.length()).map { a.getString(it).trim() }.also { names ->
                        require(names.distinct().size == names.size &&
                            names.all { it.length in 1..80 && user.contains(it) })
                    }
                }
                return Plan(app,path("via",4),path("targets",8),path("inside",3))
            }
        }
    }
    data class Result(val title:String,val lines:List<String>,val screens:Int)
    class Incomplete(val reason:String): Exception(reason)
    private data class Item(val ref:Int,val label:String,val kind:String,val forward:Boolean,val backward:Boolean)
    private inner class View(val raw:String) {
        val data = JSONObject(raw)
        private val nodes = data.getJSONArray("items").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        private val regions = nodes.filter { it.getString("kind")=="scroll" }
        private val selected = if (regions.size<2) null else {
            val key = regions.map { it.optString("bounds") to it.optString("label") }
            if (key != regionKey) {
                val choices = regions.map { row ->
                    val lines = row.optJSONArray("regionLines") ?: JSONArray()
                    row.getString("label")+" "+(0 until minOf(5,lines.length())).joinToString(" · ") { lines.getString(it) }
                }
                regionIndex = chooseRegion(choices)?.takeIf { it in regions.indices }
                    ?: throw Incomplete("有多个可滚动区域，无法确定要翻阅的内容。")
                regionKey = key
            }
            regions[regionIndex]
        }
        val lines = (selected?.optJSONArray("regionLines") ?: data.getJSONArray("lines")).let { a ->
            (0 until a.length()).map { a.getString(it) }
        }
        val items = nodes.filter { row ->
            selected==null || row===selected ||
                (row.getString("kind")=="entry" && row.optInt("owner")==selected.getInt("ref"))
        }.map { row ->
            Item(row.getInt("ref"),row.getString("label"),row.getString("kind"),
                row.optBoolean("forward"),row.optBoolean("backward"))
        }
        val entries = items.filter { it.kind=="entry" }
        val signature = lines.map(PageContinuity::passive) to items.map {
            if (it.kind=="scroll") "${it.forward}/${it.backward}" else it.label
        }
        fun scroll(forward:Boolean): Item? {
            val candidates = items.filter { it.kind=="scroll" && (if (forward) it.forward else it.backward) }
            if (candidates.size>1) throw Incomplete("页面有多个可滚动区域，无法唯一定位。")
            return candidates.singleOrNull()
        }
    }
    private var regionKey = emptyList<Pair<String,String>>()
    private var regionIndex = 0
    private var actions = 0
    private val start = System.nanoTime()
    val results = mutableListOf<Result>()
    private fun check() {
        guard()
        if (System.nanoTime()-start > 150_000_000_000L) throw Incomplete("已到本次浏览的时间上限。")
    }
    private fun stable(before: View? = null): View {
        var previous: String? = null
        repeat(14) { attempt ->
            check()
            if (attempt > 0 || before != null) pause(if (attempt==0) 270L else 130L)
            check()
            val raw = io(JSONObject().put("browse","read"))
            if (raw != null && PageContinuity.sameBrowse(previous,raw)) {
                val v = View(raw)
                if (v.lines.isNotEmpty() && (before==null || before.signature!=v.signature)) return v
            }
            previous=raw
        }
        throw Incomplete("页面没有稳定变化，已停止重复操作。")
    }
    private fun move(view:View, op:String, ref:Int):View {
        check()
        if (++actions>90) throw Incomplete("已到本次操作上限。")
        val request = JSONObject().put("browse",op).put("ref",ref).put("expected",view.raw)
        if (io(request)==null) throw Incomplete("目标已变化，未重放上一操作。")
        if (op=="open" || op=="back") regionKey = emptyList()
        return stable(view)
    }
    private fun pages(initial:View, forward:Boolean, visit:(View)->Boolean):View {
        var page = initial
        val seen = hashSetOf<Pair<List<String>,List<String>>>()
        repeat(24) {
            if (!seen.add(page.signature)) throw Incomplete("列表出现重复内容，已停止翻页。")
            if (visit(page)) return page
            val scroll = page.scroll(forward) ?: return page
            page = move(page,if (forward) "forward" else "backward",scroll.ref)
        }
        throw Incomplete("列表过长，未能读完。")
    }
    private fun first(page:View) = pages(page,false) { false }

    private fun locate(initial:View, goal:String): Pair<View,Item> {
        val labels = linkedSetOf<String>()
        var cursor = initial
        fun scan(name:String, forward:Boolean): Pair<View,Item>? {
            cursor = pages(cursor,forward) { page ->
                labels.addAll(page.entries.map { it.label })
                page.entries.any { it.label==name }
            }
            val match = cursor.entries.filter { it.label==name }
            if (match.size>1) throw Incomplete("有多个同名入口，无法确认「$goal」。")
            return match.singleOrNull()?.let { cursor to it }
        }
        // Preserve the current offset after Back. Sweep the other direction only on a miss.
        scan(goal,true)?.let { return it }
        if (initial.scroll(false)!=null) scan(goal,false)?.let { return it }
        val choices = labels.toList()
        if (choices.isEmpty() || choices.size>160) throw Incomplete("没有找到可安全打开的「$goal」。")
        val index = resolve(goal,choices)
        val name = index?.let { choices.getOrNull(it) } ?: throw Incomplete("未找到「$goal」的唯一入口。")
        return scan(name,cursor.scroll(false)==null) ?: throw Incomplete("列表内容已变，无法再定位「$goal」。")
    }

    private fun readDetail(initial: View, title: String): View {
        val rows = linkedSetOf<String>()
        var screens = 0
        val end = pages(first(initial),true) { page ->
            screens++
            rows.addAll(page.lines)
            if (rows.size > 192) throw Incomplete("详情较长，未能完整核实。")
            false
        }
        results.add(Result(title,rows.toList(),screens))
        return end
    }

    /** Locate an entry without activating it. The caller still must use a fresh navigation ref. */
    fun seek(goal: String): String {
        require(goal.isNotBlank() && goal.length <= 100)
        val (page,entry) = locate(stable(),goal)
        check()
        if (!PageContinuity.sameBrowse(io(JSONObject().put("browse","read")), page.raw))
            throw Incomplete("列表已刷新，需重新定位。")
        return entry.label
    }

    fun run(plan:Plan) {
        var screen = stable()
        fun enter(name:String): View {
            // A list may refresh during semantic resolution. Rebind the same goal before
            // dispatch, never retry an open after the service may have performed it.
            repeat(2) {
                val (from,item) = locate(screen,name)
                check()
                if (PageContinuity.sameBrowse(io(JSONObject().put("browse","read")), from.raw)) {
                    screen = move(from,"open",item.ref)
                    return from
                }
                screen = stable()
                if (screen.data.opt("window") != from.data.opt("window") ||
                    screen.entries.none { entry -> from.entries.any { it.label == entry.label } })
                    throw Incomplete("列表已切换，未打开新的页面。")
            }
            throw Incomplete("列表仍在变化，未点击过期条目。")
        }
        for (step in plan.via) enter(step)
        if (plan.targets.isEmpty()) {
            for (step in plan.inside) enter(step)
            readDetail(screen,(plan.via+plan.inside).lastOrNull() ?: plan.app)
            return
        }
        for (target in plan.targets) {
            val stack = mutableListOf<View>()
            stack.add(enter(target))
            for (step in plan.inside) stack.add(enter(step))
            screen = readDetail(screen,target)
            for (parent in stack.asReversed()) {
                screen = move(screen,"back",-1)
                val anchors = parent.entries.map { it.label }.toSet()
                if (screen.entries.none { it.label in anchors }) {
                    // Some applications recreate the list at its beginning.
                    screen = pages(screen,true) { v -> v.entries.any { it.label in anchors } }
                    if (screen.entries.none { it.label in anchors }) throw Incomplete("返回后未能确认原列表。")
                }
            }
        }
    }
}
