package io.deepseekharness.mobile.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** No model or network. Exercise the real dashboard and its private Android files. */
@RunWith(AndroidJUnit4::class)
class WorkerDeskDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val desk = WorkerDashboardStore(app)
    private val dashboard = CompanionDashboard(app)
    private val pool = WhaleNativeWorkerPool
    private val id = UUID.randomUUID().toString()
    private val runId = UUID.randomUUID().toString()
    private val title = "任务回归 " + id.take(5)
    private val release = CountDownLatch(1)

    private fun row(state: String, summary: String = "") = JSONObject()
        .put("id", id).put("title", title).put("state", state).put("summary", summary)
        .put("owner", "session-whale-task-desk").put("mode", "read")
        .put("createdAt", System.currentTimeMillis()).put("updatedAt", System.currentTimeMillis())

    private fun request(operation: String) = JSONObject().put("operation", operation).put("id", id)
    private fun item(): JSONObject {
        val list = dashboard.execute(request("workerList")).getJSONArray("workers")
        return (0 until list.length()).map(list::getJSONObject).single { it.getString("id") == id }
    }
    private fun detail() = dashboard.execute(request("workerDetail").put("offset", 0))
    private fun control(action: String, message: String = "", token: String = runId) = dashboard.execute(
        request("workerControl").put("runId", token).put("action", action).put("task", message),
    ).getBoolean("ok")

    private fun start() {
        val ready = CountDownLatch(1)
        desk.putNative(row("running").put("input", "原始要求").put("personalRequest", true), runId, start = true)
        pool.submit(title, id = id, runId = runId, userRequest = "原始要求") {
            pool.updateProgress(id, preview = "已处理第一部分")
            pool.setAttention(id, "还需要哪部分？")
            ready.countDown()
            release.await(10, TimeUnit.SECONDS)
            "已完成"
        }
        assertTrue(ready.await(4, TimeUnit.SECONDS))
    }

    @After fun cleanup() {
        release.countDown()
        pool.cancel(id)
        pool.remove(id)
        WhaleLongTaskStore.markTerminal(app, id, "cancelled")
        desk.deleteWorker(id)
        desk.acknowledge(id)
    }

    @Test fun replyAndStopAddressOnlyThisRunAndKeepThePartialOutputOnDisk() {
        start()
        assertEquals("attention", item().getString("status"))
        assertFalse(item().has("userRequest"))
        assertEquals("原始要求", detail().getString("userRequest"))
        assertTrue(detail().getBoolean("canReply"))
        assertFalse(control("add", "旧输入", token = "previous"))
        assertFalse(control("cancel", token = "previous"))
        assertFalse(WorkerDesk.stop(app, id.take(8)))
        assertTrue(control("add", "再加目录"))
        assertEquals(listOf("再加目录"), pool.unreadFollowups(id).map { it.second })
        assertTrue(control("cancel"))
        assertFalse(control("add", "迟到的输入"))
        assertFalse(control("cancel"))
        assertFalse(control("resume", "继续"))
        assertEquals("cancelled", item().getString("status"))
        assertFalse(detail().getBoolean("canReply"))
        pool.remove(id)
        desk.putNative(row("running", "迟到的进度"), runId)
        desk.putNative(row("done", "迟到的完成"), runId)
        val stopped = detail()
        assertEquals("cancelled", stopped.getString("status"))
        assertEquals("已处理第一部分", stopped.getString("output"))
        assertEquals("原始要求", stopped.getString("userRequest"))
        assertFalse(stopped.getBoolean("canStop"))
        assertEquals("cancelled", item().getString("status"))
    }

    @Test fun aLongResultIsAvailableOnDemandAfterThePoolExpires() {
        val result = "完整的报告段落。".repeat(1000) + "报告结束"
        desk.putNative(row("queued").put("input", "不要传到列表中的原始提示"), runId, start = true)
        desk.putNative(row("done", result), runId)
        val preview = item()
        assertTrue(preview.getString("summary").length <= 400)
        assertFalse(preview.has("input"))
        assertFalse(preview.has("output"))
        assertFalse(detail().has("userRequest"))
        assertEquals(result, detail().getString("output"))
        assertFalse(control("cancel"))
        assertFalse(control("add", "不要重复发起"))
        assertEquals("done", item().getString("status"))
        val next = UUID.randomUUID().toString()
        desk.putNative(row("running"), next, start = true)
        desk.putNative(row("failed", "旧任务的晚到错误"), runId)
        assertEquals(next, detail().getString("runId"))
        assertEquals("interrupted", detail().getString("status"))
    }

    @Test fun delayedProgressCannotDropAnAnswerOrRecreateACancelledCheckpoint() {
        val cp = WhaleLongTaskStore.Checkpoint(
            id, title, "原任务", "read", "session-whale-task-desk", 1, 6, "摘要", 0,
            "running", System.currentTimeMillis(), userRequest = "用户原话",
        )
        WhaleLongTaskStore.save(app, cp)
        WhaleLongTaskStore.appendDeliveredInput(app, id, "ask", "先完成最后一部分")
        WhaleLongTaskStore.saveProgress(app, cp.copy(progressDigest = "已生成部分正文"))
        assertEquals("用户原话", WhaleLongTaskStore.read(app, id)!!.userRequest)
        assertEquals("先完成最后一部分", WhaleLongTaskStore.read(app, id)!!.unreadInputs().single().second)
        WhaleLongTaskStore.markTerminal(app, id, "paused")
        desk.putNative(row("paused", "需要补充"), runId, start = true)
        assertTrue(detail().getBoolean("canResume"))
        assertFalse(control("resume", "继续", token = "old"))
        WhaleLongTaskStore.markTerminal(app, id, "cancelled")
        WhaleLongTaskStore.saveProgress(app, cp)
        assertNull(WhaleLongTaskStore.read(app, id))
        assertFalse(detail().getBoolean("canResume"))
    }

    @Test fun tooLongOrEmptyRequestsAreNotDispatchedOrSilentlyShortened() {
        for (task in listOf(" ", "x".repeat(2001))) {
            val submission = request("workerSubmit").put("task", task).put("mode", "read")
            assertTrue(runCatching { dashboard.execute(submission) }.exceptionOrNull() is IllegalArgumentException)
        }
        start()
        assertTrue(runCatching { control("add", "x".repeat(601)) }.isFailure)
        assertTrue(runCatching { control("add", "   ") }.isFailure)
        assertTrue(pool.unreadFollowups(id).isEmpty())
    }
}
