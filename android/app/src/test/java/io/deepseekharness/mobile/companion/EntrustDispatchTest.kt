package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustDispatchTest {
    private val question = "查阅甲应用的订单，再看乙应用的发票"
    private fun route(app: String,tab: String) = JSONObject().put("action","inspect")
        .put("quote",app+"的"+tab).put("steps",JSONArray().put(JSONObject()
            .put("appQuote",app).put("goalQuote",tab))).put("saveQuote","订单")
    private fun plan() = JSONObject().put("delivery","observations").put("operations",JSONArray()
        .put(route("甲应用","订单")).put(route("乙应用","发票")))
    private fun record() = JSONObject().put("source",question)
    private fun result(value: String) = JSONObject().put("checkedAt",100).put("report",value)

    @Test fun validatedAppStepsResumeAtFirstUnverifiedTarget() {
        val row = record()
        EntrustDispatch.bind(plan(),row,question) { it+"-package" }
        val job = JSONObject()
        val first = EntrustDispatch.next(row,job)!!
        assertEquals("virtual",EntrustOperations.scope(first))
        assertFalse(first.getJSONObject("watch").getJSONObject("plan").has("saveQuote"))
        EntrustDispatch.checkpoint(job,0,result("已发货"))
        val restored = JSONObject(job.toString())
        val next = EntrustDispatch.next(row,restored)!!
        assertEquals("乙应用-package",next.getJSONObject("watch").getJSONObject("packages").getString("乙应用"))
        assertTrue(runCatching { EntrustDispatch.delivery(row,restored) }.isFailure)
        assertTrue(runCatching { EntrustDispatch.checkpoint(restored,0,result("重复")) }.isFailure)
        assertTrue(runCatching { EntrustDispatch.checkpoint(restored,1,result("")) }.isFailure)
        EntrustDispatch.checkpoint(restored,1,result("已开票"))
        assertNull(EntrustDispatch.next(row,restored))
        assertTrue(EntrustDispatch.delivery(row,restored).contains("乙应用 · 已开票"))
        assertFalse(EntrustDispatch.offline(row))
    }

    @Test fun rejectsUnknownAppInjectedStepsAndUnscopedActions() {
        assertTrue(runCatching { EntrustDispatch.bind(plan(),record(),question) { null } }.isFailure)
        val outside = plan()
        outside.getJSONArray("operations").getJSONObject(0).put("quote","订单")
        assertTrue(runCatching { EntrustDispatch.bind(outside,record(),question) { it } }.isFailure)
        val write = plan()
        write.getJSONArray("operations").getJSONObject(1).put("action","execute")
        val row = record()
        assertTrue(runCatching { EntrustDispatch.bind(write,row,question) { it } }.isFailure)
        assertFalse(row.has("operations"))
    }
}
