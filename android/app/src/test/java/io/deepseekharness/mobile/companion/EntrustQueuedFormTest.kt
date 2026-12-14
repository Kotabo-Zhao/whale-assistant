package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustQueuedFormTest {
    private fun item(kind: String,label: String,value: String) = JSONObject().put("kind",kind)
        .put("value",value).put("label",label).put("id",label).put("class",kind).put("path",label)
    private fun page(text: String,receipt: Boolean = false) = JSONObject().put("packageName","calendar.app")
        .put("display",4).put("session","screen").put("window",7).put("seal","page"+text)
        .put("items",if (receipt) JSONArray().put(item("text","",text)) else
            JSONArray().put(item("field","地点",text)).put(item("button","","保存")))
    private val field = JSONObject().put("label","地点").put("mode","replace").put("value","东厅")
    private val form = JSONObject().put("app","日历").put("fields",JSONArray().put(field)).put("commit","保存")

    @Test fun onlyBoundInputsAndVerifiedPriorReadsCanBeTransferred() {
        val raw = JSONObject().put("appQuote","日历").put("fields",JSONArray().put(JSONObject()
            .put("fieldQuote","地点").put("mode","fill").put("observation",0).put("transferQuote","填入查阅结果")))
        val prior = JSONArray().put(JSONObject().put("deviceReader","whale_device_status"))
        val quote = "在日历的地点填入查阅结果"
        val frozen = EntrustQueuedForm.freeze(raw,quote,prior)
        val job = JSONObject().put("observations",JSONArray().put(JSONObject().put("report","东厅")))
        val source = frozen.getJSONArray("fields").getJSONObject(0)
        assertEquals("东厅",EntrustQueuedForm.target(page(""),source,job).second)
        assertTrue(runCatching { EntrustQueuedForm.target(page("西厅"),source,job) }.isFailure)
        assertTrue(runCatching { EntrustQueuedForm.freeze(raw,quote,JSONArray()) }.isFailure)
        assertTrue(runCatching { EntrustQueuedForm.freeze(raw.put("commitQuote","发送"),quote,prior) }.isFailure)
    }

    @Test fun rejectedWriteRetriesThenApprovalResumesWithoutReplay() {
        var current = page("西厅")
        val job = JSONObject()
        var writes = 0
        var clicks = 0
        var approval: JSONObject? = null
        fun run(revision: Long) = EntrustQueuedForm.perform(form,job,revision,{ current },{ action,args ->
            if (action == "formWrite") {
                assertTrue(job.getJSONObject("formState").has("writing"))
                writes++
                if (writes == 2) current = page(args.getString("text"))
                JSONObject().put("accepted",writes == 2)
            } else {
                assertTrue(job.getJSONObject("formState").has("sent"))
                clicks++
                current = page("东厅",true)
                JSONObject().put("accepted",true)
            }
        },{}, { proof,_ -> approval = proof })
        assertNull(run(2))
        assertEquals(2,writes)
        assertEquals(0,clicks)
        job.getJSONObject("formState").put("approved",approval!!.put("created",System.currentTimeMillis()))
        assertTrue(runCatching { run(3) }.isFailure)
        assertEquals(0,clicks)
        assertNotNull(run(2))
        assertTrue(runCatching { run(2) }.isFailure)
        assertEquals(1,clicks)
        assertEquals(2,writes)
    }

    @Test fun lostWriteResponseReconcilesByReadbackAndNeverAppendsTwice() {
        field.put("mode","append")
        form.remove("commit")
        val job = JSONObject()
        var current = page("地点")
        var writes = 0
        fun run() = EntrustQueuedForm.perform(form,job,1,{ current },{ _,args ->
            writes++
            current = page(args.getString("text"))
            error("interrupted")
        },{}, { _,_ -> error("no submit") })
        assertTrue(runCatching { run() }.isFailure)
        assertNotNull(run())
        assertEquals(1,writes)
        assertEquals("地点东厅",current.getJSONArray("items").getJSONObject(0).getString("value"))
    }
}
