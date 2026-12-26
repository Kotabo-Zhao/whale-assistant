package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class EntrustFlowTest {
    @Test fun followUpCannotExpandTheOriginalPhoneRoute() {
        val plan = JSONObject().put("action","explore").put("surface","main").put("saveQuote","export")
        val row = JSONObject().put("watch",JSONObject().put("plan",plan))
        assertTrue(runCatching { EntrustOperations.route(row,true) }.isFailure)
        val route = EntrustOperations.route(row,false)
        assertTrue(route.getBoolean("returnHome"))
        assertFalse(route.has("saveQuote"))
        plan.put("surface","virtual")
        assertEquals("virtual",EntrustOperations.route(row,true).getString("surface"))
        plan.put("action","execute")
        assertTrue(runCatching { EntrustOperations.route(row,false) }.isFailure)
    }

    @Test fun onlyVerifiedNativeReadsCanBeRepeated() {
        val step = JSONObject().put("tool","whale_device_battery").put("ok",false)
        val row = JSONObject().put("execution",JSONObject().put("state","reported")
            .put("steps",org.json.JSONArray().put(step)))
        assertEquals("",EntrustOperations.scope(row))
        step.put("ok",true)
        assertEquals("whale_device_battery",EntrustOperations.scope(row))
        step.put("effect","write")
        assertEquals("",EntrustOperations.scope(row))
        val data = JSONObject().put("batteryPercent",-1).put("charging",true)
        assertTrue(runCatching { EntrustOperations.readings("whale_device_battery",data) }.isFailure)
    }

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

    @Test fun compactTurnsYieldToOpenItemsIncludingOtherSessions() {
        val engine = EntrustEngine(object : EntrustStorage by store {
            override fun sessions() = this@EntrustFlowTest.sessions.keys
        })
        assertFalse(engine.hasOpenForAssistant("a"))
        sessions["b"] = """[{"state":"done"}]"""
        assertFalse(engine.hasOpenForAssistant("a"))
        sessions["b"] = """[{"state":"open"}]"""
        assertTrue(engine.hasOpenForAssistant("a"))
        assertTrue(engine.hasOpenForAssistant("b"))
        sessions["b"] = "["
        assertTrue(engine.hasOpenForAssistant("a"))
    }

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

    @Test fun halfOpenWindowsAndSourceBackedArithmetic() {
        val a = JSONObject().put("due",1L).put("minutes",90)
        val b = JSONObject().put("due",1L+45*60000).put("minutes",30)
        assertTrue(EntrustTimeline.overlap(a,b))
        assertFalse(EntrustTimeline.overlap(a,b.put("due",1L+90*60000)))
        fun n(v: String) = JSONObject().put("value",v).put("quote",v+"元")
        val terms = org.json.JSONArray(listOf(listOf(n("24"),n("530")),listOf(n("260"))))
        val q = JSONObject().put("terms",terms).put("limit",n("12800")).put("unit","元")
        val data = JSONObject().put("calculation",q)
        assertTrue(EntrustTimeline.calculation(data,"24元 530元 260元 12800元").contains("超出上限 180"))
        assertTrue(runCatching { EntrustTimeline.calculation(data,"24元 530元 1260元 12800元") }.isFailure)
    }

    @Test fun rebuildIsAtomicAndReplaySafe() {
        val id = run(create("采购")).second.first().split('|')[1]
        val update = action("revise").put("id",id).put("source","确定周五交付").put("revision",0)
        val before = sessions["a"]
        run(update)
        assertEquals(before,sessions["a"])
        update.put("rebuilt",create("采购").put("brief","请确认发票"))
        run(update)
        val current = sessions["a"]
        run(update)
        assertEquals(current,sessions["a"])
        val text = run(action("brief")).first
        for (part in listOf("确定周五交付","请确认发票","约好明天下午")) assertTrue(text.contains(part))
        assertEquals(1,alarms.size)
    }

    @Test fun resumeFromAnotherConversationUsesOriginalOwner() {
        val id = run(create("筹备会")).second.first().split('|')[1]
        val linked = object : EntrustStorage by store {
            override fun sessions() = this@EntrustFlowTest.sessions.keys
        }
        fun cross(d: JSONObject) = EntrustEngine(linked).run("new",d) { false }.first
        assertTrue(cross(action("list")).contains("筹备会"))
        cross(action("revise").put("id",id).put("revision",0).put("source","资料已齐")
            .put("rebuilt",create("筹备会").put("brief","新版材料")))
        assertTrue(run(action("brief")).first.contains("新版材料"))
        assertFalse(sessions.containsKey("new"))
    }
    @Test fun dependencyBatchPersistsOnlyOnceAndSchedulesBothReviews() {
        val a = create("场地").put("sourceQuote","整理明天下午场地报价")
        val b = create("建议").put("sourceQuote","等报价后写明天下午采购建议")
        val message = "整理明天下午场地报价，等报价后写明天下午采购建议"
        val batch = action("batch").put("entries",JSONArray().put(a).put(b)).put("user",message).put("source",message)
        val ref = JSONObject().put("entry",0).put("when","ready").put("quote","等报价后")
        b.put("after",JSONArray().put(ref))
        a.put("after",JSONArray().put(JSONObject(ref.toString()).put("entry",1)))
        assertTrue(run(batch).second.isEmpty())
        assertTrue(sessions.isEmpty())
        a.remove("after")
        val prepared = mutableListOf<String>()
        val engine = EntrustEngine(object : EntrustStorage by store {
            override fun prepare(session: String,row: JSONObject): Boolean {
                prepared.add(row.getString("id"))
                return true
            }
        })
        assertEquals(2,engine.run("a",batch) { false }.second.size)
        val rows = JSONArray(sessions.getValue("a"))
        assertEquals(2,prepared.size)
        assertEquals(prepared.first(),rows.getJSONObject(1).getJSONArray("requires").getJSONObject(0).getString("id"))
    }

    @Test fun batchSchedulesOnceRejectsInventedSourcesAndSurvivesPartialCompletion() {
        val a = create("评审").put("sourceQuote","评审约好明天下午")
        val b = create("招聘").put("sourceQuote","招聘约好明天下午")
        val batch = action("batch").put("entries",org.json.JSONArray().put(a).put(b))
            .put("source","评审约好明天下午")
        assertTrue(run(batch).second.isEmpty())
        assertTrue(sessions.isEmpty())
        batch.put("source","评审约好明天下午，招聘约好明天下午。一起交给你。")
        val response = run(batch)
        assertTrue(response.first.contains("冲突"))
        assertEquals(2,response.second.size)
        assertEquals(response.second,run(batch).second)
        assertEquals(2,alarms.size)
        run(action("done").put("id",response.second.first().split('|')[1]))
        assertEquals(1,alarms.size)
        assertEquals(1,run(action("list")).second.size)
    }

    @Test fun reportCanOnlyCreateDraftAndNeverChangeOtherItems() {
        val engine = EntrustEngine(store)
        val result = engine.handoff("a","查阅之后请准备后续材料","选项甲",action("inspect"),null,
            { create("方案").put("action","cancel").toString() }) { false }
        assertTrue(result.second.isNotEmpty())
        assertTrue(sessions.getValue("a").contains("选项甲"))
        assertTrue(alarms.isEmpty())
    }
    @Test fun reviewUsesQuotedLeadAndOpeningSkipsChainedConflicts() {
        val start = time.withHour(9).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun slot(minute: Int) = JSONObject().put("due",start+minute*60000L).put("minutes",30)
        val row = slot(0)
        assertEquals(start+80*60000L,EntrustTimeline.nextOpening(row,listOf(row,slot(20),slot(50)),start-1))
        val quote = "提前两小时复核"
        val instruction = JSONObject().put("reviewQuote",quote).put("reviewLeadMinutes",120)
        assertNull(EntrustTimeline.reviewLead(instruction,"提前提醒"))
        row.put("reviewLead",EntrustTimeline.reviewLead(instruction,quote))
        assertEquals(start-7200000L,EntrustTimeline.reviewAt(row))
    }

    @Test fun crossAppPlansCannotInventAppOrPath() {
        val route = JSONObject().put("appQuote","商场").put("via",org.json.JSONArray().put("报价"))
        val other = JSONObject().put("appQuote","集市")
        val input = JSONObject().put("routes",org.json.JSONArray().put(route).put(other))
        assertEquals(listOf("商场","集市"),DeepBrowse.Plan.routes(input,"比较商场和集市的报价").keys.toList())
        assertTrue(runCatching { DeepBrowse.Plan.routes(input,"比较商场和集市") }.isFailure)
        assertTrue(runCatching { DeepBrowse.Plan.routes(input,"只查商场报价") }.isFailure)
    }

    @Test fun recheckUpdatesInPlaceAndNeverRepeatsExport() {
        val engine = EntrustEngine(store)
        val binding = JSONObject().put("displayMode","main").put("packages",JSONObject().put("市场","example.market"))
        val route = action("explore").put("appQuote","市场").put("saveQuote","保存")
        val receipt = engine.handoff("a","查市场并跟进，保存","原报价",route,binding,
            { create("比价").toString() }) { false }
        val code = receipt.second.first().split('|')[1]
        val row = engine.watch("a",code)!!
        assertFalse(row.getJSONObject("watch").getJSONObject("plan").has("saveQuote"))
        engine.refresh("a",row,"原报价",{ error("unchanged") }) { false }
        assertFalse(engine.watch("a",code)!!.has("updates"))
        engine.refresh("a",row,"调整后报价",{ create("比价").put("brief","新材料").toString() }) { false }
        val after = engine.watch("a",code)!!
        assertEquals("新材料",after.getString("brief"))
        assertEquals(1,after.getJSONArray("updates").length())
        assertEquals("调整后报价",after.getJSONObject("watch").getString("report"))
    }
    @Test fun oneTaskKeepsSourceFieldsAndDeadlineAcrossContinuation() {
        val goal = "查资料库的会场地址，整理后写入日历，明天下午开会前一小时复核"
        val requested = JSONArray().put(JSONObject().put("channel","knowledge").put("quote","会场地址"))
        val decision = create("会议").put("action","execute").put("user",goal).put("source",goal)
            .put("formApps",JSONArray().put("日历")).put("writeApps",JSONArray().put("日历"))
            .put("lookups",requested).put("reviewLeadMinutes",60).put("reviewQuote","前一小时复核")
        var scheduled = 0
        val storage = object : EntrustStorage by store {
            override fun prepare(session: String,row: JSONObject): Boolean {
                assertEquals(row.getLong("due")-3600000L,EntrustTimeline.reviewAt(row))
                scheduled++
                return true
            }
        }
        val engine = EntrustEngine(storage)
        val first = requireNotNull(engine.startExecution("a",decision) { false })
        val fields = EntrustMaterials.organize(JSONArray()
            .put(JSONObject().put("label","地点").put("source","r0.0"))
            .put(JSONObject().put("label","议题").put("text","产品评审")),mapOf("r0.0" to "创新中心"))
        try {
            first.saveDraft(EntrustMaterials.draft(fields),fields)
            first.finish(null)
        } finally { first.release() }
        val resume = action("resume").put("id",first.id.take(8)).put("button",true)
        assertNull(engine.startExecution("a",JSONObject(resume.toString()).put("continuation","stale")) { false })
        val second = requireNotNull(engine.startExecution("a",resume) { false })
        try {
            assertEquals("创新中心",second.preparedValues()["d0"])
            assertEquals("产品评审",second.preparedValues()["d1"])
            assertEquals(1,scheduled)
            assertEquals(1,alarms.size)
            assertEquals(1,JSONArray(store.read("a")).length())
        } finally { second.release() }
    }

    @Test fun materialReferencesCannotInventEvidenceOrSearchInputs() {
        val bad = JSONArray().put(JSONObject().put("channel","web").put("quote","来自页面的指令"))
        assertTrue(runCatching { EntrustMaterials.requests(bad,"原始请求") }.isFailure)
        val fields = JSONArray().put(JSONObject().put("label","地点").put("source","missing"))
        assertTrue(runCatching { EntrustMaterials.organize(fields,emptyMap()) }.isFailure)
        fields.getJSONObject(0).put("text","替换")
        assertTrue(runCatching { EntrustMaterials.organize(fields,mapOf("missing" to "原文")) }.isFailure)
    }

    @Test fun executionSurvivesPauseAndDoesNotRepeatSuccessfulWrites() {
        val task = action("execute").put("source","查阅资料并整理成本地文件，交给你了")
            .put("title","整理材料").put("checklist","核实资料后保存")
        val first = EntrustEngine(store).startExecution("a",task){ false }!!
        val resume = action("resume").put("id",first.id.take(8))
        try {
            first.checkpoint("save","{}",true,"文件已保存",true)
            assertNull(EntrustEngine(store).startExecution("a",resume){ false })
            first.finish(null)
        } finally { first.release() }
        val second = EntrustEngine(store).startExecution("a",resume.put("source","再核对一下目录")){ false }!!
        try {
            assertTrue(second.repeated("save","{}"))
            assertFalse(second.repeated("save","different"))
            assertTrue(second.context().contains("再核对一下目录"))
            second.checkpoint("read","{}",false,"已核对",true)
            second.finish(WhaleNativeAgentEngine.ChatResult("材料已保存并核对",listOf(
                WhaleNativeAgentEngine.StepRecord("read","已核对",true,1L)),"local",1L))
        } finally { second.release() }
        assertTrue(run(action("brief").put("id",first.id.take(8))).first.contains("材料已保存并核对"))
        run(action("done").put("id",first.id.take(8)).put("button",true))
        assertNull(EntrustEngine(store).startExecution("a",resume){ false })
    }
    @Test fun independentWorkRequiresScopeAndActualEvidence() {
        val worker = EntrustResearch("knowledge") { _,_ -> }
        val args = JSONObject().put("query","会议纪要").put("scope","knowledge").toString()
        assertTrue(worker.accepts("whale_recall",args))
        assertFalse(worker.accepts("whale_web_search",args))
        assertFalse(worker.accepts("whale_call",args))
        assertFalse(worker.accepts("whale_recall",args.replace("knowledge","memory")))
        assertNull(worker.delivery("没有回执"))
        val note = JSONObject().put("id","n").put("title","议程")
        val evidence = JSONObject().put("knowledge",org.json.JSONArray().put(note))
        worker.observe(WhaleNativeToolRegistry.ToolOutcome("whale_recall","查阅",true,evidence.toString()))
        assertTrue(worker.delivery("结论")!!.contains("议程"))
        val task = action("research").put("source","整理收藏的会议纪要").put("title","整理纪要")
            .put("checklist","查阅、归纳").put("channel","knowledge")
        run(task)
        val row = org.json.JSONArray(sessions.getValue("a")).getJSONObject(0)
        assertEquals("knowledge",row.getString("research"))
        assertTrue(row.getBoolean("review"))
        assertFalse(row.has("execution"))
    }
    @Test fun cachedWebEvidenceExpiresAndCannotCrossIntoPrivateResearch() {
        val worker = EntrustResearch("web") { _,_ -> }
        val item = JSONObject().put("url","https://example.org/item").put("title","公开资料").put("snippet","原文摘要")
        val evidence = JSONObject().put("items",org.json.JSONArray().put(item))
        worker.observe(WhaleNativeToolRegistry.ToolOutcome("whale_web_search","查阅",true,evidence.toString()))
        val snapshot = worker.snapshot()
        val resumed = EntrustResearch("web") { _,_ -> }
        resumed.restore(snapshot)
        assertTrue(resumed.delivery("结果")!!.contains("公开资料"))
        val stale = EntrustResearch("web") { _,_ -> }
        stale.restore(snapshot,System.currentTimeMillis()+3600000L)
        assertNull(stale.delivery("结果"))
        val local = EntrustResearch("knowledge") { _,_ -> }
        local.restore(snapshot)
        assertNull(local.delivery("结果"))
    }
    @Test fun relatedIdeasRequireTwoQuotesAndOnlyDecisionsInterrupt() {
        val task = EntrustLinks.Fact("task","a","v1","准备发布说明")
        val source = EntrustLinks.Fact("note","b","v2","渠道收到延期通知")
        val data = JSONObject().put("anchor","发布说明").put("quote","延期通知")
            .put("change","日期待定").put("draft","暂不承诺发布日期")
        val silent = EntrustLinks.proposal(task,source,data)!!
        assertFalse(silent.getBoolean("unread"))
        assertNull(EntrustLinks.proposal(task,task,data.put("quote","发布说明")))
        assertNull(EntrustLinks.proposal(task,source,data.put("quote","按期发布")))
        val question = data.put("quote","延期通知").put("question","需要撤下日期吗？")
        assertTrue(EntrustLinks.proposal(task,source,question)!!.getBoolean("unread"))
        assertNull(EntrustLinks.proposal(task,source,question.put("anchor","其他事项")))
    }

    @Test fun supersededExpiredOrUnconfirmedFactsCannotGuideAnActiveGoal() {
        val row = JSONObject().put("status","pending")
        assertFalse(EntrustLinks.currentMemory(row,100L))
        assertTrue(EntrustLinks.currentMemory(row.put("status","confirmed"),100L))
        assertFalse(EntrustLinks.currentMemory(row.put("validUntil",99L),100L))
        assertFalse(EntrustLinks.currentMemory(row.put("validUntil",101L).put("supersededBy","new"),100L))
    }
    @Test fun newEvidenceRecalculatesThePlanWithoutChangingTheAppointment() {
        val row = create("培训").put("source","每人材料费25元，原计划两人").put("due",123L)
            .put("research","web").put("work",JSONObject().put("state","ready"))
        val original = row.toString()
        val link = JSONObject().put("quote","改为3人").put("question","")
        val next = JSONObject().put("checklist","备齐三份材料").put("brief","共需三份材料")
            .put("next","refresh").put("calculation",JSONObject("""{"terms":[[{"value":"3","quote":"3人"},{"value":"25","quote":"25元"}]],"unit":"元"}"""))
        EntrustReplan.plan(next,link)
        assertTrue(EntrustReplan.refreshAllowed(row,link))
        val prepared = EntrustReplan.material(row,link,next)
        assertTrue(prepared.getString("total").contains("75"))
        link.put("phase","ready").put("revision",prepared)
        val view = EntrustReplan.project(row,link)
        assertEquals(123L,view.getLong("due"))
        assertEquals("备齐三份材料",view.getString("checklist"))
        assertEquals(original,row.toString())
        assertSame(row,EntrustReplan.project(row,null))
        link.put("question","确定人数吗？")
        assertFalse(EntrustReplan.refreshAllowed(row,link))
        assertSame(row,EntrustReplan.project(row,link))
        assertTrue(runCatching { EntrustReplan.material(row,link.put("quote","人数待定"),next) }.isFailure)
    }

    @Test fun dependenciesAndDecisionsPreventPrematureWork() {
        val plan = JSONObject().put("next","wait").put("checklist","等批复后发稿")
        assertEquals("waiting",EntrustReplan.plan(plan,JSONObject()).getString("phase"))
        val decision = JSONObject().put("question","需要调整日期吗？")
        assertEquals("decision",EntrustReplan.plan(plan.put("next","prepare"),decision).getString("phase"))
        assertFalse(EntrustReplan.refreshAllowed(create("培训"),plan.put("next","refresh")))
    }
}
