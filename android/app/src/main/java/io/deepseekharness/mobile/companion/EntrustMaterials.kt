package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Freeze search inputs before the first screen or retrieved document can influence the model. */
internal object EntrustMaterials {
    fun requests(input: JSONArray, user: String): JSONArray {
        require(input.length() in 1..6)
        val seen = mutableSetOf<Pair<String,String>>()
        val result = JSONArray()
        for (i in 0 until input.length()) {
            val item = input.getJSONObject(i)
            val channel = item.getString("channel")
            val quote = item.getString("quote").trim()
            require(channel in EntrustResearch.channels && quote.length in 2..240 &&
                user.contains(quote) && !CompanionStore.sensitive(quote))
            val alternative = item.optString("alternative").trim().takeIf {
                it.length in 2 until quote.length && quote.contains(it) && !CompanionStore.sensitive(it)
            }
            if (seen.add(channel to quote)) result.put(JSONObject().put("channel",channel)
                .put("quote",quote).put("alternative",alternative))
        }
        return result
    }

    fun enabled(app: Context,requests: JSONArray) = (0 until requests.length()).all {
        EntrustResearch(requests.getJSONObject(it).getString("channel")) { _,_ -> }.enabled(app)
    }

    /** Each authorized request gets its own retry budget. Never expand a query from retrieved data. */
    fun gather(requests: JSONArray,guard: () -> Unit,preferAlternative: (Int) -> Boolean = { false },
               query: (String,String,Int) -> JSONArray): JSONArray {
        val results = JSONArray()
        for (i in 0 until requests.length()) {
            val request = requests.getJSONObject(i)
            val channel = request.getString("channel")
            val quote = request.getString("quote")
            val alternate = request.optString("alternative").takeIf { it.length >= 2 && quote.contains(it) }
            val reverse = alternate != null && preferAlternative(i)
            val first = if (reverse) requireNotNull(alternate) else quote
            val second = if (reverse) quote else alternate
            var rows = JSONArray()
            var used = quote
            var unavailable = false
            for (attempt in 0..1) {
                guard()
                used = if (attempt == 0) first else second ?: first
                try {
                    rows = query(channel,used,i)
                    unavailable = false
                } catch (e: InterruptedException) { throw e }
                catch (_: Exception) { unavailable = true }
                guard()
                if (rows.length() > 0 || !unavailable && alternate == null) break
            }
            results.put(JSONObject().put("channel",channel).put("quote",quote).put("query",used)
                .put("unavailable",unavailable).put("hits",rows))
        }
        return results
    }

    fun collect(app: Context,requests: JSONArray,guard: () -> Unit): JSONArray = collect(app,requests,null,guard)

    fun collect(app: Context,requests: JSONArray,experience: EntrustExperience?,guard: () -> Unit): JSONArray {
        val tools = WhaleNativeToolRegistry(app)
        val alternatives = (0 until requests.length()).map { i ->
            val item = requests.getJSONObject(i)
            experience?.choice("lookup",item.getString("channel")+item.getString("quote"),item.optString("alternative"))
        }
        val results = gather(requests,{ guard(); check(enabled(app,requests)) },{
            i -> alternatives[i]?.let { experience?.prefer(it) } == true
        }) { channel,query,i ->
            val scope = EntrustResearch(channel) { _,_ -> }
            val name = if (channel == "web") "whale_web_search" else "whale_recall"
            val args = JSONObject().put("query",query).put("limit",4)
            if (channel != "web") args.put("scope",channel)
            val raw = args.toString()
            check(scope.enabled(app) && scope.accepts(name,raw))
            val result = tools.execute(name,raw)
            check(result.ok)
            scope.observe(result)
            val hits = if (scope.delivery("ok") == null) JSONArray() else when(channel) {
                "web" -> scope.snapshot()
                "knowledge" -> JSONObject(result.payload).getJSONArray("knowledge")
                else -> JSONObject(result.payload).getJSONArray("memories")
            }
            val rows = JSONArray()
            for (j in 0 until minOf(4,hits.length())) {
                val hit = hits.getJSONObject(j)
                val text = hit.optString("snippet").ifBlank { hit.optString("text") }.ifBlank { hit.optString("title") }
                val title = hit.optString("title").take(100)
                if (text.isBlank() || CompanionStore.sensitive(title+text) || hit.optString("id").isBlank() && channel != "web") continue
                val row = JSONObject().put("title",title).put("text",text.take(480))
                    .put("source","r$i.$j")
                if (channel == "web") row.put("url",hit.getString("url"))
                rows.put(row)
            }
            rows
        }
        for (i in alternatives.indices) {
            val choice = alternatives[i] ?: continue
            val result = results.getJSONObject(i)
            if (result.getString("query") != result.getString("quote")) {
                experience?.record(choice,when {
                    result.optBoolean("unavailable") -> "source_unavailable"
                    result.getJSONArray("hits").length() == 0 -> "empty"
                    else -> ""
                })
            } else if (experience?.prefer(choice) == true) {
                // The preferred query fell through to the original question.
                experience.record(choice,"fallback")
            }
        }
        return results
    }

    fun missing(results: JSONArray) = JSONArray((0 until results.length()).mapNotNull { i ->
        val result = results.getJSONObject(i)
        result.getString("quote").takeIf { result.getJSONArray("hits").length() == 0 }
    })

    fun values(results: JSONArray): Map<String,String> = buildMap {
        for (i in 0 until results.length()) {
            val hits = results.getJSONObject(i).getJSONArray("hits")
            for (j in 0 until hits.length()) {
                val hit = hits.getJSONObject(j)
                put(hit.getString("source"),hit.getString("text"))
            }
        }
    }

    /** Resolve all references before persisting any part of a multi-field draft. */
    fun organize(parts: JSONArray,values: Map<String,String>): JSONArray {
        require(parts.length() in 1..24)
        val rows = JSONArray()
        val labels = mutableSetOf<String>()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            val label = part.getString("label").trim()
            val source = part.optString("source")
            val text = part.optString("text")
            require(label.length in 1..60 && labels.add(label) && (source.isNotBlank() xor text.isNotBlank()))
            val value = if (source.isBlank()) text else values.getValue(source)
            require(value.length in 1..512 && !CompanionStore.sensitive(label+value))
            rows.put(JSONObject().put("label",label).put("value",value).put("source","d$i"))
        }
        return rows
    }

    fun draft(rows: JSONArray) = (0 until rows.length()).joinToString("\n") {
        val part = rows.getJSONObject(it)
        part.getString("label")+" · "+part.getString("value")
    }
}
