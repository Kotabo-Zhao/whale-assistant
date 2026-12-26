package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window

/** Single-use local lookup bound to an explicitly launched app. No raw commands
 * or clicks are carried across the app transition. */
internal class GuideArrival private constructor(val app: String, val query: Intent.Find) {
    private var target: Window? = null
    private var done = false

    fun observe(name: String?, window: Int, transition: Boolean, gesture: Boolean): Boolean {
        if (done) return false
        if (gesture || (name != app && transition && target != null)) {
            cancel()
            return false
        }
        if (name != app || window < 0 || (!transition && target != null)) return false
        target = Window(name, window)
        return true
    }

    fun cancel() { done = true; target = null }

    fun take(): Window? {
        val window = target
        cancel()
        return window
    }

    companion object {
        const val WAIT_MS = 5_000L
        const val SETTLE_MS = 380L

        fun forLabel(app: String?, text: String): GuideArrival? {
            if (app.isNullOrBlank() || !FreefallProtocol.sharable(text, 40)) return null
            val query = FreefallProtocol.parse("find 「$text」") as? Intent.Find ?: return null
            if (query.click || FreefallProtocol.normalize(query.label) != FreefallProtocol.normalize(text)) return null
            return GuideArrival(app, query)
        }
    }
}
