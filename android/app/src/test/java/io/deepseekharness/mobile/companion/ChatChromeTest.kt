package io.deepseekharness.mobile.companion

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 桌宠气泡、输入条和批准卡文案跟 App 主对话的 stitch 主题对齐。 */
class ChatChromeTest {
    @Test
    fun cuteUsesRotomPokedexWaterBubblesAndComposer() {
        val user = ChatChrome.bubble("cute", dark = false, user = true)
        val assistant = ChatChrome.bubble("cute", dark = false, user = false)
        val composer = ChatChrome.composer("cute", dark = false)
        assertEquals(ChatChrome.Radii(20, 20, 6, 20), user.radii)
        assertEquals(Color.WHITE, user.text)
        assertTrue(user.fill != user.fillEnd)
        assertEquals(0xFFFFFFFF.toInt(), assistant.fill)
        assertEquals(0xFF14223B.toInt(), assistant.stroke)
        assertEquals(ChatChrome.Radii(18, 18, 18, 6), assistant.radii)
        assertEquals(1.62f, assistant.lineHeight)
        assertEquals(22, composer.radiusDp)
        assertEquals(0xFFEE3B48.toInt(), composer.sendFill)
    }

    @Test
    fun simpleUserIsASharpBlockAndDarkInvertsIt() {
        val light = ChatChrome.bubble("simple", dark = false, user = true)
        val dark = ChatChrome.bubble("simple", dark = true, user = true)
        assertEquals(ChatChrome.Radii(4, 4, 4, 4), light.radii)
        assertEquals(0xFF141517.toInt(), light.fill)
        assertEquals(Color.WHITE, light.text)
        assertEquals(0xFFF2F2EE.toInt(), dark.fill)
        assertEquals(0xFF111214.toInt(), dark.text)
        assertEquals(Color.TRANSPARENT, ChatChrome.bubble("simple", dark = false, user = false).fill)
        assertEquals(4, ChatChrome.composer("simple", dark = false).radiusDp)
    }

    @Test
    fun phantomAndPixelKeepTheirOwnUserFrames() {
        val phantom = ChatChrome.bubble("phantom", dark = false, user = true)
        assertEquals(0xFFE60012.toInt(), phantom.fill)
        assertEquals(0xFFFFFFFF.toInt(), phantom.text)
        assertEquals(0xFF0A0A0E.toInt(), phantom.stroke)
        assertEquals(ChatChrome.Radii(2, 2, 2, 2), phantom.radii)
        assertEquals(0xFF17171F.toInt(), ChatChrome.bubble("phantom", dark = true, user = false).fill)
        assertEquals(0, ChatChrome.composer("phantom", dark = false).radiusDp)
        val pixel = ChatChrome.bubble("pixel", dark = false, user = true)
        assertEquals(0xFF223E96.toInt(), pixel.fill)
        assertEquals(0xFF0C1845.toInt(), pixel.fillEnd)
        assertEquals(0xFFD8B467.toInt(), pixel.stroke)
        assertEquals(ChatChrome.Radii(0, 0, 0, 0), pixel.radii)
        val pixelDark = ChatChrome.bubble("pixel", dark = true, user = true)
        assertEquals(0xFF4B1D35.toInt(), pixelDark.fill)
        assertEquals(0xFFD8B467.toInt(), pixelDark.stroke)
        val pixelAssistant = ChatChrome.bubble("pixel", dark = true, user = false)
        assertEquals(0xFF1D3588.toInt(), pixelAssistant.fill)
        assertEquals(0xFFE6DEC8.toInt(), pixelAssistant.stroke)
        assertEquals(0, ChatChrome.composer("pixel", dark = true).radiusDp)
    }

    @Test
    fun approvalCopyMatchesTheAppCard() {
        assertEquals("", ChatChrome.approvalDetail("pending"))
        assertEquals("已批准，正在执行。", ChatChrome.approvalDetail("accepted"))
        assertEquals("已取消这次操作。", ChatChrome.approvalDetail("declined"))
        assertEquals("任务已停止，这次确认不再执行。", ChatChrome.approvalDetail("cancelled"))
        assertEquals(20, ChatChrome.approval("cute", dark = false).radiusDp)
        assertEquals(4, ChatChrome.approval("simple", dark = false).radiusDp)
    }
}
