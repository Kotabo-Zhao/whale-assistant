package io.deepseekharness.mobile.companion

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class EntrustBatchDeviceTest {
    @Test fun independentFollowUp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(app.packageName.endsWith(".missionlab"))
        val session = UUID.randomUUID().toString()
        val start = LocalDateTime.now().plusDays(2).withHour(10).withMinute(0).withSecond(0).withNano(0)
        fun entry(title: String, minute: Int, brief: String) = JSONObject()
            .put("sourceQuote","后天10点${minute}分${title}，持续30分钟")
            .put("title",title).put("checklist",brief).put("brief",brief)
            .put("uniqueTime",true).put("timeQuote","后天10点${minute}分").put("start",start.plusMinutes(minute.toLong()).toString())
            .put("durationQuote","30分钟").put("durationMinutes",30)
        val a = entry("展会协调会",10,"对齐参展人数与预算")
        val b = entry("到仓库取件",25,"核对数量与收件记录")
                .put("sourceQuote","后天10点25分到仓库取件，持续30分钟，提前两小时复核")
                .put("reviewLeadMinutes",120).put("reviewQuote","提前两小时复核")
        val batch = JSONObject().put("action","batch").put("entries",JSONArray().put(a).put(b))
            .put("source",a.getString("sourceQuote")+"。"+b.getString("sourceQuote"))
        fun desk() = EntrustTimeline.desk(app,JSONArray().put(session)).getJSONArray("items")
        try {
            val reply = EntrustEngine(app).run(session,batch) { false }
            check(reply.second.size == 2 && desk().length() == 2 && desk().getJSONObject(1).getBoolean("conflict"))
            val pickup = desk().getJSONObject(1)
            val due = pickup.getLong("due")
            check(pickup.getLong("opening") == due + 15 * 60000L)
            val work = pickup.getJSONObject("work")
            check(work.getString("state") == "pending" && work.getLong("scheduledAt") == due - 7200000L)
            val scheduler = app.getSystemService(android.app.job.JobScheduler::class.java)!!
            fun scheduled() = scheduler.allPendingJobs.any { it.extras.getString("token") == work.getString("token") }
            check(scheduled())
            val close = JSONObject().put("action","done").put("button",true)
                .put("id",desk().getJSONObject(1).getString("id").take(8))
            EntrustEngine(app).run(UUID.randomUUID().toString(),close) { false }
            check(!scheduled())
            val after = desk()
            check(after.getJSONObject(1).getString("state") == "done")
            check(after.getJSONObject(0).getString("state") == "open" && !after.getJSONObject(0).getBoolean("conflict"))
        } finally {
            EntrustTimeline.deleteSession(app,session)
        }
    }
}
