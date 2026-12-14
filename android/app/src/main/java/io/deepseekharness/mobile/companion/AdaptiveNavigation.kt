package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject

internal class AdaptiveNavigation(
    private val snapshot: () -> String?,
    private val select: (String,Int) -> Boolean,
    private val resolve: (List<String>,List<String>,List<String>) -> List<Int>,
    private val checkActive: () -> Unit,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    data class Screen(val raw: String, val labels: List<String>, val selected: Set<Int>)
    private fun stable(expected: String? = null): Screen? {
        var previous: String? = null
        repeat(12) { attempt ->
            checkActive()
            if (attempt > 0) pause(minOf(320L, 70L * attempt))
            checkActive()
            val raw = snapshot()
            if (raw != null && raw == previous) {
                val items = JSONObject(raw).getJSONArray("items")
                val labels = (0 until items.length()).map { items.getJSONObject(it).getString("label") }
                val active = labels.indices.filter { items.getJSONObject(it).getBoolean("selected") }.toSet()
                if (expected == null || active.any { labels[it] == expected }) return Screen(raw,labels,active)
            }
            previous = raw
        }
        return null
    }

    fun follow(goals: List<String>, verified: MutableList<String>,
               observed: (String,String) -> Unit = { _,_ -> }): Boolean {
        require(goals.size in 1..8)
        var screen = stable() ?: return false
        var plan = emptyList<String>()
        val failed = mutableListOf<String>()
        var repairs = 0
        for (index in goals.indices) {
            while (true) {
                checkActive()
                if (plan.isEmpty() || screen.labels.count { it == plan.first() } != 1) {
                    val refs = resolve(goals.drop(index),screen.labels,failed.toList())
                    if (refs.isEmpty() || refs.size > goals.size-index || refs.any { it !in screen.labels.indices }) return false
                    plan = refs.map { screen.labels[it] }
                }
                val target = plan.first()
                val ref = screen.labels.indices.singleOrNull { screen.labels[it] == target } ?: return false
                checkActive()
                val current = snapshot()
                if (current == screen.raw) {
                    if (ref in screen.selected || select(screen.raw,ref)) {
                        val next = stable(target)
                        if (next != null) {
                            checkActive()
                            observed(target,next.raw)
                            verified.add(target)
                            plan = plan.drop(1)
                            screen = next
                            failed.clear()
                            break
                        }
                    }
                    failed.add(target)
                }
                // Never repeat an unconfirmed tap on the same unchanged screen.
                if (++repairs > 2) return false
                val fresh = stable() ?: return false
                if (fresh.raw == screen.raw && target in failed) return false
                screen = fresh
                plan = emptyList()
            }
        }
        return true
    }

    companion object {
        fun parseSteps(decision: JSONObject, user: String): List<Pair<String,String>> {
            val rows = decision.getJSONArray("steps")
            require(rows.length() in 1..8)
            return (0 until rows.length()).map {
                val row = rows.getJSONObject(it)
                val app = row.getString("appQuote")
                val goal = row.getString("goalQuote")
                require(app.length in 1..60 && goal.length in 1..100 && user.contains(app) && user.contains(goal))
                app to goal
            }
        }

        fun refs(values: JSONArray) = (0 until values.length()).map { values.get(it) as Int }
    }
}

/** A lost secondary display must never turn a background action into a foreground one. */
internal enum class NavigationDisplay {
    MAIN, VIRTUAL, STOP;

    companion object {
        fun choose(mode: String, targets: Set<String>, before: JSONObject?, now: JSONObject?): NavigationDisplay {
            if (targets.isEmpty() || mode !in setOf("auto","main","virtual")) return STOP
            val affected = listOfNotNull(before,now).any { it.optString("packageName") in targets }
            if (!affected && mode != "virtual") return MAIN
            if (mode == "main" || targets.size != 1 || before == null || now == null) return STOP
            if (!listOf(before,now).all {
                it.optBoolean("active") && !it.optBoolean("stopping") && !it.optBoolean("starting") &&
                    it.optInt("displayId") > 0 && it.optString("packageName") == targets.single() &&
                    it.optString("sessionId").isNotBlank()
            }) return STOP
            return if (before.getInt("displayId") == now.getInt("displayId") &&
                before.getString("sessionId") == now.getString("sessionId")) VIRTUAL else STOP
        }
    }
}
