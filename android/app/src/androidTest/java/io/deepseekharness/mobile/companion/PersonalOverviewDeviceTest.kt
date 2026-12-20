package io.deepseekharness.mobile.companion

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.deepseekharness.mobile.MainActivity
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

    /** Exercise the actual packaged WebView. No API key, write, contact or notification required. */
    @Test fun simpleHomePreviewsReminderAndKeepsDraftWhenDismissed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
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
            awaitJs("!!document.querySelector('.tide-today .tide-ask textarea')")
            assertTrue(checkJs("document.querySelectorAll('.tide-bar button').length === 3"))
            assertTrue(checkJs("""
                (() => {
                    const field = document.querySelector('.tide-ask textarea')
                    const write = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set
                    write.call(field, '明天下午三点二十五分提醒我带伞')
                    field.dispatchEvent(new Event('input', { bubbles: true }))
                    return true
                })()
            """.trimIndent()))
            awaitJs("!!document.querySelector('.tide-ask [type=submit]')")
            assertTrue(checkJs("document.querySelector('.tide-ask [type=submit]').click() === undefined"))
            awaitJs("document.querySelector('dialog[open] input[type=text]')?.value === '带伞'")
            assertTrue(checkJs("document.querySelector('dialog input[type=datetime-local]').value.endsWith('T15:25')"))
            assertTrue(checkJs("document.querySelector('dialog header button').click() === undefined"))
            awaitJs("!document.querySelector('dialog[open]') && document.querySelector('.tide-ask textarea')?.value === '明天下午三点二十五分提醒我带伞'")
            assertTrue(checkJs("document.querySelectorAll('.tide-bar button')[1].click() === undefined"))
            awaitJs("!!document.querySelector('.tide-agenda .tide-add')")
            assertTrue(checkJs("document.querySelector('.tide-agenda .tide-back').click() === undefined"))
            awaitJs("document.querySelector('.tide-today textarea')?.value === '明天下午三点二十五分提醒我带伞'")
        }
    }
}
