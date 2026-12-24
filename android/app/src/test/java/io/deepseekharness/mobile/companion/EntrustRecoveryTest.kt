package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustRecoveryTest {
    private fun field(label: String,value: String) = JSONObject().put("kind","field")
        .put("label",label).put("value",value).put("class","edit").put("path",label)
    private fun page(vararg fields: JSONObject) = JSONObject().put("packageName","app.example").put("window",2)
        .put("items",JSONArray(fields.toList()))

    @Test fun aReusedFieldMustNotFollowAnotherRecordOrDisplay() {
        fun record(who:String,timer:String) = page(field("备注",""),field("联系人",who).put("kind","text"),
            field("时间",timer).put("kind","text"))
        val first = record("甲","12:00:01")
        fun match(next:JSONObject) = EntrustRecovery.bind(first,next,mapOf(0 to "内容"),0)
        assertEquals(mapOf(0 to 0),match(record("甲","12:00:02")))
        assertNull(match(record("乙","12:00:01")))
        assertNull(match(record("甲","12:00:01").put("display",2)))
        assertNull(match(record("甲","12:00:01").put("session","new")))
    }

    @Test fun reorderRequiresUniqueUnchangedTargets() {
        val before = page(field("甲",""),field("乙",""))
        val current = page(field("乙",""),field("甲","一"))
        val targets = linkedMapOf(0 to "一",1 to "二")
        assertEquals(mapOf(0 to 1,1 to 0),EntrustRecovery.bind(before,current,targets,1))
        current.getJSONArray("items").getJSONObject(0).put("value","用户改的")
        assertNull(EntrustRecovery.bind(before,current,targets,1))
        assertNull(EntrustRecovery.bind(before,page(field("甲","一"),field("乙",""),field("乙","")),targets,1))
        assertNull(EntrustRecovery.bind(before,page(field("甲","一"),field("乙","")).put("window",3),targets,1))
    }

    @Test fun crashBetweenWriteAndReadReconcilesWithoutReplaying() {
        val row = JSONObject().put("id","x").put("state","open").put("formApps",JSONArray().put("甲"))
        fun load() = EntrustExecution("x",row) { row.put("execution",JSONObject(it.toString())); true }
        val a = load()
        assertTrue(a.begin())
        try { a.beforeWrite(EntrustRecovery.mark(page(field("摘要","")),0,"交付内容","甲")) }
        finally { a.release() }
        val now = System.currentTimeMillis()
        assertNotNull(EntrustRecovery.resumeToken(row,now))
        assertNull(EntrustRecovery.resumeToken(row,now+1000000L))
        assertFalse(row.toString().contains("交付内容"))
        val b = load()
        assertTrue(b.begin(true))
        try {
            assertNull(EntrustRecovery.resumeToken(row,now))
            assertEquals(0,b.reconcile(page(field("摘要","其他"))).length())
            assertTrue(b.uncertain)
            assertEquals(1,b.reconcile(page(field("摘要","交付内容"))).length())
            assertFalse(b.uncertain)
            b.finish(null)
            assertNull(EntrustRecovery.resumeToken(row,System.currentTimeMillis()))
        } finally { b.release() }
    }

    @Test fun retriesOnlyMissingSourcesAndNeverSearchesScreenText() {
        val inputs = JSONArray().put(JSONObject().put("quote","会场地址").put("channel","knowledge"))
            .put(JSONObject().put("quote","展览开放时间").put("alternative","开放时间").put("channel","web"))
            .put(JSONObject().put("quote","出行偏好").put("alternative","未经允许").put("channel","memory"))
        val requests = EntrustMaterials.requests(inputs,"会场地址、展览开放时间和出行偏好")
        val calls = mutableListOf<String>()
        val rows = EntrustMaterials.gather(requests,{}) { _,q,_ ->
            calls.add(q)
            when(q) {
                "会场地址","开放时间" -> JSONArray().put(JSONObject().put("text","已核实"))
                else -> JSONArray()
            }
        }
        assertEquals(listOf("会场地址","展览开放时间","开放时间","出行偏好"),calls)
        assertEquals("出行偏好",EntrustMaterials.missing(rows).getString(0))
    }
}
