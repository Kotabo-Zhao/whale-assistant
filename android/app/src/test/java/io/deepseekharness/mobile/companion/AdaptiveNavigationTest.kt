package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdaptiveNavigationTest {
    private fun view(labels:List<String>, selected:String) = JSONObject().put("items",
        org.json.JSONArray(labels.map { JSONObject().put("label",it).put("selected",it==selected) })).toString()

    @Test fun rebindsAfterReorderAndRechecksEachStep() {
        var labels = listOf("A","B","C")
        var active = "A"
        val clicks = mutableListOf<String>()
        var plans = 0
        val runner = AdaptiveNavigation({view(labels,active)}, { _,ref ->
            active = labels[ref]
            clicks.add(active)
            true
        }, { goals,seen,_ ->
            if (++plans == 1) labels = labels.reversed()
            goals.map { seen.indexOf(it) }
        }, {}, {})
        val result = mutableListOf<String>()
        assertTrue(runner.follow(listOf("B","C"),result))
        assertEquals(listOf("B","C"),clicks)
        assertEquals(clicks,result)
        assertEquals(2,plans)
    }

    @Test fun noSuccessOrReplayFromClickReturnAlone() {
        var count = 0
        val result = mutableListOf<String>()
        val runner = AdaptiveNavigation({view(listOf("A","B"),"A")},{_,_-> count++;true},
            {_,_,_->listOf(1)}, {}, {})
        assertFalse(runner.follow(listOf("B"),result))
        assertEquals(1,count)
        assertTrue(result.isEmpty())
    }

    @Test fun virtualRouteMustNotMigrateToMainWhenItsSessionChanges() {
        val apps = setOf("app.test")
        fun state(id: String) = JSONObject().put("packageName","app.test").put("active",true)
            .put("sessionId",id).put("displayId",11)
        assertEquals(NavigationDisplay.VIRTUAL, NavigationDisplay.choose("auto",apps,state("a"),state("a")))
        assertEquals(NavigationDisplay.STOP, NavigationDisplay.choose("auto",apps,state("a"),null))
        assertEquals(NavigationDisplay.STOP, NavigationDisplay.choose("auto",apps,state("a"),state("b")))
        assertEquals(NavigationDisplay.STOP, NavigationDisplay.choose("virtual",apps,null,null))
        assertEquals(NavigationDisplay.MAIN, NavigationDisplay.choose("auto",apps,null,null))
        assertEquals(NavigationDisplay.STOP, NavigationDisplay.choose("virtual",apps,state("a"),state("a").put("displayId",0)))
    }
}
