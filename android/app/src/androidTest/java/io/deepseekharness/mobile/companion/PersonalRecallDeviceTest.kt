package io.deepseekharness.mobile.companion

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersonalRecallDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val topic = "蓝砂走访" + UUID.randomUUID().toString().filter { it in 'a'..'f' }.take(8)
    private val tools by lazy { WhaleNativeToolRegistry(app) }
    private fun call(name: String, input: JSONObject): JSONObject {
        val outcome = tools.execute(name, input.toString())
        assertTrue(outcome.payload, outcome.ok)
        return JSONObject(outcome.payload)
    }
    private fun read(ref: SourceRef): JSONObject = CompanionDashboard(app).execute(
        JSONObject().put("operation", "personalSources").put("sources", JSONArray().put(ref.json()))
    ).getJSONArray("items").getJSONObject(0)

    @Test fun indexedSearchUpgradesWithoutChangingBodiesOrPagingPastUsableRows() {
        val file = File(app.cacheDir, "recall-index-${UUID.randomUUID()}.db")
        val now = System.currentTimeMillis()
        fun fact(i: Int) = JSONObject().put("id", UUID.randomUUID().toString())
            .put("text", "冬季轮值第${i}组").put("status", "confirmed")
        val rows = JSONArray()
        repeat(13) { rows.put(fact(it)) }
        repeat(15) { rows.put(fact(it + 20).put("expiresAt", now - 10)) }
        rows.put(fact(40).put("validFrom", now + 7_200_000)).put(fact(41).put("status", "pending"))
            .put(fact(42).put("verification", "refuted")).put(fact(43).put("supersededBy", "newer"))
            .put(fact(44).put("validUntil", now - 10)).put(fact(45).put("expiresAtMs", now - 10))
        try {
            val fixture = JSONObject().put("version", 1).put("items", rows).toString().toByteArray()
            MemoryMigrationDatabase(file).use { it.importLegacy(fixture) }
            // Recreate only the old, two-column index in this isolated test database.
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("DROP TABLE memory_search_meta")
                db.execSQL("CREATE TABLE memory_search_meta (memory_id TEXT PRIMARY KEY NOT NULL, searchable INTEGER NOT NULL)")
                db.execSQL("INSERT INTO memory_search_meta SELECT id,1 FROM memories")
            }
            repeat(2) {
                MemoryMigrationDatabase(file).use { db ->
                    assertEquals(rows.toString(), db.readAll().toString())
                    for (query in listOf("", "冬", "轮值", "冬季轮值")) {
                        val first = db.search(query, 0)
                        assertEquals(13, first.getInt("total"))
                        assertEquals(13, first.getInt("matchedCount"))
                        assertEquals(10, first.getJSONArray("items").length())
                        assertEquals("冬季轮值第12组", first.getJSONArray("items").getJSONObject(0).getString("text"))
                        val tail = db.search(query, first.getInt("nextOffset"))
                        assertEquals(3, tail.getJSONArray("items").length())
                        assertTrue(tail.isNull("nextOffset"))
                    }
                }
            }
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    @Test fun shortNoteCanBeReusedForTheRightEventAndADeletedSourceCannotBeReopened() {
        val library = CompanionKnowledgeStore(app)
        val schedule = CompanionReminder(app)
        val settings = CompanionStore(app)
        assertTrue(settings.knowledgeModelAccess && settings.knowledgeModelWrite)
        val body = "$topic 由小岚带样本，周四前完成测量。"
        val input = JSONObject().put("title", topic).put("topic", "走访").put("kind", "note").put("text", body)
        val ids = mutableSetOf<String>()
        var alarm: String? = null
        try {
            val saved = call("whale_knowledge_save", input)
            val id = saved.getString("id").also(ids::add)
            assertFalse(saved.getBoolean("alreadyExists"))
            val again = call("whale_knowledge_save", input)
            assertEquals(id, again.getString("id").also(ids::add))
            assertTrue(again.getBoolean("alreadyExists"))
            val ref = requireNotNull(SourceRef.from("knowledge", saved))
            assertEquals(body, read(ref).getString("text"))
            val actual = call("whale_knowledge_read", JSONObject().put("id", id))
            assertEquals(body, UnifiedRecallEngine.noteBody(actual.getString("text")))
            alarm = call("whale_reminder_set", JSONObject().put("text", topic + "交流会").put("delayMinutes", 3)).getString("id")
            val lead = CompanionDashboard(app).execute(JSONObject().put("operation", "personalPreparation"))
            assertEquals(alarm, lead.optString("id"))
            assertEquals(topic, lead.getString("label"))
            val packet = PersonalContext.collect(app, "whale-main", "帮我准备$topic", JSONArray(), System.currentTimeMillis())
            assertTrue(packet.sources.contains(ref))
            assertTrue(packet.evidence().contains("小岚带样本"))
            assertTrue(library.remove(id, library.findById(id)!!.getString("text")))
            val unavailable = read(ref)
            assertEquals("unavailable", unavailable.getString("state"))
            assertFalse(unavailable.has("text"))
        } finally {
            alarm?.let { schedule.remove(it) }
            for (id in ids) library.findById(id)?.takeIf { it.getString("text").contains(topic) }
                ?.let { library.remove(id, it.getString("text")) }
        }
    }

    @Test fun pendingChangesDoNotAffectOtherSessionsUntilReviewedAndOldCardsCannotOverwriteThem() {
        val memory = CompanionMemoryStore(app)
        val settings = CompanionStore(app)
        val previousAuto = settings.automaticAssistantMemory
        val previousBubble = settings.bubbleMemoryAccess
        val ids = mutableSetOf<String>()
        val dashboard = CompanionDashboard(app)
        fun save(text: String, target: String? = null): JSONObject {
            val result = call("whale_memory_save", JSONObject().put("text", text).put("supersedesId", target))
            ids.add(result.getString("id"))
            assertTrue(result.getBoolean("pending"))
            return result
        }
        fun review(record: JSONObject, action: String, edit: String? = null) = dashboard.execute(JSONObject()
            .put("operation", "personalMemory").put("id", record.getString("id"))
            .put("revision", record.getString("textRevision")).put("action", action).put("text", edit))
        fun lookup(session: String = "whale-main") = UnifiedRecallEngine.recall(app, topic, "memory",
            session = session, allowSemantic = false).getJSONArray("memories")
        fun find(rows: JSONArray, id: String) = (0 until rows.length()).map(rows::getJSONObject).singleOrNull { it.getString("id") == id }
        try {
            settings.automaticAssistantMemory = false
            val original = save("$topic 的简报先写路线。")
            val a = original.getString("id")
            assertNull(find(lookup(), a))
            assertEquals("pending", review(original, "read").getString("state"))
            assertEquals("confirmed", review(original, "approve").getString("state"))
            val first = requireNotNull(find(lookup(), a))
            val ref = requireNotNull(SourceRef.from("memory", first))
            assertEquals("current", read(ref).getString("state"))
            val discarded = save("$topic 的简报先写费用。", a)
            assertEquals("dismissed", review(discarded, "dismiss").getString("state"))
            assertEquals("current", read(ref).getString("state"))
            val next = save("$topic 的简报改为先写目的。", a)
            assertEquals(first.getString("text"), review(next, "read").getString("previous"))
            assertNull(find(lookup(), next.getString("id")))
            val corrected = "$topic 的简报先写结论，再写路线。"
            assertEquals("confirmed", review(next, "approve", corrected).getString("state"))
            assertEquals("confirmed", review(next, "read").getString("state"))
            assertEquals("unavailable", review(next, "dismiss").getString("state"))
            assertEquals("unavailable", read(ref).getString("state"))
            val other = lookup("whale-second")
            assertNull(find(other, a))
            assertEquals(corrected, find(other, next.getString("id"))?.getString("text"))
            val indexed = JSONObject(memory.execute(JSONObject().put("op", "search").put("query", topic).toString()))
            assertEquals(1, indexed.getInt("matchedCount"))
            settings.bubbleMemoryAccess = false
            assertEquals(0, lookup("whale-pet").length())
            assertFalse(tools.execute("whale_memory_search", JSONObject().put("query", topic).toString(), "whale-pet").ok)
            assertNotNull(find(lookup(), next.getString("id")))
        } finally {
            settings.bubbleMemoryAccess = previousBubble
            settings.automaticAssistantMemory = previousAuto
            for (id in ids) find(memory.listForUser(), id)?.takeIf { it.getString("text").startsWith(topic) }
                ?.let { memory.deleteForUser(id, it.toString()) }
        }
    }

    @Test fun aToDoKeepsItsActionableNoteInBothDetailViews() {
        val dashboard = CompanionDashboard(app)
        val note = "带收据和纸质行程单。"
        val added = call("whale_secretary_add", JSONObject().put("title", topic).put("note", note))
        val id = added.getString("id")
        fun item(operation: String) = dashboard.execute(JSONObject().put("operation", operation).put("taskId", id)
            .put("query", topic)).getJSONArray(if (operation == "taskList") "items" else "tasks").let { rows ->
                (0 until rows.length()).asSequence().map(rows::getJSONObject).single { it.getString("id") == id }
            }
        try {
            assertEquals(note, item("taskList").getString("note"))
            assertEquals(note, item("personalOverview").getString("note"))
            assertFalse(item("personalOverview").has("sourcePreview"))
            val packet = PersonalContext.collect(app, "whale-main", "帮我准备「$topic」，该带什么？", JSONArray(), System.currentTimeMillis())
            val ref = packet.sources.single { it.kind == "tasks" && it.id == id }
            assertTrue(packet.evidence().contains(note))
            assertEquals(note, read(ref).getString("text"))
            val settings = CompanionStore(app)
            val previousBubble = settings.bubbleMemoryAccess
            try {
                settings.bubbleMemoryAccess = false
                assertTrue(PersonalTasks.load(app, "whale-pet", topic).isEmpty())
                assertFalse(tools.execute("whale_secretary_list", JSONObject().put("query", topic).toString(), "whale-pet").ok)
            } finally {
                settings.bubbleMemoryAccess = previousBubble
            }
            UnifiedUnderstandingStore.open(app).use { data ->
                data.queue.secretary.execute(JSONObject().put("action", "update").put("id", id)
                    .put("expectedRevision", ref.revision).put("operationId", UUID.randomUUID().toString())
                    .put("note", "改成电子行程单。"), "whale-main")
            }
            val changed = read(ref)
            assertEquals("changed", changed.getString("state"))
            assertFalse(changed.has("text"))
        } finally {
            val saved = UnifiedUnderstandingStore.open(app).use { it.queue.secretary.public(id) }
            if (saved.optString("title") == topic) dashboard.execute(JSONObject().put("operation", "taskDelete")
                .put("id", id).put("expectedState", saved.getString("state")).put("expectedRevision", saved.getString("revision")))
        }
    }
}
