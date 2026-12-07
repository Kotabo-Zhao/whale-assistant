package io.deepseekharness.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmokeOnboardingTest {
    @Test
    fun skipAppliesOnlyToDebuggableBuildsThatAskForIt() {
        assertTrue(SmokeOnboarding.shouldApply(debuggable = true, skipRequested = true))
        assertFalse(SmokeOnboarding.shouldApply(debuggable = false, skipRequested = true))
        assertFalse(SmokeOnboarding.shouldApply(debuggable = true, skipRequested = false))
        assertFalse(SmokeOnboarding.shouldApply(debuggable = false, skipRequested = false))
    }

    @Test
    fun probeMarksOnboardingDoneAndPrefersTheAccountPageOverTheHiddenChat() {
        val script = SmokeOnboarding.probeScript()
        assertTrue(script.contains("localStorage.setItem('${SmokeOnboarding.ONBOARDING_STORAGE_KEY}','1')"))
        assertTrue(script.contains(".onboarding-dialog"))
        assertTrue(script.contains("location.reload()"))
        val account = script.indexOf(".account-workspace")
        val chat = script.indexOf(".whale-chat-screen")
        assertTrue(account in 0 until chat)
    }

    @Test
    fun probeResultBecomesAnAccessibilityMarker() {
        assertEquals("chat", SmokeOnboarding.parseProbe("\"chat\""))
        assertEquals("account", SmokeOnboarding.parseProbe("\"account\""))
        assertEquals("onboarding", SmokeOnboarding.parseProbe("\"onboarding\""))
        assertEquals("pending", SmokeOnboarding.parseProbe(null))
        assertEquals("pending", SmokeOnboarding.parseProbe("\"nope\""))
        assertEquals(SmokeOnboarding.MARKER_CHAT, SmokeOnboarding.contentMarker("chat"))
        assertEquals(SmokeOnboarding.MARKER_ACCOUNT, SmokeOnboarding.contentMarker("account"))
        assertEquals("whale-page:onboarding", SmokeOnboarding.contentMarker("onboarding"))
        assertEquals("whale-page:pending", SmokeOnboarding.contentMarker("pending"))
    }
}
