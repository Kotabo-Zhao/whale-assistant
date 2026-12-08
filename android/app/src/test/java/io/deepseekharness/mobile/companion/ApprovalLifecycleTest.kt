package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalLifecycleTest {
    @Test
    fun pendingExpiresAndAFinishedCardDoesNotExecute() {
        val now = 1_000_000L
        assertEquals("pending", ApprovalLifecycle.pendingState(now, now + 1_000L))
        assertEquals("expired", ApprovalLifecycle.pendingState(now, now + ApprovalLifecycle.PENDING_TTL_MS))
        assertEquals("pending", ApprovalLifecycle.pendingState(0L, now + ApprovalLifecycle.PENDING_TTL_MS))

        val accept = ApprovalLifecycle.resolveTap("pending", true)
        assertTrue(accept.execute)
        assertEquals("accepted", accept.next)
        assertFalse(accept.already)

        val decline = ApprovalLifecycle.resolveTap("pending", false)
        assertFalse(decline.execute)
        assertEquals("declined", decline.next)

        listOf("expired", "cancelled", "completed", "stale").forEach { state ->
            val tap = ApprovalLifecycle.resolveTap(state, true)
            assertFalse(state, tap.execute)
            assertEquals(state, tap.next)
            assertFalse(tap.already)
        }

        val again = ApprovalLifecycle.resolveTap("accepted", true)
        assertFalse(again.execute)
        assertTrue(again.already)
        assertEquals("accepted", again.next)
    }
}
