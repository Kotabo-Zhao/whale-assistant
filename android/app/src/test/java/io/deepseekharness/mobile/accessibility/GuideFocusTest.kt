package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.GuideFocus.Decision.*
import io.deepseekharness.mobile.accessibility.GuideFocus.Foreground
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideFocusTest {
    private val top = Foreground(42, active = true, keyboard = false)
    private val gate = GuideFocus(42, 100, true)

    @Test fun imeMayHideBeforeTheAppHasFocusAndTheLastLayoutEventArrives() {
        assertEquals(WAIT, gate.check(115, top.copy(keyboard = true), false))
        assertEquals(WAIT, gate.check(200, top.copy(active = false), false))
        assertEquals(WAIT, gate.check(260, top, true))
        assertEquals(WAIT, gate.check(320, top, false))
        gate.layout(42, 360)
        gate.layout(42, 150)
        assertEquals(WAIT, gate.check(440, top, false))
        gate.layout(29, 455)
        assertEquals(READY, gate.check(495, top, false))
    }

    @Test fun animationsAreBoundedButMissingFocusIsNeverAssumed() {
        gate.layout(42, 550)
        assertEquals(WAIT, gate.check(550, top, false))
        gate.layout(42, 750)
        assertEquals(READY, gate.check(750, top, false))
        assertEquals(WAIT, gate.check(980, null, false))
        assertEquals(WAIT, gate.check(1450, top.copy(keyboard = true), false))
        assertEquals(CHANGED, gate.check(1520, top, false))
    }

    @Test fun neverMovesTheActionToAnotherWindow() {
        assertEquals(CHANGED, gate.check(160, top.copy(id = 44), true))
        assertEquals(CHANGED, GuideFocus(42, 100, false).check(120, top.copy(id = 43), false))
        assertEquals(READY, GuideFocus(42, 100, false).check(120, top, false))
    }

    @Test fun delayedContentEventIsCoveredOnlyIfTheNewScanAlreadySawIt() {
        assertEquals(WAIT, gate.check(298, top, false))
        assertEquals(READY, gate.check(382, top, false))
        assertEquals(true, gate.coveredLayout(42, 298, 402))
        assertEquals(false, gate.coveredLayout(43, 298, 402))
        assertEquals(false, gate.coveredLayout(42, 382, 402))
        assertEquals(false, gate.coveredLayout(42, 385, 402))
        assertEquals(false, gate.coveredLayout(42, 298, 1_400))
        assertEquals(false, gate.coveredLayout(42, 98, 402))
    }
}
