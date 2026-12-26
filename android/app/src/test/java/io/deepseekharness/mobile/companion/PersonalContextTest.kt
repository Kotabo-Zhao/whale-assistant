package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class PersonalContextTest {
    private val day = LocalDate.of(2027, 1, 5)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val due = day.atTime(10, 15).atZone(zone).toInstant().toEpochMilli()
    private val version = "c".repeat(64)
    private val query = "帮我准备明天的会，给我个可以直接用的简报。"
    private fun reminder(name: String) = JSONObject().put("id", "event").put("text", name).put("at", due).put("state", "scheduled")
    private fun memory(text: String) = JSONObject().put("text", text).put("id", "m").put("status", "confirmed")
        .put("source", "user_edit").put("revision", version)
    private fun note(text: String) = JSONObject().put("id", "k").put("title", "林场试点").put("snippet", text).put("revision", version)

    @Test fun dateReferencesUseOnlyRelevantCurrentStandaloneAppointments() {
        assertEquals(day, PersonalQuery.day(query, day.minusDays(1)))
        assertNull(PersonalQuery.day("安排今天和明天", day))
        assertEquals(day, PersonalQuery.day("the day after tomorrow", day.minusDays(2)))
        val rows = JSONArray().put(reminder("取书")).put(reminder("林场试点评审会"))
            .put(reminder("次日例会").put("at", due + 86_400_000L))
            .put(reminder("不相关会议筹备")).put(reminder("资料交流会").put("linkedItem", true))
            .put(reminder("工作会").put("entrust", true)).put(reminder("例会").put("state", "cancelled"))
        val meetings = PersonalQuery.matches(query, day, rows, false, zone)
        assertEquals(listOf("林场试点评审会"), meetings.map { it.title })
        assertEquals("2027-01-05 10:15", meetings.single().time)
        assertTrue(PersonalQuery.matches("明天到家帮我开灯", day, rows, false, zone).isEmpty())
    }

    @Test fun onlyCurrentConfirmedFactsCanShapeTheAnswer() {
        val row = memory("偏好简报，不喜欢表格")
        assertTrue(PersonalSources.usableMemory(row, due))
        listOf("status" to "pending", "validUntil" to due, "validFrom" to due + 1, "supersededBy" to "replacement",
            "expiresAtMs" to due - 1, "verification" to "refuted", "source" to "auto_understanding").forEach { (k, v) ->
            assertFalse(k, PersonalSources.usableMemory(JSONObject(row.toString()).put(k, v), due))
        }
        assertFalse(PersonalSources.usableNote(note("no body")))
        assertFalse(PersonalSources.usableNote(JSONObject().put("source", "original").put("text", "file name")))
    }

    @Test fun joinsAgendaMemoryAndNotesButNeverReplaysAnExcerptAsTheUsersOwnWords() {
        val meetings = PersonalQuery.matches(query, day, JSONArray().put(reminder("林场试点评审会")), false, zone)
        val pref = memory("简报习惯按负责人分组。")
        val doc = note("林场试点的预算是六千元。")
        val result = JSONObject().put("memories", JSONArray().put(pref).put(memory("林场试点预算六万").put("status", "pending")))
            .put("knowledge", JSONArray().put(doc).put(doc)
                .put(note("今天准备做饭").put("title", "食谱").put("id", "k2")))
        val packet = PersonalContext.select("林场试点评审会 $query", meetings, result)
        assertEquals(listOf("reminders", "memory", "knowledge"), packet.sources.map { it.kind })
        val original = WhalePromptLayout.assemble("system", null, JSONArray(), query)
        val frozen = original.toString()
        val expanded = packet.attach(original, original.getJSONObject(1))
        assertEquals(frozen, original.toString())
        assertEquals(2, expanded.length())
        val supplied = expanded.getJSONObject(1).getString("content")
        assertTrue(supplied.contains("按负责人分组") && supplied.contains("六千元") && supplied.contains("10:15"))
        assertTrue(supplied.endsWith(query))
        assertFalse(supplied.contains("做饭") || supplied.contains("六万") || supplied.contains(version))
        assertFalse(packet.sources.any { it.json().has("text") || it.json().has("title") })
    }

    @Test fun sourcePreviewsCheckTheOriginalVersionAndDoNotReturnReplacementText() {
        val row = JSONObject().put("text", "青岩笔记").put("id", "k").put("source", "text_file")
        val ref = SourceRef("knowledge", "k", PersonalSources.noteRevision(row))
        assertEquals("青岩笔记", PersonalSources.describe(ref, row).getString("text"))
        val changed = PersonalSources.describe(ref, row.put("text", "其他人的新资料"))
        assertEquals("changed", changed.getString("state"))
        assertFalse(changed.has("text") || changed.has("title"))
        val fact = memory("固定偏好")
        val original = SourceRef("memory", "m", PersonalSources.memoryRevision(fact))
        assertEquals("unavailable", PersonalSources.describe(original, fact.put("status", "pending")).getString("state"))
        assertNull(SourceRef.from("unsupported", ref.json()))
        assertNull(SourceRef.from("memory", ref.json().put("id", "../..")))
    }

    @Test fun historyStoresTheLookupAndReplyButNoExtraCopyOfTheToolResults() {
        val call = JSONObject().put("id", "source").put("function", JSONObject().put("name", "whale_recall"))
        val rows = JSONArray().put(JSONObject().put("role", "user").put("content", "查资料"))
            .put(JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(call)))
            .put(JSONObject().put("role", "tool").put("tool_call_id", "source").put("content", "raw notebook"))
            .put(JSONObject().put("role", "assistant").put("content", "summary"))
        val kept = PersonalContext.forHistory(rows)
        assertEquals(4, kept.length())
        assertTrue(rows.toString().contains("raw notebook"))
        assertFalse(kept.toString().contains("raw notebook"))
        assertTrue(kept.toString().contains("summary"))
        assertTrue(WhalePromptLayout.toolCallPairsBalanced(kept))
        call.getJSONObject("function").put("name", "whale_call")
            .put("arguments", JSONObject().put("tool", "whale_knowledge_read").toString())
        assertFalse(PersonalContext.forHistory(rows).toString().contains("raw notebook"))
    }

    @Test fun followUpsUseOnlyTheUserSubjectAndLetAnUnrelatedQueryStandAlone() {
        val prior = JSONArray().put(JSONObject().put("role", "user").put("content", "[手机时间] 周末\n\n用户消息：看看林场试点"))
            .put(JSONObject().put("role", "assistant").put("content", "另一个主题"))
        assertEquals("那接下来呢 看看林场试点", PersonalQuery.historyQuery("那接下来呢", prior))
        assertEquals("给我一个菜谱", PersonalQuery.historyQuery("给我一个菜谱", prior))
        assertTrue(UnifiedRecallEngine.tokenizeQuery("能不能麻烦你帮我把之前那个要重新核对的青芜出差").contains("出差"))
        val paper = "发票" + "这是前言".repeat(120) + "在青芜出差后，记得保留行程单和发票。"
        val link = UnifiedRecallEngine.buildBestSnippet(paper, "报销出差准备", listOf("发票", "青芜", "出差", "行程单"), 100)
        assertTrue(link.contains("行程单") && link.contains("青芜"))
    }

    @Test fun aPassingMentionInADraftDoesNotPullInAnUnrelatedEvent() {
        val pref = memory("周报先写问题和成果，最后写下周计划。")
        val note = note("银杏读书会由米禾主持。").put("hasTitle", false)
        val library = JSONObject().put("memories", JSONArray().put(pref)).put("knowledge", JSONArray().put(note))
        val draft = PersonalContext.select("帮我写周报。这周整理资料，下周准备办读书会。", emptyList(), library)
        assertEquals(listOf("memory"), draft.sources.map { it.kind })
        assertFalse(draft.evidence().contains("米禾"))
        assertTrue(PersonalContext.select("帮我写周报。请结合银杏读书会的资料。", emptyList(), library)
            .evidence().contains("米禾"))
        assertTrue(PersonalContext.select("读书会由谁主持？", emptyList(), library).evidence().contains("米禾"))
        assertTrue(PersonalContext.select("能不能帮我", emptyList(),
            JSONObject().put("knowledge", JSONArray().put(note("能不能帮我办会")))).entries.isEmpty())
    }

    @Test fun preparationSkipsWeakOverlapAndNeverUsesTheBodyAsATitle() {
        val weak = PersonalPreparation.Item("tasks", "a", "讨论材料", 0)
        val strong = PersonalPreparation.Item("reminders", "b", "林场试点评审", due)
        val notes = JSONObject().put("knowledge", JSONArray()
            .put(note("林场试点的材料由小帆准备。").put("title", "内部信息").put("hasTitle", false)))
        assertEquals(0, PersonalPreparation.pick(listOf(weak), notes).length())
        val selected = PersonalPreparation.pick(listOf(weak, strong), notes)
        assertEquals("b", selected.getString("id"))
        assertEquals("", selected.getString("label"))
        assertFalse(selected.toString().contains("小帆"))
        assertFalse(selected.toString().contains("内部信息"))
    }

    @Test fun secondarySearchPathsOmitDraftsExpiredMemoriesAndSupersededLinks() {
        val records = listOf(memory("林场试点原件").put("id", "kept")
            .put("linkedIds", JSONArray(listOf("pending", "future", "old", "gone", "refuted"))),
            memory("林场试点候选内容").put("id", "pending").put("status", "pending"),
            memory("林场试点未来内容").put("id", "future").put("validFrom", due + 1),
            memory("林场试点过时内容").put("id", "old").put("expiresAt", due),
            memory("林场试点已修订内容").put("id", "gone").put("supersededBy", "kept"),
            memory("林场试点不实内容").put("id", "refuted").put("verification", "refuted"))
        val ranked = WhaleMemoryTaxonomy.hybridRank(records, "林场", nowMs = due)
        assertEquals(listOf("kept"), ranked.map { it.getString("id") })
        assertTrue(WhaleMemoryTaxonomy.expandOneHopLinks(ranked, records, due).isEmpty())
        val thin = WhaleMemoryTaxonomy.buildThinIndex(records, nowMs = due)
        val digest = WhaleMemoryTaxonomy.buildDigest(records, nowMs = due).toString()
        assertFalse(thin.contains("内容") || digest.contains("内容"))
        assertFalse(WhaleMemoryTaxonomy.hybridRank(records, "林场", includeExpired = true, nowMs = due)
            .any { it.getString("id") == "pending" })
        val json = JSONObject().put("items", JSONArray().put(memory("草案").put("status", "unverified"))
            .put(memory("原件"))).toString()
        assertEquals(listOf("原件"), WhaleNativeRagRetriever.parseSnippets(json, 1, 100))
    }

    @Test fun pendingReplacementsLeaveOldFactActiveUntilReviewAndRejectStaleVersions() {
        val old = memory("出差首选靠窗").put("id", "old")
        val rows = JSONArray().put(old)
        val store = CompanionMemoryEngine({ rows }, {})
        val result = JSONObject(store.execute(JSONObject().put("op", "save").put("text", "出差首选过道").toString(), "old"))
        val update = rows.getJSONObject(1)
        assertTrue(result.getBoolean("pending"))
        assertTrue(PersonalSources.usableMemory(old))
        assertFalse(PersonalSources.usableMemory(update))
        assertEquals(old, MemoryReplacement.previous(rows, update))
        val changed = JSONArray(rows.toString())
        changed.getJSONObject(0).put("text", "出差更喜欢前排")
        val id = result.getString("id")
        assertFalse(CompanionMemoryApproval.approve(changed, id, due))
        assertTrue(PersonalSources.usableMemory(changed.getJSONObject(0)))
        assertEquals("pending", changed.getJSONObject(1).getString("status"))
        assertTrue(CompanionMemoryApproval.approveEdited(rows, id, "出差首选过道", "坐飞机时首选过道", due))
        assertFalse(PersonalSources.usableMemory(old))
        assertTrue(PersonalSources.usableMemory(update))
        assertEquals(id, old.getString("supersededBy"))
        assertFalse(update.has("replacementFor"))
        assertEquals(CompanionKnowledgeWrite.revision("出差首选过道"), update.getString("reviewedDraft"))
        assertEquals(CompanionKnowledgeWrite.revision("坐飞机时首选过道"), update.getString("approvedText"))
    }

    @Test fun automaticReplacementIsAtomicAndDoesNotAffectUnrelatedMemories() {
        val old = memory("每周二到办公室").put("id", "old")
        val other = memory("周末跑步").put("id", "other")
        val rows = JSONArray().put(old).put(other)
        var writes = 0
        val store = CompanionMemoryEngine({ rows }, { writes++ }, automaticAssistantMemory = true)
        val update = JSONObject().put("op", "save").put("text", "每周三到办公室").toString()
        assertTrue(runCatching { store.execute(update, "missing") }.isFailure)
        assertEquals(0, writes)
        val result = JSONObject(store.execute(update, "old"))
        assertEquals(1, writes)
        assertEquals(result.getString("id"), old.getString("supersededBy"))
        assertFalse(result.getBoolean("pending"))
        assertTrue(JSONObject(store.execute(update, "other")).getBoolean("alreadyExists"))
        assertTrue(PersonalSources.usableMemory(other))
        assertEquals(1, writes)
    }

    @Test fun aliasesKeepPrivateIdsLocalAndOnlyBindToTheCurrentRequest() {
        val pref = memory("旅程优先火车")
        val doc = note("旅程携带路线图").put("title", "旅程")
        val packet = PersonalContext.select("旅程", emptyList(),
            JSONObject().put("memories", JSONArray().put(pref)).put("knowledge", JSONArray().put(doc)))
        assertTrue(packet.evidence().contains("M1"))
        assertTrue(packet.evidence().contains("K1"))
        val update = JSONObject(packet.arguments("whale_memory_save", """{"text":"旅程优先高铁","supersedesId":"M1"}"""))
        assertEquals("m", update.getString("supersedesId"))
        assertEquals(version, update.getString("supersedesRevision"))
        assertEquals("k", JSONObject(packet.arguments("whale_knowledge_read", """{"id":"k1"}""")).getString("id"))
        val foreign = PersonalContext.select("音乐", emptyList(), JSONObject())
        assertEquals("unavailable", JSONObject(foreign.arguments("whale_memory_save", update.toString())).getString("supersedesId"))
        val extra = note("旅程还要带收据").put("id", "internal-identifier")
        val wire = packet.toolResult("whale_recall", JSONObject().put("knowledge", JSONArray().put(extra))
            .put("memories", JSONArray().put(memory("临时草稿").put("status", "pending"))).toString())
        assertTrue(wire.contains("K2") && wire.contains("收据"))
        assertFalse(wire.contains(version) || wire.contains("internal-identifier") || wire.contains("临时草稿"))
        assertEquals("internal-identifier", JSONObject(packet.arguments("whale_knowledge_read", """{"id":"K2"}""")).getString("id"))
        assertTrue(packet.sources.any { it.id == "internal-identifier" })
        assertEquals("raw", packet.toolResult("whale_reminder_list", "raw"))
        val rows = JSONArray().put(pref)
        val engine = CompanionMemoryEngine({ rows }, {})
        assertTrue(runCatching {
            engine.execute("""{"op":"save","text":"旅程优先高铁"}""", update.getString("supersedesId"), update.getString("supersedesRevision"))
        }.isFailure)
        assertEquals(1, rows.length())
    }
}
