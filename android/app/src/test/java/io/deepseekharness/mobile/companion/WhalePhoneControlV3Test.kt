package io.deepseekharness.mobile.companion

import io.deepseekharness.mobile.accessibility.WhalePhoneControlEnhancer
import io.deepseekharness.mobile.accessibility.WhaleUiTreeCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhalePhoneControlV3Test {

    private fun element(ref: Int, label: String, cx: Int = 500, cy: Int = 200): WhaleUiTreeCompactor.CompactElement =
        WhaleUiTreeCompactor.CompactElement(
            ref = ref,
            label = label,
            viewId = "",
            className = "TextView",
            clickable = true,
            editable = false,
            scrollable = false,
            cx = cx,
            cy = cy,
            left = cx - 40,
            top = cy - 20,
            right = cx + 40,
            bottom = cy + 20,
        )

    @Test
    fun enhancerFindsSafeAdPopupButNeverTouchesSensitiveButtons() {
        val adTree = listOf(
            element(1, "立即下载"),
            element(2, "跳过 3s", cx = 960, cy = 120),
        )
        val hit = WhalePhoneControlEnhancer.findDismissiblePopupTarget(adTree)
        assertNotNull(hit)
        assertEquals(2, hit?.ref)

        val sensitiveTree = listOf(
            element(1, "确认支付"),
            element(2, "允许权限"),
            element(3, "输入密码"),
        )
        assertNull(WhalePhoneControlEnhancer.findDismissiblePopupTarget(sensitiveTree))
    }

    @Test
    fun enhancerDetectsBatchDriftOnUnexpectedAppSwitchOrNoOpClick() {
        val fpA = WhalePhoneControlEnhancer.computeFingerprint("com.taobao.taobao", listOf(element(1, "搜索")))
        val fpB = WhalePhoneControlEnhancer.computeFingerprint("com.taobao.taobao", listOf(element(1, "商品列表")))

        // Unexpected app jump triggers drift
        val appJump = WhalePhoneControlEnhancer.detectBatchDrift(
            action = "click",
            beforePkg = "com.taobao.taobao",
            afterPkg = "com.tencent.mm",
            beforeFingerprint = fpA,
            afterFingerprint = fpB,
        )
        assertTrue(appJump.drifted)

        // Silent no-op click triggers drift
        val noOp = WhalePhoneControlEnhancer.detectBatchDrift(
            action = "click",
            beforePkg = "com.taobao.taobao",
            afterPkg = "com.taobao.taobao",
            beforeFingerprint = fpA,
            afterFingerprint = fpA,
        )
        assertTrue(noOp.drifted)

        // Normal screen transition succeeds
        val normal = WhalePhoneControlEnhancer.detectBatchDrift(
            action = "click",
            beforePkg = "com.taobao.taobao",
            afterPkg = "com.taobao.taobao",
            beforeFingerprint = fpA,
            afterFingerprint = fpB,
        )
        assertFalse(normal.drifted)
    }

    @Test
    fun deepLinkRouterResolvesSafeRoutesAndRejectsInvalidOnes() {
        val wifi = WhalePhoneDeepLinkRouter.resolveRoute("wifi")
        assertNotNull(wifi)
        assertEquals("wifi", wifi?.id)

        val taobao = WhalePhoneDeepLinkRouter.resolveRoute("taobao_search", "蓝牙耳机")
        assertNotNull(taobao)
        assertEquals("com.taobao.taobao", taobao?.packageName)
        assertTrue(taobao?.uri?.startsWith("taobao://") == true)

        val amap = WhalePhoneDeepLinkRouter.resolveRoute("amap_nav", "上海虹桥站")
        assertNotNull(amap)
        assertEquals("com.autonavi.minimap", amap?.packageName)

        // Missing query or unsafe URL scheme must be rejected
        assertNull(WhalePhoneDeepLinkRouter.resolveRoute("taobao_search", ""))
        assertNull(WhalePhoneDeepLinkRouter.resolveRoute("browser", "javascript:alert(1)"))
        assertNull(WhalePhoneDeepLinkRouter.resolveRoute("unknown_target"))
    }

    @Test
    fun builtinAppCardsProvideCuratedTipsForTopChineseApps() {
        val wechatTips = WhaleMobileAppTipsStore.builtinTipsFor("com.tencent.mm")
        assertTrue(wechatTips.isNotEmpty())
        val hint = WhaleMobileAppTipsStore.formatCompactHint(
            WhaleMobileAppTipsStore.AppKnowledge("com.tencent.mm", wechatTips),
        )
        assertTrue(hint.contains("微信"))
    }
}
