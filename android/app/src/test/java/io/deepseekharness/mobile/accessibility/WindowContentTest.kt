package io.deepseekharness.mobile.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowContentTest {
    private val safe = WindowInspection.SAFE
    private val blocked = WindowInspection.SENSITIVE

    @Test fun articlesVocabularyAndLauncherLabelsPass() {
        for (text in listOf("移动支付", "支付知识", "支付是一个动词", "现在移动支付很普遍", "“支付”", "n. 支付", "v. 支付", "支付的含义",
            "我在学‘支付’这个词", "这段话只是在讨论支付问题。", "这里有支 付两个字", "本文介绍了移动支付技术")) {
            val scan = WindowContent()
            assertEquals(text, safe, scan.inspect(text))
            assertEquals(text, safe, scan.finish())
        }
        val launcher = WindowContent()
        assertEquals(safe, launcher.inspect("微信", control = true))
        assertEquals(safe, launcher.inspect("", description = "支付宝", control = true))
        assertEquals(safe, launcher.inspect("下一页", control = true))
        assertEquals(safe, launcher.finish())
    }

    @Test fun paymentActionsAndObfuscatedLabelsRemainSensitive() {
        for (label in listOf("支付", "去支付", "确认支付", "确认支\u200b付", "立即支　付", "支付码", "付款",
            "支付密码", "输入支付验证码", "支付方式", "选择支付渠道", "支付宝余额", "￥9.90 支付", "微信支付",
            "支付订单", "用另一张卡支付", "支付中", "请点击这里完成支付", "支付帮助：确认支付", "payment amount", "Enter OTP")) {
            assertEquals(label, blocked, WindowContent().inspect(label))
            assertEquals(label, blocked, WindowContent().inspect("帮助", description = label, control = true))
        }
        assertEquals(blocked, WindowContent().inspect("用另一张卡支付", control = true))
        assertEquals(blocked, WindowContent().inspect("移动支付", control = true))
        assertEquals(blocked, WindowContent().inspect("支付安全指南", input = true))
        assertEquals(blocked, WindowContent().inspect("移动支付的发展史", hint = "输入支付金额"))
        assertEquals(blocked, WindowContent().inspect("下一步", id = "shop:id/pay_button"))
        assertEquals(blocked, WindowContent().inspect("移动支付的发展史", id = "shop:id/payment"))
        assertEquals(blocked, WindowContent().inspect("支付", displayed = false))
    }

    @Test fun incidentalTextCannotHideOtherRisksOrGrantPressPermission() {
        for (other in listOf("验证码", "授权", "指纹验证", "银行卡", "Enter OTP", "密 码", "转账")) {
            assertEquals(other, blocked, WindowContent().inspect("这篇文章讨论支付 $other"))
        }
        for (text in listOf("支付", "支付指南", "确认支付", "支付密码", "支\u200b付")) {
            assertTrue(text, AccessibilityAutomationPolicy.containsSensitiveText(text))
            assertFalse(text, FreefallProtocol.safeToPress(text))
        }
    }
}
