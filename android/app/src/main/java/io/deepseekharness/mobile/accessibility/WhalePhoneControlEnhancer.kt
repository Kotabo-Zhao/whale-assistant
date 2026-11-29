package io.deepseekharness.mobile.accessibility

/**
 * 纯 JVM 可测试的手机操控本地自愈与反思引擎（零额外 API 费用）。
 *
 * 借鉴 Mobile-Agent-v3 Reflector 思想，完全在端侧完成：
 * 1. 页面状态指纹（[computeFingerprint]）：点击前后比对包名与可见控件摘要，发现无障碍 `ACTION_CLICK` 静默失效时立即触发手势兜底；
 * 2. 开屏广告/推广弹窗本地识别（[findDismissiblePopupTarget]）：仅匹配安全、非敏感的跳过/关闭按钮，绝不触碰权限、登录或支付控件；
 * 3. 批量动作漂移判定（[detectBatchDrift]）：在 `fastBatch` 执行过程中监测意外切应用或连续无变化，及时熔断避免盲点。
 */
internal object WhalePhoneControlEnhancer {

    private val SAFE_POPUP_DISMISS_EXACT = setOf(
        "跳过",
        "跳过广告",
        "关闭广告",
        "以后再说",
        "暂不升级",
        "暂不更新",
        "下次再说",
        "残忍拒绝",
        "不再提示",
        "我知道了",
        "知道了",
        "关闭弹窗",
        "skip",
        "skip ad",
        "not now",
        "maybe later",
    )

    private val SAFE_POPUP_DISMISS_PATTERNS = listOf(
        Regex("^跳过\\s*\\d+[s秒]?$", RegexOption.IGNORE_CASE),
        Regex("^\\d+[s秒]?\\s*跳过$", RegexOption.IGNORE_CASE),
        Regex("^跳过广告\\s*\\d*[s秒]?$", RegexOption.IGNORE_CASE),
    )

    private val SENSITIVE_GUARD_KEYWORDS = listOf(
        "支付", "付款", "密码", "验证码", "授权", "权限", "允许", "同意并继续",
        "登录", "转账", "确认下单", "立即购买", "pay", "password", "otp", "permission",
    )

    data class DriftCheck(
        val drifted: Boolean,
        val reason: String = "",
    )

    /**
     * 计算当前精简控件树的轻量语义指纹（用于判断一次点击/输入是否真正改变了页面）。
     */
    fun computeFingerprint(packageName: String, elements: List<WhaleUiTreeCompactor.CompactElement>): String {
        val sb = StringBuilder(256)
        sb.append(packageName.trim()).append('|').append(elements.size).append('|')
        elements.take(40).forEach { el ->
            sb.append(el.label.take(20))
                .append('@')
                .append(el.cx / 16)
                .append(',')
                .append(el.cy / 16)
                .append(';')
        }
        return Integer.toHexString(sb.toString().hashCode())
    }

    /**
     * 在当前精简控件列表中寻找可安全关闭的开屏广告/推广升级弹窗按钮。
     * 若命中任何敏感关键词则直接跳过，坚守安全红线。
     */
    fun findDismissiblePopupTarget(elements: List<WhaleUiTreeCompactor.CompactElement>): WhaleUiTreeCompactor.CompactElement? {
        return elements.firstOrNull { el ->
            val label = el.label.trim()
            if (label.isEmpty() || label.length > 18) return@firstOrNull false
            val lower = label.lowercase()
            if (SENSITIVE_GUARD_KEYWORDS.any { lower.contains(it) }) return@firstOrNull false
            if (lower in SAFE_POPUP_DISMISS_EXACT) return@firstOrNull true
            SAFE_POPUP_DISMISS_PATTERNS.any { it.matches(label) }
        }
    }

    /**
     * 检测批量执行中是否发生页面漂移（例如意外跳转到广告/其他 App，或点击类动作完全无响应）。
     */
    fun detectBatchDrift(
        action: String,
        beforePkg: String,
        afterPkg: String,
        beforeFingerprint: String,
        afterFingerprint: String,
        expectedCrossApp: Boolean = false,
    ): DriftCheck {
        if (!expectedCrossApp && beforePkg.isNotBlank() && afterPkg.isNotBlank() && beforePkg != afterPkg) {
            return DriftCheck(
                drifted = true,
                reason = "页面已从 $beforePkg 意外跳转至 $afterPkg，已熔断后续批量步骤",
            )
        }
        val act = action.lowercase()
        if ((act == "click" || act == "long_click") && beforeFingerprint.isNotEmpty() && beforeFingerprint == afterFingerprint) {
            return DriftCheck(
                drifted = true,
                reason = "点击后页面状态未发生变化，已停止后续步骤以免误触",
            )
        }
        return DriftCheck(drifted = false)
    }
}
