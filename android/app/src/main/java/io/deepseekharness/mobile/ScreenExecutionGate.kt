package io.deepseekharness.mobile

import io.deepseekharness.mobile.runtime.RuntimeFailure
import java.util.concurrent.locks.ReentrantLock

/** Serializes individual legacy actions and reserves a whole foreground route on its calling thread. */
internal class ScreenExecutionGate {
    private val lock = ReentrantLock(true)
    @Volatile private var routeVersion = 0L

    private fun busy(): Nothing = throw RuntimeFailure("DEVICE_CONTROL_BUSY","手机正在执行其他任务，未排队重放。")

    fun enter() {
        if (lock.isHeldByCurrentThread) {
            lock.lock()
            return
        }
        val before = routeVersion
        if (before % 2 != 0L) busy()
        lock.lock()
        if (before != routeVersion) {
            lock.unlock()
            busy()
        }
    }

    fun leave() = lock.unlock()

    fun <T> route(block: () -> T): T {
        if (lock.isHeldByCurrentThread || !lock.tryLock()) busy()
        try {
            routeVersion++
            return block()
        } finally {
            routeVersion++
            lock.unlock()
        }
    }

    fun <T> action(block: () -> T): T {
        enter()
        return try { block() } finally { leave() }
    }
}
