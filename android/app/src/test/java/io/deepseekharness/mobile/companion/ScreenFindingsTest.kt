package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScreenFindingsTest {
    private val data = ScreenFindings("报价不超过500元，交期不超过4天，选报价最低").apply {
        record("测试","南风",listOf("报价 428元","交期 6天"))
        record("测试","云杉",listOf("报价 476元","交期 3天"))
        record("测试","远航",listOf("报价 515元","交期 2天"))
    }

    private val proposal = JSONObject("""{
        "complete":true,"picks":[[0,1],[0,1],[0,1]],"metrics":[
        {"op":"le","titleQuote":"报价","unit":"元","ruleQuote":"报价不超过500元","limit":"500",
         "refs":[0,0,0]},
        {"op":"le","titleQuote":"交期","unit":"天","ruleQuote":"交期不超过4天","limit":"4",
         "refs":[1,1,1]},
        {"op":"min","titleQuote":"报价","unit":"元","ruleQuote":"报价最低",
         "refs":[0,0,0]}]}""")

    @Test fun filtersBeforeRanking() {
        val answer = data.render(proposal)
        assertTrue(answer.lines().first().contains("云杉"))
        assertTrue(answer.contains("6天") && answer.contains("515元"))
    }

    @Test fun noWinnerWithMissingOrContradictoryEvidence() {
        val cells = proposal.getJSONArray("metrics").getJSONObject(0).getJSONArray("refs")
        cells.put(2,1)
        assertFalse(data.render(proposal).contains("最低"))
        cells.put(2,0)
        proposal.put("complete",false)
        assertFalse(data.render(proposal).contains("最低"))
    }

    @Test fun repeatedFieldsKeepAmountsOnDevice() {
        val answer = data.compare { _,input ->
            assertFalse(input.contains("428") || input.contains("476") || input.contains("515"))
            """{"complete":true,"rules":[{"field":0,"op":"le","quote":"报价不超过500元"},
                {"field":1,"op":"le","quote":"交期不超过4天"},{"field":0,"op":"min"}]}"""
        }
        assertTrue(answer.lines().first().contains("云杉"))
    }
}
