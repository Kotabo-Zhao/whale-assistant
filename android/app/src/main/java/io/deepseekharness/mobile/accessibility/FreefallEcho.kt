/*
 * Android adaptation of Freefall act/interrupt.py's tagged-input distinction.
 * Copyright (c) 2026 Freefall contributors. MIT, see legal/licenses/freefall-LICENSE.txt.
 */
package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import java.util.concurrent.atomic.AtomicReference

/** No coordinate injection. Only correlate one event from a semantic ACTION_CLICK.
 * A view can detach before Android delivers its event, leaving neither text nor a source.
 * In that case the event's own uptime must fall INSIDE our native dispatch, never in a
 * grace period measured from delivery. The caller also checks any reported label.
 */
internal class FreefallEcho(private val now: () -> Long) {
    private data class Tag(val window: Window, val box: Box, val start: Long, val end: Long?)
    private val tag = AtomicReference<Tag?>()

    fun record(window: Window, box: Box, send: () -> Boolean): Boolean {
        val pending = Tag(window, box, now(), null)
        tag.set(pending)
        var ok = false
        return try {
            send().also { ok = it }
        } finally {
            val end = now()
            tag.compareAndSet(pending, if (ok) pending.copy(end = end) else null)
        }
    }

    fun consumeUntagged(window: Window, eventTime: Long): Box? {
        val value = tag.get() ?: return null
        val current = now()
        val end = value.end ?: current
        if (window != value.window || current - value.start !in 0L..1_500L ||
            eventTime !in value.start..end || eventTime - value.start > 60L) return null
        return value.box.takeIf { tag.compareAndSet(value, null) }
    }

    fun clear() { tag.set(null) }
}
