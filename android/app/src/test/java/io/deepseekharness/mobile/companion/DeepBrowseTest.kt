package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeepBrowseTest {
    private fun screen(lines:List<String>, entry:String?, next:Boolean):String {
        val items = JSONArray()
        if (entry != null) items.put(JSONObject().put("kind","entry").put("ref",0).put("label",entry))
        if (next) items.put(JSONObject().put("kind","scroll").put("ref",1).put("forward",true).put("label",""))
        return JSONObject().put("window",1).put("lines",JSONArray(lines)).put("items",items).toString()
    }

    @Test fun readsOverlappingFramesAndChecksBack() {
        val screens=listOf(screen(listOf("a"),"a",true),screen(listOf("b"),"b",false),
            screen(listOf("left","shared"),null,true),screen(listOf("shared","right"),null,false))
        var index = 0
        val log = mutableListOf<String>()
        val runner=DeepBrowse({ request ->
            val op=request.getString("browse")
            if (op=="read") screens[index] else {
                assertEquals(screens[index],request.getString("expected"))
                log.add(op)
                index = if(op=="back") 1 else index+1
                "{}"
            }
        },{ _,_->null },{},pause = {})
        runner.run(DeepBrowse.Plan("app",emptyList(),listOf("b"),emptyList()))
        assertEquals(listOf("forward","open","forward","back"),log)
        assertEquals(listOf("left","shared","right"),runner.results.single().lines)
    }

    @Test fun rebindsARefThatChangedWhilePlanningWithoutOpeningTwice() {
        val before = screen(listOf("one"),"entry",false)
        val refreshed = JSONObject(before)
        refreshed.getJSONArray("items").getJSONObject(0).put("ref",7)
        val after = refreshed.toString()
        var reads = 0
        var opens = 0
        val runner = DeepBrowse({ request ->
            when {
                request.has("ref") -> {
                    assertEquals(7,request.getInt("ref"))
                    assertEquals(after,request.getString("expected"))
                    opens++
                    "{}"
                }
                opens > 0 -> screen(listOf("detail"),null,false)
                ++reads <= 2 -> before
                else -> after
            }
        },{_,_->null},{},pause = {})
        runner.run(DeepBrowse.Plan("app",listOf("entry"),emptyList(),emptyList()))
        assertEquals(1,opens)
        assertEquals(listOf("detail"),runner.results.single().lines)
    }

    @Test fun stopsOnRepeatedPageWithoutReplaying() {
        var actions = 0
        val runner=DeepBrowse({ request ->
            if (request.has("ref")) actions++
            screen(listOf("same"),null,true)
        },{_,_->null},{},pause = {})
        assertTrue(runCatching { runner.run(DeepBrowse.Plan("app",emptyList(),emptyList(),emptyList())) }
            .exceptionOrNull() is DeepBrowse.Incomplete)
        assertEquals(1,actions)
        assertTrue(runner.results.isEmpty())
    }

    @Test fun pinsOnlyOneScrollRegionAcrossPages() {
        var count = 0
        var down = false
        val runner = DeepBrowse({ request ->
            if (request.has("ref")) {
                assertEquals(1,request.getInt("ref"))
                down = true
                "{}"
            } else {
                val regions = JSONArray()
                for(i in 0..1) regions.put(JSONObject().put("kind","scroll").put("ref",i)
                    .put("label","pane-$i").put("forward",i==0 || !down)
                    .put("regionLines",JSONArray().put(if (i==0) "ignored" else if(down) "next" else "first")))
                JSONObject().put("items",regions).put("lines",JSONArray()).toString()
            }
        }, {_,_->null}, {}, chooseRegion = { count++; 1 }, pause = {})
        runner.run(DeepBrowse.Plan("app",emptyList(),emptyList(),emptyList()))
        assertEquals(listOf("first","next"),runner.results.single().lines)
        assertEquals(1,count)
    }
}
