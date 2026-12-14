package io.deepseekharness.mobile.companion

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

/** Opt-in. Uses the configured provider and leaves a synthetic export in Downloads. */
class EntrustLiveTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun field() {
        org.junit.Assume.assumeTrue(app.packageName.endsWith(".missionlab") &&
            InstrumentationRegistry.getArguments().getString("liveEntrust") == "true")
        val session="field-"+java.util.UUID.randomUUID().toString()
        val prefs=app.getSharedPreferences("whale_entrust_v1",0)
        fun rows()=org.json.JSONArray(prefs.getString(session,"[]"))
        fun ask(line:String):String {
            val result=WhaleNativeAgentEngine(app).entrust(session,line,"",emptyList(),WhaleNativeAgentEngine.RunControl())
            return checkNotNull(result).reply
        }
        try {
            val line="后天上午九点开始志愿者培训，持续两个小时。场地在松风礼堂。报名18人，每人材料费35元，另需场租400元，经费上限1100元。你全程替我跟进，核算开销，准备协调提纲和物料清单。"
            val reply=ask(line)
            check(rows().length()==1 && reply.contains("1030") && rows().getJSONObject(0).optInt("minutes")==120) { reply }
            val clash=ask("后天10:20还有场半小时的公益讲座彩排，帮我也盯一下，准备好主持词。")
            check(clash.contains("同一时间") && rows().length()==2) { clash }
            val moved=ask("公益讲座彩排帮我调到后天十一点整。")
            check(!moved.contains("同一时间") && rows().getJSONObject(1).getJSONArray("updates").length()==1) { moved }
            val changed=ask("志愿者培训追加了4名学员，现在总共22人，场租谈到了350元，其他条件照旧。帮我更新整套材料，重新核算开销。")
            check(changed.contains("1120") && changed.contains("超出上限 20")) { changed }
            val row=rows().getJSONObject(0)
            check(row.getJSONArray("updates").length()==1 && row.getString("source")==line)
            val file=EntrustTimeline.export(app,org.json.JSONObject().put("session",session).put("id",row.getString("id")).put("version",1))
            check(file.getString("fileName").isNotBlank())
        } finally {
            val saved=rows()
            for(i in 0 until saved.length()) CompanionReminder(app).remove(saved.getJSONObject(i).getString("id"))
            prefs.edit().remove(session).commit()
        }
    }
}
