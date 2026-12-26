/*
 * Android adaptation of Freefall capture/ring.py (wait_change_after), brain/loop.py
 * (_settle, screen_moved), server/session.py (run_instant). Revision 67d3757.
 * Copyright (c) 2026 Freefall contributors. MIT, see legal/licenses/freefall-LICENSE.txt.
 */
package io.deepseekharness.mobile.accessibility

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A short ring of change notifications, never screenshots, labels, app names or Android nodes.
 * The event is a wake-up, not proof of success. A consumer reads a fresh, authorized tree and
 * decides whether the particular action made progress. Sequence AND capture time matter: events
 * can arrive before performAction returns, in bursts, out of order or on the same clock tick.
 */
internal class FreefallFrames(
    private val now: () -> Long,
    private val waitForTest: ((Long) -> Unit)? = null,
) {
    companion object {
        const val RESPONSE_MS = 1_500L
        private const val RING_SIZE = 8
        private const val CANCEL_CHECK_MS = 48L
        private const val MIN_READ_GAP_MS = 42L
    }

    data class Mark(val seq: Long, val since: Long, val window: Int?)
    private data class Change(val seq: Long, val captured: Long, val window: Int)
    private val ring = ArrayDeque<Change>(RING_SIZE)
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var seq = 0L

    fun mark(window: Int? = null) = lock.withLock { Mark(seq, now(), window) }

    fun notifyChange(window: Int, captured: Long) = lock.withLock {
        if (captured < 0 || captured > now()) return@withLock
        if (ring.size == RING_SIZE) ring.removeFirst()
        ring.addLast(Change(++seq, captured, window))
        changed.signalAll()
    }

    private fun matches(event: Change, mark: Mark) = event.seq > mark.seq &&
        event.captured >= mark.since && (mark.window == null || mark.window == event.window)

    /** Never hold our lock while reading a tree, calling a user's predicate or checking permissions. */
    private fun awaitUntil(deadline: Long, mark: Mark?, active: () -> Boolean) {
        while (active()) {
            val delay = lock.withLock {
                if (mark != null && ring.any { matches(it, mark) }) return
                val delay = minOf(deadline - now(), CANCEL_CHECK_MS)
                if (delay <= 0) return
                if (waitForTest == null) changed.await(delay, TimeUnit.MILLISECONDS)
                delay
            }
            waitForTest?.invoke(delay)
        }
    }

    /** Honor the existing service cooldown without delaying a card that arrived later. */
    fun afterCooldown(lastAction: Long, cooldown: Long, active: () -> Boolean) {
        if (lastAction >= 0) awaitUntil(lastAction + cooldown, null, active)
    }

    /**
     * Wait only for evidence relevant to this action. If an app coalesces or omits events,
     * recheck at bounded intervals. A non-null result is the caller's verified observation.
     */
    fun <T : Any> observe(
        start: Mark,
        active: () -> Boolean,
        timeout: Long = RESPONSE_MS,
        probe: () -> T?,
    ): T? {
        val deadline = start.since + timeout
        var mark = start
        var heartbeat = 96L
        var next = start.since + heartbeat
        var earliest = start.since
        while (active() && now() <= deadline) {
            awaitUntil(minOf(next, deadline), mark, active)
            awaitUntil(minOf(earliest, deadline), null, active)
            if (!active() || now() > deadline + CANCEL_CHECK_MS) return null
            val capturedAt = now()
            // Events signalled while reading must wake up the following iteration.
            mark = lock.withLock { start.copy(seq = seq) }
            val value = probe()
            if (!active()) return null
            if (value != null) return value
            if (now() >= deadline) break
            earliest = maxOf(capturedAt + MIN_READ_GAP_MS, now() + 18)
            heartbeat = (heartbeat * 3 / 2).coerceAtMost(320L)
            next = now() + heartbeat
        }
        return null
    }

    /** Scroll animations emit bursts. Count quiet time from receipt of the last
     * same-window update, since Android may deliver several frames late. */
    fun settleScroll(start: Mark, active: () -> Boolean) {
        var mark = start
        var last = now()
        val end = last + 800L
        while (active() && now() < end) {
            mark = lock.withLock {
                if (ring.any { matches(it, mark) }) last = now()
                mark.copy(seq = seq)
            }
            val deadline = minOf(end, last + 195L)
            if (now() >= deadline) return
            awaitUntil(deadline, mark, active)
        }
    }

    /** Used before an independent verifier. No event alone is treated as task completion. */
    fun awaitQuiet(since: Long, active: () -> Boolean, quietMs: Long = 100L, timeout: Long = RESPONSE_MS) {
        val end = since + timeout
        var mark = Mark(0, since, null)
        var newest = -1L
        while (active() && now() < end) {
            mark = lock.withLock {
                ring.forEach { if (matches(it, mark)) newest = maxOf(newest, it.captured) }
                mark.copy(seq = seq)
            }
            val deadline = if (newest >= 0) minOf(end, newest + quietMs) else end
            if (now() >= deadline) return
            awaitUntil(deadline, mark, active)
        }
    }
}
