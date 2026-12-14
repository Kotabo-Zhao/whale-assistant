package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeToolRouteTest {
    private fun schema(name: String) = JSONObject().put("function",JSONObject().put("name",name))
    private val registry = listOf("open","observe","alternative").associateWith(::schema)
    private val plan = JSONObject().put("action","chat").put("verifyQuote","展会安排")
        .put("candidates",JSONArray(listOf("open","observe")))
    private fun route() = checkNotNull(NativeToolRoute.parse(plan,"查看展会安排",registry,null))
    private fun page(editable: Boolean) = JSONObject().put("packageName","test.app").put("elements",
        JSONArray().put(JSONObject().put("e",editable).put("t","展会安排详情"))).toString()

    @Test fun onlyRegisteredCandidatesAreAddedWithoutChangingSharedSchemas() {
        val base = JSONArray().put(schema("observe"))
        val result = route().expand(base)
        assertEquals(1,base.length())
        assertEquals(2,result.length())
        assertEquals("open",result.getJSONObject(1).getJSONObject("function").getString("name"))
        plan.getJSONArray("candidates").put("unknown")
        assertNull(NativeToolRoute.parse(plan,"查看展会安排",registry,null))
    }

    @Test fun requiresActionAndIndependentNonEditableReadback() {
        val route = route()
        assertNull(route.observe("observe",false,true,page(false)))
        route.observe("open",true,true,"{}")
        assertNull(route.observe("observe",false,true,page(true)))
        assertNull(route.observe("observe",false,false,page(false))?.takeIf { it.startsWith("已从") })
        assertNull(route.observe("observe",false,true,plan.toString()))
        assertNotNull(route.observe("observe",false,true,page(false)))
        route.observe("another",true,true,"{}")
        assertNull(route.observe("observe",false,true,page(false)))
    }

    @Test fun directoryMemoIsScopedToOnePlanAndInvalidatedByMutations() {
        val directory = NativeToolRoute.Directory()
        var reads = 0
        fun lookup(ok: Boolean) = directory.get("catalog","{}") {
            reads++
            WhaleNativeToolRegistry.ToolOutcome("directory","",ok,"{}")
        }
        lookup(false)
        lookup(true)
        lookup(true)
        assertEquals(2,reads)
        directory.clear()
        lookup(true)
        assertEquals(3,reads)
    }

    @Test fun foregroundGoalUsesOnlyNominatedSchemasAndStopsAfterIndependentEvidence() {
        val tools = registry + ("whale_phone_ui_tree" to schema("whale_phone_ui_tree"))
        val request = plan.put("displayOnly",true).put("intentQuote","查看")
            .put("candidates",JSONArray(listOf("open","whale_phone_ui_tree")))
        val route = checkNotNull(NativeToolRoute.parse(request,"查看展会安排",tools,null))
        assertTrue(route.focused)
        assertFalse(route.accepts("alternative"))
        assertEquals(2,route.expand(JSONArray().put(schema("alternative"))).length())
        route.observe("open",true,true,"{}")
        assertNull(route.terminal())
        route.observe("whale_phone_ui_tree",false,true,page(true))
        assertNull(route.terminal())
        route.observe("whale_phone_ui_tree",false,true,page(false))
        assertNotNull(route.terminal())
        assertFalse(checkNotNull(NativeToolRoute.parse(request,"查看另一页",tools,null)).focused)
    }

    @Test fun repeatedVerificationFailureEndsWithoutLearning() {
        val tools = registry + ("whale_phone_ui_tree" to schema("whale_phone_ui_tree"))
        val request = plan.put("displayOnly",true).put("intentQuote","查看")
            .put("candidates",JSONArray(listOf("open","whale_phone_ui_tree")))
        val route = checkNotNull(NativeToolRoute.parse(request,"查看展会安排",tools,null))
        route.observe("open",true,true,"{}")
        repeat(2) { route.observe("whale_phone_ui_tree",false,false,"{}") }
        assertTrue(route.terminal()!!.contains("未能核实"))
        route.finish()
    }
}
