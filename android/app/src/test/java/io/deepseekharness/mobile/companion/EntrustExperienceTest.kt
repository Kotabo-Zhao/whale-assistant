package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustExperienceTest {
    private val key = EntrustExperience.Choice("layout","entry")
    private val now = 10000000000L
    private fun event(id: String,delta: Long,reason: String = "") =
        EntrustExperience.event(id,key,reason,now-delta)
    private val proven = listOf(event("a",1000),event("b",2000))
    private val good = EntrustExperience.score(proven,key,now)
    private val cold = EntrustExperience.score(emptyList(),key,now)

    @Test fun separateTasksRequiredAndRecentFailureSuppressesAnOldPath() {
        assertFalse(EntrustExperience.score(listOf(event("a",1000),event("a",2000)),key,now).trusted)
        assertTrue(good.trusted)
        val failed = EntrustExperience.score(proven + event("c",0,"field_changed"),key,now)
        assertFalse(failed.trusted)
        assertEquals("field_changed",failed.reason)
        assertFalse(EntrustExperience.score(proven,key,now+91L*86400000L).trusted)
        assertFalse(EntrustExperience.score(proven,EntrustExperience.Choice("other","entry"),now).trusted)
    }

    @Test fun ambiguousMappingsNeverFillAndConflictingOrdersFallBack() {
        val keys = listOf("a" to 1,"b" to 1,"b" to 2)
        assertEquals(mapOf("a" to 1,"b" to 2),EntrustExperience.uniqueMappings(keys,listOf(good,cold,good)))
        assertTrue(EntrustExperience.uniqueMappings(keys,listOf(good,good,good)).isEmpty())
        assertEquals(listOf(1,0),EntrustExperience.preferredOrder(listOf(cold,good,good,cold),2))
        assertNull(EntrustExperience.preferredOrder(listOf(good,good,good,cold),2))
    }

    @Test fun onlyConfirmedCurrentPreferencesAndVerifiedFieldValuesContribute() {
        val profile = JSONArray().put(JSONObject().put("field","communication").put("state","confirmed").put("value","简洁"))
            .put(JSONObject().put("field","routine").put("state","pending").put("value","下午"))
            .put(JSONObject().put("field","location").put("state","confirmed").put("value","某地"))
        assertEquals(1,EntrustExperience.preferences(profile).length())
        val parts = JSONArray().put(JSONObject().put("value","甲")).put(JSONObject().put("value","乙"))
        assertNull(EntrustExperience.approvedLayout(parts,listOf("甲","甲")))
        assertNull(EntrustExperience.approvedLayout(parts,listOf("甲","丙")))
        assertEquals("乙",EntrustExperience.approvedLayout(parts,listOf("乙","甲"))!!.getJSONObject(0).getString("value"))
    }

    @Test fun triedAlternativeFallsBackToAuthorizedOriginalIfNoLongerUseful() {
        val items = JSONArray().put(JSONObject().put("channel","knowledge").put("quote","活动场地").put("alternative","场地"))
        val calls = mutableListOf<String>()
        EntrustMaterials.gather(items,{},{ true }) { _,query,_ -> calls.add(query); JSONArray() }
        assertEquals(listOf("场地","活动场地"),calls)
    }
}
