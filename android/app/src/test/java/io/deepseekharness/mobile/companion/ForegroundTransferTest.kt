package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ForegroundTransferTest {
    private val message = "用浏览器翻阅资料，在甲中新建文稿"
    private val decision = JSONObject().put("browserQuote","用浏览器翻阅").put("localCreateQuote","在甲中新建文稿")
        .put("searchUrl","https://example.org/search?term={query}")
    private val web = JSONArray().put(JSONObject().put("channel","web").put("quote","资料"))
    private val destination = JSONArray().put("甲")
    private fun plan() = ForegroundTransfer.plan(decision,message,web,destination)

    @Test fun inputAndOutputAreIndependent() {
        val both = checkNotNull(plan())
        assertTrue(both.has("pages"))
        assertEquals("甲",both.getString("target"))
        assertFalse(checkNotNull(ForegroundTransfer.plan(decision,message,web,JSONArray())).has("target"))
        assertFalse(checkNotNull(ForegroundTransfer.plan(decision,message,JSONArray(),destination)).has("pages"))
        assertNull(ForegroundTransfer.plan(decision,message,JSONArray(),JSONArray().put("乙")))
    }

    @Test fun rejectsUnboundQuotesAndInvalidTemplates() {
        for (template in listOf("http://example.org/?q={query}","https://user@example.org/?q={query}",
            "https://example.org/?extra=data&q={query}","https://127.0.0.1/?q={query}")) {
            decision.put("searchUrl",template)
            assertFalse(checkNotNull(plan()).has("pages"))
        }
        decision.put("localCreateQuote","甲")
        assertNull(plan())
    }

    @Test fun overlappingScreensKeepOnlyFreshNonEditableEvidence() {
        val nodes = JSONArray().put(JSONObject().put("t","前一屏内容"))
            .put(JSONObject().put("t","输入框内容").put("e",true))
            .put(JSONObject().put("t","新出现的段落")).put(JSONObject().put("t","新出现的段落"))
        val page = JSONObject().put("elements",nodes)
        assertEquals(listOf("新出现的段落"),ForegroundTransfer.fresh(page,setOf("前一屏内容")))
        assertTrue(ForegroundTransfer.fresh(page,setOf("前一屏内容","新出现的段落")).isEmpty())
    }
}
