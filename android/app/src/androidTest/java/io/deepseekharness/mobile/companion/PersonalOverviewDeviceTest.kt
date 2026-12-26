package io.deepseekharness.mobile.companion

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.deepseekharness.mobile.MainActivity
import io.deepseekharness.mobile.WhaleShortcuts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PersonalOverviewDeviceTest {
    @Test fun reminderToolsShareTheAgendaAndRejectStaleUpdates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tools = WhaleNativeToolRegistry(context)
        val dashboard = CompanionDashboard(context)
        val title = "取样书" + java.util.UUID.randomUUID().toString().filter { it in 'a'..'f' }.take(7)
        val installed = tools.toolSchemas("明天有什么安排")
        val names = (0 until installed.length()).map { installed.getJSONObject(it).getJSONObject("function").getString("name") }
        assertEquals(21, names.size)
        assertTrue(names.containsAll(listOf("whale_reminder_list", "whale_reminder_set")))
        assertTrue(tools.isMutating("whale_reminder_set"))
        assertFalse(tools.isMutating("whale_reminder_list"))
        val ids = mutableSetOf<String>()
        try {
            fun insert(fields: JSONObject): JSONObject {
                val outcome = tools.execute("whale_reminder_set", fields.put("text", title).toString())
                assertTrue(outcome.payload, outcome.ok)
                return JSONObject(outcome.payload).also { ids.add(it.getString("id")) }
            }
            val initial = insert(JSONObject().put("delayMinutes", 120))
            val again = insert(JSONObject().put("delayMinutes", 120))
            assertEquals(initial.getString("id"), again.getString("id"))
            assertEquals("unchanged", again.getString("change"))
            val weekly = insert(JSONObject().put("repeat", "weekly").put("weekday", 5).put("time", "16:00"))
            assertEquals("routines", weekly.getString("kind"))
            val query = JSONObject().put("query", title)
            val result = tools.execute("whale_call", JSONObject().put("tool", "whale_reminder_list").put("args", query).toString())
            assertTrue(result.payload, result.ok)
            val found = JSONObject(result.payload).getJSONArray("items")
            assertEquals(2, found.length())
            val ref = initial.getString("ref")
            assertTrue((0 until found.length()).any { found.getJSONObject(it).getString("ref") == ref })
            val change = JSONObject().put("ref", ref).put("date", "tomorrow").put("time", "08:30")
            val updated = insert(change)
            assertEquals("updated", updated.getString("change"))
            assertEquals(initial.getString("id"), updated.getString("id"))
            assertTrue(updated.getString("localTime").endsWith("T08:30"))
            assertFalse(tools.execute("whale_reminder_set", change.toString()).ok)
            assertFalse(tools.execute("whale_secretary_add", JSONObject().put("title", title).put("time", "12:00").toString()).ok)
            val delay = JSONObject().put("ref", updated.getString("ref")).put("shiftMinutes", 35)
            val later = insert(delay)
            assertEquals(initial.getString("id"), later.getString("id"))
            assertTrue(later.getString("localTime").endsWith("T09:05"))
            assertFalse(tools.execute("whale_reminder_set", delay.toString()).ok)
            val early = insert(JSONObject().put("ref", weekly.getString("ref")).put("shiftMinutes", -30))
            assertEquals(weekly.getString("id"), early.getString("id"))
            assertEquals(5, early.getInt("weekday"))
            assertTrue(early.getString("localTime").endsWith("T15:30"))
            val after = JSONObject(tools.execute("whale_reminder_list", query.toString()).payload)
            assertEquals(2, after.getJSONArray("items").length())
            val agenda = dashboard.execute(JSONObject().put("operation", "personalOverview"))
            for ((kind, item) in listOf("reminders" to updated, "routines" to weekly)) {
                val rows = agenda.getJSONArray(kind)
                assertTrue((0 until rows.length()).any { rows.getJSONObject(it).getString("id") == item.getString("id") })
            }
        } finally {
            ids.forEach {
                CompanionReminder(context).remove(it)
                CompanionRecurringReminder(context).remove(it)
            }
        }
    }

    @Test fun automaticToolsRestoresTheOldChoiceAndLeavesOtherPermissionsAlone() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = CompanionStore(context)
        val memory = CompanionMemoryStore(context)
        val prefs = context.getSharedPreferences("companion_private_v1", android.content.Context.MODE_PRIVATE)
        val prior = listOf("bubble_permission_preset", "bubble_permission_before_auto").associateWith { prefs.getString(it, null) }
        val flags = AssistantControls.read(store, memory)
        val observation = listOf(store.automaticUsageMemory, store.automaticNotificationMemory, store.backgroundUnderstanding)
        try {
            for (selected in listOf("read-only", "workspace-write", "default")) {
                store.bubblePermissionPreset = selected
                AssistantControls.update(context, store, AssistantControls.TOOLS, false)
                assertEquals(selected, store.bubblePermissionPreset)
                AssistantControls.update(context, store, AssistantControls.TOOLS, true)
                assertEquals(flags.copy(tools = true), AssistantControls.read(store, memory))
                assertEquals("danger-full-access", store.bubblePermissionPreset)
                AssistantControls.update(context, store, AssistantControls.TOOLS, false)
                assertEquals(selected, store.bubblePermissionPreset)
                assertEquals(flags.copy(tools = false), AssistantControls.read(store, memory))
                assertEquals(observation, listOf(store.automaticUsageMemory, store.automaticNotificationMemory, store.backgroundUnderstanding))
            }
        } finally {
            val editor = prefs.edit()
            prior.forEach { (key, value) -> editor.putString(key, value) }
            assertTrue(editor.commit())
        }
    }

    @Test fun manualTodoHasOneIdentityAcrossTheHomePageAndExistingLedger() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dashboard = CompanionDashboard(context)
        val suffix = java.util.UUID.randomUUID().toString().filter { it in 'a'..'f' }.take(10)
        val title = "给猫换水 $suffix"
        fun add(value: String) = dashboard.execute(JSONObject().put("operation", "taskAdd").put("text", value))
        assertEquals("INVALID_TITLE", add(" ").getString("code"))
        assertEquals("INVALID_TITLE", add("一".repeat(141)).getString("code"))
        assertEquals("SENSITIVE_TITLE", add("验证码 231456").getString("code"))
        val saved = add("  $title  ")
        val id = saved.getString("id")
        val revision = saved.getString("revision")
        fun row(operation: String, key: String): JSONObject? {
            val rows = dashboard.execute(JSONObject().put("operation", operation)).getJSONArray(key)
            return (0 until rows.length()).map(rows::getJSONObject).singleOrNull { it.getString("id") == id }
        }
        fun delete(rev: String, state: String) = dashboard.execute(JSONObject().put("operation", "taskDelete")
            .put("id", id).put("expectedState", state).put("expectedRevision", rev))
        try {
            assertEquals("TASK_EXISTS", add(title).getString("code"))
            fun matches(state: String, query: String): Boolean {
                val rows = dashboard.execute(JSONObject().put("operation", "taskList")
                    .put("state", state).put("query", query)).getJSONArray("items")
                return (0 until rows.length()).any { rows.getJSONObject(it).getString("id") == id }
            }
            assertTrue(matches("open", "给猫换水"))
            assertFalse(matches("done", title))
            assertFalse(matches("all", "%"))
            assertFalse(matches("open", "_"))
            val home = checkNotNull(row("personalOverview", "tasks"))
            assertEquals(title, home.getString("title"))
            assertEquals(revision, home.getString("revision"))
            assertEquals(0L, home.getLong("at"))
            val item = checkNotNull(row("taskList", "items"))
            assertEquals("conversation", item.getString("sourceKind"))
            assertTrue(item.getString("sourcePreview").isEmpty())
            assertEquals(revision, item.getString("revision"))
            val change = JSONObject().put("operation", "taskUpdate").put("id", id)
                .put("expectedState", "open").put("expectedRevision", revision).put("state", "done")
            val result = dashboard.execute(change)
            assertTrue(result.getBoolean("ok"))
            assertTrue(row("personalOverview", "tasks") == null)
            assertTrue(matches("done", title))
            assertFalse(matches("open", title))
            assertTrue(runCatching { dashboard.execute(change) }.isFailure)
            assertTrue(runCatching { delete(revision, "open") }.isFailure)
            assertTrue(delete(result.getString("revision"), "done").getBoolean("ok"))
            assertTrue(row("taskList", "items") == null)
        } finally {
            row("taskList", "items")?.let { delete(it.getString("revision"), it.getString("state")) }
        }
    }

    @Test fun receiptsCanOnlyUndoTheOriginalReminder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dashboard = CompanionDashboard(context)
        val at = System.currentTimeMillis() + 3_600_000
        val clock = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        for (repeat in listOf(false, true)) {
            val prefix = if (repeat) "recurring" else "reminder"
            fun request(name: String) = JSONObject().put("operation", prefix + name)
                .put("hour", clock.hour).put("minute", clock.minute).put("weekday", 0).put("at", at)
            val receipt = dashboard.execute(request("Add").put("text", "Preview test"))
            val id = receipt.getString("id")
            val original = receipt.getString("review")
            fun find(): JSONObject? {
                val rows = if (repeat) CompanionRecurringReminder(context).list() else CompanionReminder(context).list()
                return (0 until rows.length()).map { rows.getJSONObject(it) }.find { it.getString("id") == id }
            }
            fun remove(expected: String) = dashboard.execute(request("Delete").put("id", id).put("expected", expected))
            try {
                assertEquals(original, find()?.toString())
                assertEquals(CompanionReminderHealth.read(context).name, receipt.getString("notificationStatus"))
                dashboard.execute(request(if (repeat) "Edit" else "Move").put("id", id)
                    .put("expected", original).put("text", "Edited test"))
                assertTrue(runCatching { remove(original) }.isFailure)
                val updated = checkNotNull(find())
                assertEquals("Edited test", updated.getString("text"))
                assertTrue(remove(updated.toString()).getBoolean("ok"))
                assertTrue(find() == null)
            } finally {
                find()?.let { remove(it.toString()) }
            }
        }
    }

    @Test fun agendaDoesNotDuplicateLinkedRemindersOrDiscardReviewVersions() {
        fun reminder(id: String) = JSONObject().put("id", id).put("text", "Travel")
            .put("state", "scheduled").put("at", 115L).put("nextAt", 290L)
        val once = reminder("own")
        val source = JSONArray().put(once).put(reminder("linked").put("linkedItem", true))
            .put(reminder("job").put("entrust", true)).put(reminder("removed").put("state", "cancelled"))
        val rows = PersonalOverview.reminders(source, false)
        assertEquals(1, rows.length())
        assertEquals(115L, rows.getJSONObject(0).getLong("at"))
        assertEquals(once.toString(), rows.getJSONObject(0).getString("review"))
        assertEquals(290L, PersonalOverview.reminders(source, true).getJSONObject(0).getLong("at"))
        assertEquals(4, source.length())
    }

    @Test fun reviewBeatsConflictAndWorkMetadataStaysOutOfTheDashboard() {
        fun job(id: String) = JSONObject().put("id", id).put("session", "demo-session")
            .put("title", "Packing").put("state", "open").put("conflict", true)
        val source = JSONArray().put(job("approved").put("execution", JSONObject().put("state", "approval")))
            .put(job("decide").put("link", JSONObject().put("question", "Which train?").put("unread", true)))
            .put(job("overlap").put("work", JSONObject().put("unread", true).put("internal", "private")))
            .put(job("old").put("state", "done"))
        val rows = PersonalOverview.errands(source)
        assertEquals(3, rows.length())
        assertEquals("approval", rows.getJSONObject(0).getString("state"))
        assertEquals("question", rows.getJSONObject(1).getString("state"))
        assertEquals("Which train?", rows.getJSONObject(1).getString("hint"))
        assertEquals("conflict", rows.getJSONObject(2).getString("state"))
        assertFalse(rows.toString().contains("private"))
    }

    private class Shell(private val scenario: ActivityScenario<MainActivity>) {
        fun checkJs(script: String): Boolean {
            val done = CountDownLatch(1)
            var value = false
            scenario.onActivity { main ->
                main.bridge.webView.evaluateJavascript(script) {
                    value = it == "true"
                    done.countDown()
                }
            }
            assertTrue("WebView did not answer", done.await(5, TimeUnit.SECONDS))
            return value
        }
        fun awaitJs(condition: String) {
            val end = SystemClock.elapsedRealtime() + 15_000
            do {
                if (checkJs(condition)) return
                Thread.sleep(100)
            } while (SystemClock.elapsedRealtime() < end)
            fail("Missing UI condition: $condition")
        }
        fun closeSheet() {
            assertTrue(checkJs("document.querySelector('dialog[open] header button').click() === undefined"))
            awaitJs("!document.querySelector('dialog[open]')")
        }
    }

    @Test fun movingOrRemovingAnAwakeReminderDropsItsQueuedCallback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val action = "${app.packageName}.test.REMINDER_TICK"
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val delivered = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val item = requireNotNull(intent.getStringExtra("item"))
                seen.add(item)
                if (item == "due") delivered.countDown()
            }
        }
        fun operation(name: String) = PendingIntent.getBroadcast(
            app, name.hashCode(), Intent(action).setPackage(app.packageName).putExtra("item", name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val moved = operation("moved")
        val removed = operation("removed")
        val due = operation("due")
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            instrumentation.runOnMainSync {
                val now = System.currentTimeMillis()
                ReminderClock.arm(moved, now)
                ReminderClock.arm(removed, now)
                // New instances with the same broadcast identity must replace the old ones.
                ReminderClock.arm(operation("moved"), now + 3_600_000)
                ReminderClock.cancel(null, operation("removed"))
                ReminderClock.arm(due, now)
            }
            assertTrue(delivered.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals(listOf("due"), seen.toList())
        } finally {
            for (item in listOf(moved, removed, due)) {
                ReminderClock.cancel(null, item)
                item.cancel()
            }
            app.unregisterReceiver(receiver)
        }
    }

    @Test fun notificationOpensTheCurrentReminderOnlyAndRejectsEarlyDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val once = CompanionReminder(context)
        val scheduled = System.currentTimeMillis() + 3_600_000
        val original = once.add("Notification test", scheduled)
        val id = original.getString("id")
        try {
            val intent = WhaleShortcuts.reminder(context, id, false)
            assertEquals("agenda/reminders/$id", WhaleShortcuts.destination(context, intent))
            assertEquals("agenda/routines/$id", WhaleShortcuts.destination(context, WhaleShortcuts.reminder(context, id, true)))
            assertEquals("agenda/tasks/$id", WhaleShortcuts.destination(context, WhaleShortcuts.reminder(context, id, false, linked = true)))
            assertEquals("agenda", WhaleShortcuts.destination(context, WhaleShortcuts.reminder(context, "../../invalid", true)))
            assertEquals(null, WhaleShortcuts.destination(context, Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
            once.editReviewed(id, original.toString(), "Moved notification", scheduled + 60_000)
            once.deliver(id)
            // ActivityScenario adds CLEAR_TASK to its launch intent. Keep the warm tap independent.
            ActivityScenario.launch<MainActivity>(Intent(intent)).use { scenario ->
                val shell = Shell(scenario)
                shell.awaitJs("document.querySelector('dialog[open] .tide-detail-title')?.textContent === 'Moved notification'")
                shell.closeSheet()
                scenario.onActivity { it.startActivity(intent) }
                shell.awaitJs("document.querySelector('dialog[open] .tide-detail-title')?.textContent === 'Moved notification'")
                shell.closeSheet()
                scenario.onActivity { assertTrue(it.consumeShortcut() == null) }
            }
            val items = once.list()
            val item = (0 until items.length()).map { items.getJSONObject(it) }.single { it.getString("id") == id }
            assertEquals("scheduled", item.getString("state"))
            assertEquals(scheduled + 60_000, item.getLong("at"))
        } finally {
            once.remove(id)
        }
    }

    @Test fun launcherShortcutsSurviveColdStartAndNeverSubmitOrReplaceDrafts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun shortcut(key: String) = Intent(context, MainActivity::class.java)
            .setAction("${context.packageName}.open.$key")
            .putExtra("prompt", "This extra must be ignored")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ActivityScenario.launch<MainActivity>(shortcut("note")).use { scenario ->
            val shell = Shell(scenario)
            shell.awaitJs("document.querySelector('dialog[open] textarea')?.value === ''")
            shell.closeSheet()
            assertTrue(shell.checkJs("(() => { window.beforeShortcut = document.querySelector('.whale-chat-composer textarea').value; return true })()"))
            scenario.onActivity { it.startActivity(shortcut("remind")) }
            shell.awaitJs("document.querySelector('dialog[open] input[type=text]')?.value === ''")
            shell.closeSheet()
            scenario.onActivity { it.startActivity(shortcut("agenda")) }
            shell.awaitJs("!!document.querySelector('.tide-agenda .tide-add')")
            scenario.onActivity { it.startActivity(shortcut("guide")) }
            shell.awaitJs("!!document.querySelector('dialog[open] .tide-form')")
            shell.closeSheet()
            shell.awaitJs("document.querySelector('.whale-chat-composer textarea')?.value === window.beforeShortcut")
            scenario.onActivity {
                assertTrue(it.consumeShortcut() == null)
                assertTrue(WhaleShortcuts.destination(it, shortcut("unknown")) == null)
                assertTrue(WhaleShortcuts.destination(it, shortcut("guide").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)) == null)
            }
        }
    }

    /** Exercise the actual packaged WebView. No API key, write, contact or notification required. */
    @Test fun simpleHomePreviewsReminderAndKeepsDraftWhenDismissed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val shell = Shell(scenario)
            shell.awaitJs("!!document.querySelector('.whale-chat-composer textarea')")
            assertTrue(shell.checkJs("document.querySelectorAll('.bottom-navigation button, .sidebar-nav button').length === 4"))
            if (!shell.checkJs("!!document.querySelector('.daily-calendar')")) {
                shell.awaitJs("!!document.querySelector('.chat-new-session:enabled')")
                assertTrue(shell.checkJs("document.querySelector('.chat-new-session').click() === undefined"))
            }
            shell.awaitJs("!!document.querySelector('.daily-calendar')")
            assertTrue(shell.checkJs("""
                (() => {
                    const field = document.querySelector('.whale-chat-composer textarea')
                    const write = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set
                    write.call(field, '明天下午三点二十五分提醒我带伞')
                    field.dispatchEvent(new Event('input', { bubbles: true }))
                    return true
                })()
            """.trimIndent()))
            shell.awaitJs("document.querySelector('.local-edit small')?.textContent === '带伞'")
            assertTrue(shell.checkJs("document.querySelector('.local-edit strong').textContent.includes('15:25')"))
            assertTrue(shell.checkJs("!!document.querySelector('.whale-chat-composer .is-save')"))
            assertTrue(shell.checkJs("document.querySelector('.local-edit').click() === undefined"))
            shell.awaitJs("document.querySelector('dialog[open] input[type=text]')?.value === '带伞'")
            assertTrue(shell.checkJs("document.querySelector('dialog input[type=datetime-local]').value.endsWith('T15:25')"))
            assertTrue(shell.checkJs("document.querySelector('dialog header button').click() === undefined"))
            shell.awaitJs("!document.querySelector('dialog[open]') && document.querySelector('.whale-chat-composer textarea')?.value === '明天下午三点二十五分提醒我带伞'")
            assertTrue(shell.checkJs("document.querySelector('.daily-calendar').click() === undefined"))
            shell.awaitJs("!!document.querySelector('.tide-agenda .tide-add')")
            assertTrue(shell.checkJs("document.querySelector('.tide-agenda .tide-title-row button').click() === undefined"))
            shell.awaitJs("!!document.querySelector('.daily-welcome') && document.querySelector('.whale-chat-composer textarea')?.value === '明天下午三点二十五分提醒我带伞'")
        }
    }
}
