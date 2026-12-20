package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.ScrollArea
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import org.junit.Assert.*
import org.junit.Test

class FreefallFramesTest {
    private var time = 100L
    private var valid = true
    private var duringWait: () -> Unit = {}
    private val ring = FreefallFrames({ time }, { dt -> time += dt; duringWait() })

    @Test fun responseCanPrecedeTheAcknowledgementEvenOnTheSameClockTick() {
        val mark = ring.mark(13)
        ring.notifyChange(13, time)
        time += 5
        val result = ring.observe(mark, { true }) { "real tree changed" }
        assertEquals("real tree changed", result)
        assertEquals(105L, time)
    }

    @Test fun addressLateSignalsByCaptureTimeAndWindow() {
        ring.notifyChange(13, time)
        val mark = ring.mark(13)
        time++
        ring.notifyChange(13, 77L)
        ring.notifyChange(12, time)
        ring.notifyChange(13, time + 5)
        ring.observe(mark, { true }) { true }
        assertEquals(196L, time)
    }

    @Test fun aBurstWakesOneProbeAndTheNextSignalIsNotLostDuringTheRead() {
        val mark = ring.mark(13)
        repeat(30) { ring.notifyChange(13, time) }
        var reads = 0
        val result = ring.observe(mark, { true }) {
            ++reads
            if (reads == 1) {
                ring.notifyChange(13, time)
                null
            } else "moved"
        }
        assertEquals("moved", result)
        assertEquals(2, reads)
        assertTrue(time in 101L until 196L)
    }

    @Test fun missingEventsUseBoundedRescansAndNeverInventProgress() {
        var probes = 0
        val result = ring.observe<String>(ring.mark(8), { true }) { probes++; null }
        assertNull(result)
        assertEquals(1_600L, time)
        assertTrue(probes in 4..9)
    }

    @Test fun revocationDuringWaitPreventsEvenARead() {
        duringWait = { valid = false }
        assertNull(ring.observe(ring.mark(13), { valid }) { error("unexpected read") })
        assertTrue(time < 160)
    }

    @Test fun quietMeansReadyToVerifyAndDoesNotHoldAFullTimeout() {
        val since = time
        ring.notifyChange(10, time)
        time += 50
        ring.awaitQuiet(since, { true })
        assertEquals(200L, time)
        ring.afterCooldown(100L, 350L) { true }
        assertEquals(450L, time)
        ring.afterCooldown(100L, 350L) { true }
        assertEquals(450L, time)
    }

    @Test fun aClockOutsideTheListDoesNotProveScrolling() {
        val area = ScrollArea(listOf(5), Box(0,100,900,1200), 1, 2)
        val action = Resolution.Move(area, 1f, 1)
        val clock = Target(1, "12:00", Box(1,1,400,80), listOf(1),false,false)
        val text = Target(2, "Row", Box(5,120,405,240), listOf(5,2),false,false)
        val original = Frame(Window("demo.app", 9), "a", listOf(clock, text), area)
        val same = original.copy(version = "b", targets = listOf(clock.copy(label = "12:01"), text))
        val next = same.copy(targets = listOf(clock, text.copy(label = "Second")))
        assertFalse(FreefallProtocol.moved(original, same, action))
        assertTrue(FreefallProtocol.moved(original, next, action))
        assertFalse(FreefallProtocol.moved(original, next.copy(admission = 7), action))
    }
}
