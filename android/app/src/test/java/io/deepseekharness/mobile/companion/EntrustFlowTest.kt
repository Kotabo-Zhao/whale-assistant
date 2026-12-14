package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class EntrustFlowTest {
    private val sessions = mutableMapOf<String,String>()
    private val alarms = mutableMapOf<String,Long>()
    private var enabled = true
    private val store = object : EntrustStorage {
        override fun read(session: String) = sessions[session] ?: "[]"
        override fun write(session: String, raw: String) { sessions[session] = raw }
        override fun screenshot(data: String) = data
        override fun enabled() = enabled
        override fun reminder(id: String) = alarms[id]?.let { JSONObject().put("at", it).put("state","scheduled") }
        override fun schedule(id: String, at: Long) { alarms[id] = at }
        override fun remove(id: String) { alarms.remove(id) }
    }
    private val time = LocalDateTime.now().plusDays(1).withSecond(0).withNano(0)
    private fun action(name: String) = JSONObject().put("action",name)
    private fun create(title: String) = action("create").put("title",title).put("source",title+"约好明天下午")
        .put("timeQuote","明天下午").put("uniqueTime",true).put("start",time.toString())
        .put("brief","一、确认报价").put("checklist","预算表")
    private fun run(o: JSONObject, session: String = "a") = EntrustEngine(store).run(session,o) { false }

    @Test fun conflictRescheduleRestartAndFinishExactlyOne() {
        val first = run(create("评审"))
        assertTrue(first.first.contains("预算表"))
        assertEquals(first.second, run(create("评审")).second)
        assertEquals(1,alarms.size)
        val other = run(create("招聘"))
        assertTrue(other.first.contains("评审"))
        assertEquals(2,alarms.size)
        assertEquals(2,run(action("done")).second.size)
        val id = other.second.first().split('|')[1]
        val move = action("move").put("id",id).put("user","后天上午").put("timeQuote","后天上午")
            .put("uniqueTime",true).put("start",time.plusDays(1).toString())
        assertFalse(run(move).first.contains("同一时间"))
        assertEquals(2,alarms.values.toSet().size)
        val close = action("done").put("id",id).put("button",true)
        run(close,"another")
        assertEquals(2,alarms.size)
        run(close)
        run(close)
        assertEquals(1,alarms.size)
        assertFalse(run(action("list")).first.contains("招聘"))
        run(action("undo").put("id",id).put("button",true))
        assertEquals(2,alarms.size)
        run(action("done").put("id",id))
        assertEquals(1,alarms.size)
        assertTrue(run(action("brief")).first.contains("确认报价"))
        run(action("cancel").put("button",true))
        assertTrue(alarms.isEmpty())
    }

    @Test fun blockedNotificationUncertainTimeAndInterruptedRun() {
        enabled = false
        assertTrue(run(create("禁用")).first.contains("通知未开启"))
        enabled = true
        assertTrue(run(create("候选").put("uniqueTime",false)).first.contains("时间还没定"))
        assertTrue(alarms.isEmpty())
        EntrustEngine(store).run("b",create("停止")) { true }
        assertFalse(sessions.containsKey("b"))
    }
}
