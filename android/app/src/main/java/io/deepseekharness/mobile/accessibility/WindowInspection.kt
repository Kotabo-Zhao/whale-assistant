package io.deepseekharness.mobile.accessibility

/** A partially read tree is not a safe tree. Keep this separate from an actual sensitive match. */
internal enum class WindowInspection(val code: String, val message: String) {
    SAFE("", ""),
    SENSITIVE("ACCESSIBILITY_SENSITIVE_WINDOW", "页面涉及密码、验证码、支付或权限，请手动完成这一步。"),
    INCOMPLETE("ACCESSIBILITY_WINDOW_INCOMPLETE", "页面尚未读完整，未执行操作。请等页面稳定后重新查看。"),
}

/** Use the same scan budget for every fast read and action, independent of the compact output size. */
internal abstract class WindowInspector<N : Any> {
    protected abstract fun now(): Long
    protected abstract fun inspectNode(node: N, content: WindowContent): WindowInspection
    protected abstract fun childCount(node: N): Int
    protected abstract fun child(node: N, index: Int): N?
    protected abstract fun release(node: N)

    fun inspect(root: N, limit: Int = 2048, maxDepth: Int = 24, timeoutMs: Long = 1800L): WindowInspection {
        val deadline = now() + timeoutMs
        val content = WindowContent()
        var remaining = limit
        fun visit(node: N, depth: Int): WindowInspection {
            if (depth > maxDepth || --remaining < 0 || now() >= deadline) return WindowInspection.INCOMPLETE
            val verdict = inspectNode(node, content)
            if (verdict != WindowInspection.SAFE) return verdict
            val size = childCount(node)
            if (size !in 0..remaining) return WindowInspection.INCOMPLETE
            for (index in 0 until size) {
                val next = child(node, index) ?: return WindowInspection.INCOMPLETE
                val result = try { visit(next, depth + 1) } finally { release(next) }
                if (result != WindowInspection.SAFE) return result
            }
            return WindowInspection.SAFE
        }
        return try {
            val scan = visit(root, 0)
            val result = if (scan == WindowInspection.SAFE) content.finish() else scan
            if (result == WindowInspection.SAFE && now() >= deadline) WindowInspection.INCOMPLETE else result
        } catch (_: IllegalStateException) {
            WindowInspection.INCOMPLETE
        } catch (_: IndexOutOfBoundsException) {
            WindowInspection.INCOMPLETE
        }
    }
}
