package io.deepseekharness.mobile.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ApprovalCardDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val session = "check-" + UUID.randomUUID()

    @Test fun chatAndOverlayCanClaimARequestOnlyOnce() {
        val id = WhaleApprovalGate.park(context, session, "whale_device_battery", "{}", "Local reading")
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val attempts = listOf(true, true).map { accept ->
                pool.submit<WhaleApprovalGate.Choice> {
                    start.await()
                    WhaleApprovalGate.choose(context, id, accept)
                }
            }
            start.countDown()
            val claims = attempts.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, claims.count { it.work?.id == id })
            WhaleApprovalGate.close(context, id, "accepted")
            assertEquals("already", WhaleApprovalGate.choose(context, id, false).status)
            assertTrue(claims.none { it.declinedNow })
        } finally {
            pool.shutdownNow()
            WhaleApprovalGate.close(context, id, "cancelled")
        }
    }

    @Test fun missingAnswerDoesNotConsumeTheCardAndFailureCannotBeReplayedOrRemembered() {
        val dashboard = CompanionDashboard(context)
        val args = JSONObject().put("id", UUID.randomUUID().toString()).toString()
        val tool = "whale_knowledge_read"
        val id = WhaleApprovalGate.park(context, session, tool, args, "Absent item")
        val choice = JSONObject().put("operation", "resolveToolApproval").put("id", id)
        try {
            assertFalse(dashboard.execute(choice).getBoolean("executed"))
            assertEquals("pending", WhaleApprovalGate.stateOf(context, id))
            val failed = dashboard.execute(choice.put("accept", true))
            assertFalse(failed.getBoolean("ok"))
            assertEquals("failed", failed.getString("status"))
            assertFalse(WhaleApprovalGate.isApproved(context, session, tool, args))
            val again = dashboard.execute(choice)
            assertEquals("failed", again.getString("status"))
            assertFalse(again.getBoolean("executed"))
            assertEquals("failed", WhaleApprovalGate.stateOf(context, id))
        } finally {
            WhaleApprovalGate.close(context, id, "cancelled")
            WhaleSuperagentRelay.settleOutbox(context, "approval-failed:$id")
        }
    }
}
