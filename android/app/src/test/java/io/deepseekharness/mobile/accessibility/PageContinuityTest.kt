package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PageContinuityTest {
    private fun page(t: String,kind: String = "text",recipient: String = "甲",window: Int = 2) =
        PageContinuity.inspect(JSONObject().put("packageName","example.forms").put("window",window)
            .put("items",JSONArray().put(JSONObject().put("kind",kind).put("value",t))
                .put(JSONObject().put("kind","text").put("value",recipient))))

    @Test fun clocksOnlyRelaxReadAndReversibleFillNotApprovalOrCommit() {
        val before = page("倒计时 12秒")
        val now = page("倒计时 11秒")
        assertNotEquals(before.getString("seal"),now.getString("seal"))
        assertTrue(PageContinuity.accepts(now,before,"formWrite"))
        assertFalse(PageContinuity.accepts(now,before,"formApprovedClick"))
        assertFalse(PageContinuity.accepts(now,before,"commit"))
        for (kind in listOf("button","field")) {
            assertFalse(PageContinuity.accepts(page("12:00:01",kind),page("12:00:00",kind),"formWrite"))
        }
        for (changed in listOf(page("倒计时 10秒",recipient = "乙"),page("倒计时 10秒",window = 3),
                page("倒计时 #秒"),page("金额 12元"))) {
            assertFalse(PageContinuity.accepts(changed,before,"formWrite"))
        }
        assertNotEquals(PageContinuity.key(page("金额 12元")),PageContinuity.key(page("金额 13元")))
    }

    @Test fun timerDoesNotMakeAListMoveButEntriesAndRealContentDo() {
        fun view(t: String,entry: String = "下一页",line: String = "第一节") =
            JSONObject().put("lines",JSONArray().put(t).put(line))
                .put("items",JSONArray().put(JSONObject().put("label",entry)
                    .put("regionLines",JSONArray().put(t)))).toString()
        val a = view("12:30:04")
        assertTrue(PageContinuity.sameBrowse(a,view("12:30:05")))
        assertFalse(PageContinuity.sameBrowse(a,view("12:30:05",entry = "完成")))
        assertFalse(PageContinuity.sameBrowse(a,view("12:30:05",line = "第二节")))
        assertFalse(PageContinuity.sameBrowse(a,"garbage"))
    }

    @Test fun transientGapsRequireTwoNewReadsAndNeverRetryASensitiveOrWrongWindow() {
        var calls = 0
        val a = page("12:00:01")
        val b = page("12:00:02")
        fun fail(code: String) = DeviceCommandResult(false,1,"",false,code)
        val latest = PageContinuity.awaitStable({},{}) {
            when (++calls) {
                2 -> fail("FORM_STALE")
                3 -> fail("ACCESSIBILITY_WINDOW_INCOMPLETE")
                else -> DeviceCommandResult(true,0,(if (calls == 5) b else a).toString(),false,null)
            }
        }
        assertEquals(5,calls)
        assertEquals(b.getString("seal"),latest.getString("seal"))
        for (code in listOf("FORM_FOREGROUND","FORM_LOCKED","FORM_RESTRICTED","ACCESSIBILITY_SENSITIVE_WINDOW","FORM_STALE")) {
            calls = 0
            val error = runCatching { PageContinuity.awaitStable({},{}) { calls++; fail(code) } }.exceptionOrNull()
            assertTrue(error is PageContinuity.ReadFailure)
            assertEquals(if (code == "FORM_STALE") 10 else 1,calls)
        }
    }
}
