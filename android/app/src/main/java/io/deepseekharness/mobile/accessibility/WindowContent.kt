package io.deepseekharness.mobile.accessibility

import android.view.accessibility.AccessibilityNodeInfo

/**
 * A fresh instance belongs to one tree traversal. Treat a mention in prose differently
 * from a payment control. Never use this distinction to approve an input or a tap.
 */
internal class WindowContent {
    private val visible = StringBuilder()

    fun inspect(node: AccessibilityNodeInfo): WindowInspection {
        if (node.isPassword) return WindowInspection.SENSITIVE
        return inspect(
            text = node.text?.toString().orEmpty(),
            description = node.contentDescription?.toString().orEmpty(),
            hint = node.hintText?.toString().orEmpty(),
            id = node.viewIdResourceName.orEmpty(),
            input = node.isEditable || node.className?.endsWith("EditText") == true,
            control = node.isClickable || node.isLongClickable || node.isCheckable ||
                node.className?.endsWith("Button") == true,
            displayed = node.isVisibleToUser,
        )
    }

    fun inspect(
        text: String, description: String = "", hint: String = "", id: String = "",
        input: Boolean = false, control: Boolean = false, displayed: Boolean = true,
    ): WindowInspection {
        if (AccessibilityAutomationPolicy.containsSensitiveText(id) ||
            AccessibilityAutomationPolicy.containsSensitiveText(hint) ||
            paymentId.containsMatchIn(id.substringAfter(":id/"))) return WindowInspection.SENSITIVE

        if (text.length > MAX_CHARS || description.length > MAX_CHARS) return WindowInspection.INCOMPLETE
        val label = checkLabel(text, input, control) ?: return WindowInspection.SENSITIVE
        val caption = checkLabel(description, input, control) ?: return WindowInspection.SENSITIVE
        if (displayed) {
            val value = label.ifEmpty { caption }
            if (value.length > MAX_CHARS - visible.length) return WindowInspection.INCOMPLETE
            // A split word has no single reviewed label and may belong to a button.
            if (visible.lastOrNull() == '支' && value.firstOrNull() == '付') return WindowInspection.SENSITIVE
            visible.append(value)
        }
        return WindowInspection.SAFE
    }

    private fun checkLabel(value: String, input: Boolean, control: Boolean): String? {
        if (value.isEmpty()) return ""
        val compact = FreefallProtocol.normalize(value)
        // Preserve word boundaries such as "Enter OTP", and check the normalized form too.
        if (AccessibilityAutomationPolicy.containsOtherSensitiveText(value) ||
            compact != value && AccessibilityAutomationPolicy.containsOtherSensitiveText(compact)) return null
        if ("支付" !in compact) return compact
        if (input || !incidental(compact, control)) return null
        return compact
    }

    fun finish(): WindowInspection {
        val full = visible.toString()
        if (AccessibilityAutomationPolicy.containsOtherSensitiveText(full)) return WindowInspection.SENSITIVE
        if ("支付" in full && (transaction.containsMatchIn(full) || amount.containsMatchIn(full))) return WindowInspection.SENSITIVE
        return WindowInspection.SAFE
    }

    companion object {
        // A readable page does not make its individual labels eligible action targets.
        fun sensitiveTarget(node: AccessibilityNodeInfo): Boolean = node.isPassword ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.viewIdResourceName) ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.text) ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.contentDescription) ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.hintText)

        private const val MAX_CHARS = 65_536
        private val paymentId = Regex("""(?i)(?:^|_)(?:pay|checkout|cashier)(?:_|$)|pay(?:Now|Button|Confirm|Amount|Code)""")
        private val amount = Regex("""[¥$€£]\d|\d(?:元|人民币|rmb|cny)|订单金额|实付金额|应付金额|收款方|收银台|结算订单""")
        private val transaction = Regex(
            """(?:确认|立即|继续|去|完成|提交|点击|同意|待|极速|免密|快捷|刷脸|前往|立刻|扫码|指纹|人脸|重新|安全|选择|发起|一键|取消|放弃|合并|微信)支付(?!宝)|""" +
                """支付(?:码|金额|订单|方式|渠道|页面|详情|中$|成功|失败|倒计时|剩余|验证|给|[0-9])|支付宝(?:收银|扫码|扣款|支付|余额|账户|账号)""",
        )
        private val informational = Regex(
            """支付(?:知识|指南|帮助|教程|说明|问题|安全常识|常见问题|的含义|的发展|相关|是什么意思|这个词|是指|是一个)|(?:关于|什么是|如何理解|了解|讨论|提到|包含|学会|出现)支付""",
        )
        private val concept = Regex("""移动支付|电子支付|[“"'「]支付[”"'」]|[nv]\.支付""")

        private fun incidental(label: String, control: Boolean): Boolean {
            if (label == "支付宝") return true
            if (transaction.containsMatchIn(label) || amount.containsMatchIn(label)) return false
            val explanation = informational.containsMatchIn(label) && label.indexOf("支付") == label.lastIndexOf("支付")
            if (explanation || (!control && concept.matches(label))) return true
            // Static text may be nested inside a clickable row. An imperative ending
            // in 支付 is still unsafe even if the widget itself is not clickable.
            if (control || label.endsWith("支付")) return false
            // Require surrounding text, not just a prefix or suffix on an ambiguous short label.
            val at = label.indexOf("支付")
            return at > 0 && at + 2 < label.length && label.lastIndexOf("支付") == at
        }
    }
}
