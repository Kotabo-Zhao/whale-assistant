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
    private val complete: Boolean = true,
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
        liveComplete: Boolean = true,
    ): CompactElement? {
        if (!fresh(window, width, height, now) || ref !in 1..elements.size) return null
        val original = elements[ref - 1].takeIf { it.ref == ref } ?: return null
        val atRef = visible.getOrNull(ref - 1)
        val live = if (atRef == original) original else {
            // Only passive rows may renumber a control. Compare the complete ordered control
            // set, not a nearest label or coordinate. Never transfer an edit or an opaque tap.
            if (!complete || !liveComplete || !original.clickable || original.editable || original.label.isBlank() ||
                !FreefallProtocol.sharable(original.label, 80)) return null
            fun controls(rows: List<CompactElement>) = rows.filter { it.clickable || it.scrollable || it.editable }
                .map { it.copy(ref = 0) }
            if (controls(elements) != controls(visible)) return null
            fun unique(rows: List<CompactElement>) = rows.singleOrNull {
                FreefallProtocol.normalize(it.label) == FreefallProtocol.normalize(original.label)
            }
            if (unique(elements) != original) return null
            val found = unique(visible) ?: return null
            if (found.ref !in 1..visible.size || visible[found.ref - 1] != found ||
                found.copy(ref = ref) != original) return null
            found
        }
        if (live.left < 0 || live.top < 0 || live.right > width || live.bottom > height ||
            live.left >= live.right || live.top >= live.bottom) return null
        return live
    }
}
