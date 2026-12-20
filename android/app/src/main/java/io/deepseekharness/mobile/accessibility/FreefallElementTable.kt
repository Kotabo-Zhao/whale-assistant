/*
 * Port of Freefall elements.py (ElementTable.fits) and server/dispatch.py (stale).
 * Copyright (c) 2026 Freefall contributors. MIT, see legal/licenses/freefall-LICENSE.txt.
 */
package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import io.deepseekharness.mobile.accessibility.WhaleUiTreeCompactor.CompactElement

/**
 * Bind #N to the exact table handed to the planner. Rebuilding the list internally
 * must never silently assign an earlier number to a different button.
 */
internal class FreefallElementTable(
    val window: Window,
    private val width: Int,
    private val height: Int,
    private val at: Long,
    val elements: List<CompactElement>,
) {
    fun fresh(
        window: Window,
        width: Int,
        height: Int,
        now: Long,
    ): Boolean = this.window == window && this.width == width && this.height == height &&
        now - at in 0..FreefallProtocol.REVIEW_MS

    fun resolve(
        ref: Int,
        window: Window,
        width: Int,
        height: Int,
        now: Long,
        visible: List<CompactElement>,
    ): CompactElement? {
        if (!fresh(window, width, height, now) || ref !in 1..elements.size) return null
        val original = elements[ref - 1].takeIf { it.ref == ref } ?: return null
        val live = visible.getOrNull(ref - 1) ?: return null
        if (live != original || live.left < 0 || live.top < 0 || live.right > width || live.bottom > height ||
            live.left >= live.right || live.top >= live.bottom) return null
        return live
    }
}
