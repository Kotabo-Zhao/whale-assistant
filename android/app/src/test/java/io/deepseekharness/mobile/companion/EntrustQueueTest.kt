package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustQueueTest {
    private val device = EntrustQueue.Conditions(true,true)
    private fun item(id: String,due: Long = 0) = JSONObject().put("id",id).put("state","open")
        .put("title",id).put("session","work").put("due",due).put("work",JSONObject().put("state","pending"))
    private fun after(i: Int,mode: String = "ready") = JSONObject().put("after",
        JSONArray().put(JSONObject().put("entry",i).put("when",mode).put("quote","等报价")))
    private fun bind(rows: List<JSONObject>,vararg plans: JSONObject) =
        EntrustQueue.bind(JSONArray(plans.toList()),rows,rows,emptyList(),"等报价，充电时整理")

    @Test fun deadlinePropagatesAndBlockedChainYieldsUntilEvidenceArrives() {
        val source = item("报价")
        val summary = item("比价")
        val rows = listOf(source,summary,item("采购建议",120),item("周报",150))
        bind(rows,JSONObject().put("chargingQuote","充电时"),after(0),after(1),JSONObject())
        val idle = EntrustQueue.order(rows,100,device.copy(charging=false))
        assertEquals("周报",idle.first().row.getString("id"))
        val charged = EntrustQueue.order(rows,100,device)
        assertSame(source,charged.first().row)
        assertEquals(120L,charged.first().due)
        source.getJSONObject("work").put("state","ready").put("text","两份报价").put("token","v1")
        val turn = EntrustQueue.order(rows,100,device).single { it.row === summary }
        assertNull(turn.wait)
        assertEquals("两份报价",turn.inputs.getJSONObject(0).getString("material"))
        source.put("state","cancel")
        assertNotNull(EntrustQueue.order(rows,100,device).single { it.row === summary }.wait)
    }

    @Test fun doneBarrierDoesNotShareDraftOrAcceptAnotherSession() {
        val parent = item("签收")
        val child = item("回访")
        val rows = listOf(parent,child)
        bind(rows,JSONObject(),after(0,"done"))
        parent.getJSONObject("work").put("state","ready").put("text","草稿")
        fun turn() = EntrustQueue.order(rows,10,device).single { it.row === child }
        assertNotNull(turn().wait)
        parent.put("state","done").put("finalDraft","私人资料")
        assertNull(turn().wait)
        assertFalse(turn().inputs.getJSONObject(0).has("material"))
        parent.put("session","other")
        assertNotNull(turn().wait)
    }

    @Test fun rejectsCyclesAndInventedConstraints() {
        val rows = listOf(item("a"),item("b"))
        assertTrue(runCatching { bind(rows,after(1),after(0)) }.isFailure)
        assertTrue(runCatching { bind(rows,JSONObject().put("urgentQuote","不存在"),JSONObject()) }.isFailure)
    }

    @Test fun retryAndNetworkConditionsDoNotConsumeOtherTurns() {
        val urgent = item("a").put("urgent",true).put("unmetered",true)
        val other = item("b",15)
        val rows = listOf(urgent,other)
        urgent.getJSONObject("work").put("retryAt",12)
        assertSame(other,EntrustQueue.order(rows,10,device).first().row)
        assertSame(other,EntrustQueue.order(rows,12,device.copy(unmetered=false)).first().row)
        assertSame(urgent,EntrustQueue.order(rows,12,device).first().row)
        assertSame(other,EntrustQueue.order(rows,16,device).first().row)
    }
}
