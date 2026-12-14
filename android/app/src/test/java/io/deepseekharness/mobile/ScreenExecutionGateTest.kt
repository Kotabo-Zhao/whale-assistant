package io.deepseekharness.mobile

import io.deepseekharness.mobile.runtime.RuntimeFailure
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ScreenExecutionGateTest {
    @Test fun routeMayCallLegacyToolsButCompetitorsCannotSlipThrough() {
        val gate = ScreenExecutionGate()
        val other = FutureTask {
            try { gate.action { "unexpected" } } catch (failure: RuntimeFailure) { failure.code }
        }
        gate.route {
            assertEquals("nested",gate.action { gate.action { "nested" } })
            Thread(other).start()
            assertEquals("DEVICE_CONTROL_BUSY",other.get(2,TimeUnit.SECONDS))
        }
        assertEquals("released",gate.action { "released" })
    }

    @Test fun failedRouteReleasesAndNestedRouteIsRejected() {
        val gate = ScreenExecutionGate()
        val error = runCatching { gate.route { gate.route { error("unexpected") } } }.exceptionOrNull()
        assertTrue(error is RuntimeFailure)
        assertEquals(1,gate.route { 1 })
    }
}
