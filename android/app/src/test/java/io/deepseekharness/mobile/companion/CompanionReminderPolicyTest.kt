package io.deepseekharness.mobile.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionReminderPolicyTest {
    @Test fun aRefreshMayRecoverOnlyTheRecentDueOccurrence() {
        assertFalse(CompanionReminderPolicy.justDue(5_001, 5_000))
        assertTrue(CompanionReminderPolicy.justDue(5_000, 5_000))
        assertTrue(CompanionReminderPolicy.justDue(5_000, 125_000))
        assertFalse(CompanionReminderPolicy.justDue(5_000, 125_001))
        assertFalse(CompanionReminderPolicy.justDue(0, 1))
    }

    @Test fun futureAndMissedBoundariesAreDistinct() {
        assertFalse(CompanionReminderPolicy.isFuture(11_000, 1_000))
        assertTrue(CompanionReminderPolicy.isFuture(11_001, 1_000))
        assertTrue(CompanionReminderPolicy.isMissed(1_000, 1_000))
        assertFalse(CompanionReminderPolicy.isMissed(1_001, 1_000))
    }
}
