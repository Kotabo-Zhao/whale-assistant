package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class EntrustPolicyTest {
    private val now = ZonedDateTime.parse("2026-12-14T16:00:00+08:00")
    @Test fun aNamedAppAloneIsNotAFormTaskAndWritePlansStayGuarded() {
        val d = JSONObject().put("action","execute").put("explicit",true).put("intentQuote","工具箱")
            .put("formApps",org.json.JSONArray().put("工具箱")).put("writeApps",org.json.JSONArray())
        fun route(text: String) = EntrustPolicy.parse(d.toString(),text).getString("action")
        assertEquals("chat",route("打开工具箱，逐步练习"))
        d.put("formQuote","工具箱")
        assertEquals("chat",route("打开工具箱，切换选项"))
        d.put("formQuote","整理资料")
        assertEquals("chat",route("打开工具箱，逐步练习"))
        assertEquals("execute",route("打开工具箱，整理资料"))
        d.remove("formQuote")
        d.getJSONArray("writeApps").put("工具箱")
        assertEquals("execute",route("在工具箱填写资料"))
        d.put("action","resume")
        assertEquals("resume",route("继续在工具箱填写资料"))
    }

    @Test fun sourceTimeOnly() {
        val evidence = "次日午后三点半"
        val data = JSONObject().put("timeQuote",evidence).put("uniqueTime",true).put("start","2026-12-15T15:30")
        assertEquals(now.plusDays(1).withHour(15).withMinute(30).toInstant().toEpochMilli(), EntrustPolicy.due(data,evidence,now))
        assertNull(EntrustPolicy.due(data,"没有时间",now))
        assertNull(EntrustPolicy.due(data,evidence,now.plusDays(2)))
        assertNull(EntrustPolicy.due(data.put("uniqueTime",false),evidence,now))
    }
    @Test fun rejectForgedAuthorityAndUnknownActions() {
        val decision = JSONObject().put("action","done").put("explicit",true).put("intentQuote","完成")
        assertThrows(IllegalArgumentException::class.java) { EntrustPolicy.parse(decision.toString(),"待办") }
        assertThrows(IllegalArgumentException::class.java) { EntrustPolicy.parse(decision.put("action","send").toString(),"完成") }
    }
    @Test fun inventedLocationAndToolCallsAreDropped() {
        val raw = """{"title":"会议","place":"未知酒店","brief":"议程","checklist":"资料","action":"send","due":123}"""
        val clean = EntrustPolicy.material(JSONObject(raw),"明天开会")
        assertEquals("",clean.getString("place"))
        assertFalse(clean.has("action"))
        assertFalse(clean.has("due"))
        assertThrows(IllegalArgumentException::class.java) { EntrustPolicy.material(JSONObject(),"通知") }
    }
}
