package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import org.junit.Assert.*
import org.junit.Test

class FreefallEchoTest {
    private var time = 123L
    private val echo = FreefallEcho { time }
    private val window = Window("example.app", 3)
    private val box = Box(5, 20, 95, 130)

    @Test fun useTheEventTimeNotItsDeliveryTimeAndConsumeOnlyOnce() {
        echo.record(window, box) { time += 17; true }
        time += 110
        assertNull(echo.consumeUntagged(window, 122))
        assertNull(echo.consumeUntagged(window.copy(id = 19), 126))
        assertNull(echo.consumeUntagged(window, 141))
        assertEquals(box, echo.consumeUntagged(window, 136))
        assertNull(echo.consumeUntagged(window, 136))
    }

    @Test fun failedOrStaleActionsDoNotOwnFutureUserEvents() {
        echo.record(window, box) { false }
        assertNull(echo.consumeUntagged(window, time))
        echo.record(window, box) { true }
        time += 1_600
        assertNull(echo.consumeUntagged(window, 123))
        echo.record(window, box) { time += 150; true }
        assertNull(echo.consumeUntagged(window, time))
        echo.clear()
        assertNull(echo.consumeUntagged(window, time - 145))
    }

    @Test fun earlyDeliveryCannotResurrectTheSameTag() {
        echo.record(window, box) {
            assertEquals(box, echo.consumeUntagged(window, time))
            true
        }
        assertNull(echo.consumeUntagged(window, time))
    }
}
