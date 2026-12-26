package io.deepseekharness.mobile.accessibility

/** Coordinate the foreground read with Android's asynchronous hand-off from
 * the keyboard. All calls occur on the overlay's main thread. */
internal class GuideFocus(val window: Int, private val start: Long, private val keyboardWasOpen: Boolean) {
    enum class Decision { WAIT, READY, CHANGED }
    data class Foreground(val id: Int, val active: Boolean, val keyboard: Boolean)

    private var lastLayout = start
    private var focusedSince: Long? = null
    private var scanBegan = 0L

    fun layout(windowId: Int, eventTime: Long) {
        if (windowId == window && eventTime >= start) lastLayout = maxOf(lastLayout, eventTime)
    }

    // The service coalesces content notifications. A callback for a redraw
    // which predates our scan can therefore arrive after the scan's result.
    fun coveredLayout(windowId: Int, eventTime: Long, now: Long): Boolean =
        scanBegan != 0L && windowId == window && eventTime >= start && eventTime < scanBegan &&
            now - scanBegan in 0..500

    fun check(now: Long, top: Foreground?, ime: Boolean): Decision {
        if (now - start !in 0..1_400 || (top != null && top.id != window)) return Decision.CHANGED
        if (top == null || !top.active || top.keyboard || ime) {
            focusedSince = null
            return Decision.WAIT
        }
        if (focusedSince == null) focusedSince = now
        // A late content update often follows the IME visibility bit. Let the
        // returned app settle, but do not indefinitely delay animated pages.
        val settled = now - lastLayout >= 120 || now - start >= 620
        val ready = !keyboardWasOpen || (now - start >= 270 && now - checkNotNull(focusedSince) >= 65 && settled)
        if (!ready) return Decision.WAIT
        scanBegan = now
        return Decision.READY
    }
}
