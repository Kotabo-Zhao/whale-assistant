package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntrustFormsTest {
    private fun page(kind: String,value: String,window: Int = 4) = JSONObject().put("packageName","app.a")
        .put("window",window).put("items",JSONArray().put(JSONObject().put("kind",kind).put("value",value)
            .put("path","/0/1").put("id","a").put("class","editable")))

    @Test fun failuresExplainWhichStepNeedsAttentionWithoutExposingInput() {
        val codes = listOf("FORM_PERMISSION","FORM_LOCKED","FORM_SCOPE","FORM_APP_DENIED","FORM_FOREGROUND",
            "FORM_TOO_LARGE","ACCESSIBILITY_SENSITIVE_WINDOW","ACCESSIBILITY_WINDOW_INCOMPLETE","FORM_UNSTABLE","VERIFY_WRITE")
        assertEquals(codes.size, codes.map(EntrustForms::failureMessage).distinct().size)
        assertTrue(EntrustForms.failureMessage("VERIFY_WRITE").contains("不会重复"))
        assertFalse(EntrustForms.failureMessage("private detail").contains("private"))
    }

    @Test fun restrictsAppsToCurrentRequest() {
        val apps = JSONArray().put("甲").put("乙")
        assertTrue(EntrustForms.authorized(apps,"把甲的内容填到乙"))
        assertFalse(EntrustForms.authorized(apps,"查看甲"))
        assertFalse(EntrustForms.authorized(JSONArray(),"查看甲"))
        assertTrue(EntrustForms.targetsAllowed(apps,JSONArray().put("乙")))
        assertFalse(EntrustForms.targetsAllowed(apps,JSONArray().put("丙")))
        val run = EntrustExecution("id",JSONObject().put("formApps",apps).put("writeApps",JSONArray().put("乙"))) { true }
        assertFalse(run.writable("甲"))
        assertTrue(run.writable("乙"))
    }

    @Test fun checksIdentityAndExactValueAfterEditing() {
        val before = page("field","old")
        val after = page("field","edited")
        assertTrue(EntrustForms.verified(before,after,0,"edited"))
        assertFalse(EntrustForms.verified(before,after,0,"edit"))
        assertFalse(EntrustForms.verified(before,page("field","edited",5),0,"edited"))
        after.getJSONArray("items").getJSONObject(0).put("path","/0/2")
        assertFalse(EntrustForms.verified(before,after,0,"edited"))
    }

    @Test fun stopsBeforeOverwritingDependentAutofill() {
        val original = page("field","")
        original.getJSONArray("items").put(page("field","").getJSONArray("items").getJSONObject(0).put("path","/0/2"))
        val target = linkedMapOf(0 to "北京",1 to "海淀")
        val after = JSONObject(original.toString())
        after.getJSONArray("items").getJSONObject(0).put("value","北京")
        assertTrue(EntrustForms.compatible(original,after,target,1))
        after.getJSONArray("items").getJSONObject(1).put("value","朝阳")
        assertFalse(EntrustForms.compatible(original,after,target,1))
        after.getJSONArray("items").getJSONObject(1).put("value","海淀")
        assertTrue(EntrustForms.compatible(original,after,target,2))
    }

    @Test fun requiresNewEvidenceAfterConfirmation() {
        val before = page("field","行程记录")
        assertFalse(EntrustForms.reflected(before,before))
        assertFalse(EntrustForms.reflected(before,page("text","已保存")))
        assertTrue(EntrustForms.reflected(before,page("text","行程记录")))
        before.getJSONArray("items").put(JSONObject().put("kind","text").put("value","行程记录"))
        assertFalse(EntrustForms.reflected(before,page("text","行程记录")))
    }
}
