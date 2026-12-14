package io.deepseekharness.mobile.companion

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.util.UUID

class EntrustDispatchDeviceTest {
    @Test fun schedulesNativeReadsAroundBlockedItem() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(app.packageName.endsWith(".missionlab"))
        val session = UUID.randomUUID().toString()
        val engine = EntrustEngine(app)
        val journal = app.getSharedPreferences("whale_entrust_v1",0)
        fun rows() = JSONArray(journal.getString(session,"[]"))
        fun task(title: String) = JSONObject().put("title",title).put("sourceQuote",title)
            .put("brief",title).put("checklist",title)
        fun read(title: String,scope: String) = task(title).put("delivery","observations")
            .put("operations",JSONArray().put(JSONObject().put("quote",title).put("action","read").put("scope",scope)))
        val first = task("完成设备充电")
        val later = read("充好后查看设备状态","status").put("after",JSONArray().put(
            JSONObject().put("entry",0).put("when","done").put("quote","充好后")))
        val now = read("现在查看电量","battery")
        val message = "完成设备充电，充好后查看设备状态，现在查看电量"
        fun work(i: Int) = rows().getJSONObject(i).also { EntrustWork.attach(app,it) }.getJSONObject("work")
        fun awaitRead(i: Int) {
            repeat(45) {
                val job = work(i)
                if (job.optString("state") == "ready") {
                    check(job.getString("text").contains("%"))
                    check(job.getJSONArray("receipt").getJSONObject(0).getLong("checkedAt") > 0)
                    check(job.getInt("completed") == 1 && !job.has("observations"))
                    return
                }
                Thread.sleep(500)
            }
            error("Native job did not finish: " + work(i).optString("state"))
        }
        try {
            engine.run(session,JSONObject().put("action","batch").put("source",message).put("user",message)
                .put("entries",JSONArray().put(first).put(later).put(now))) { false }
            check(rows().length() == 3)
            awaitRead(2)
            check(work(1).getString("state") == "pending" && !work(1).has("attempts"))
            engine.run(session,JSONObject().put("action","done").put("button",true)
                .put("id",rows().getJSONObject(0).getString("id").take(8))) { false }
            awaitRead(1)
            check(work(2).getInt("attempts") == 1)
        } finally {
            val records = rows()
            for (i in 0 until records.length()) EntrustWork.clear(app,records.getJSONObject(i).getString("id"))
            journal.edit().remove(session).commit()
        }
    }
}
