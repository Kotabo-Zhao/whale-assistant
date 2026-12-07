package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleVirtualScreenHelperTest {
    private val sid = "3f1a5c2e-9d4b-4f7a-8e11-2b6c0d9a7e34"

    @Test
    fun `click alias and float or string coordinates normalize to integer tap`() {
        val raw = JSONObject()
            .put("action", "click")
            .put("x", "360.4")
            .put("y", 812.6)
        val norm = WhaleVirtualScreenHelper.normalizeActionRequest(sid, raw, 1080, 2400)
        assertEquals(sid, norm.getString("sessionId"))
        assertEquals("tap", norm.getString("action"))
        assertEquals(360, norm.getInt("x"))
        assertEquals(813, norm.getInt("y"))
    }

    @Test
    fun `swipe supports x1 y1 x2 y2 aliases and defaults durationMs into valid range`() {
        val raw = JSONObject()
            .put("action", "swipe")
            .put("x1", 500)
            .put("y1", 1800)
            .put("x2", 500)
            .put("y2", 600)
        val norm = WhaleVirtualScreenHelper.normalizeActionRequest(sid, raw, 1080, 2400)
        assertEquals("swipe", norm.getString("action"))
        assertEquals(500, norm.getInt("x"))
        assertEquals(1800, norm.getInt("y"))
        assertEquals(500, norm.getInt("endX"))
        assertEquals(600, norm.getInt("endY"))
        assertTrue(norm.getInt("durationMs") in 100..2000)
    }

    @Test
    fun `scroll_down and scroll_up expand to vertical swipe`() {
        val down = WhaleVirtualScreenHelper.normalizeActionRequest(sid, JSONObject().put("action", "scroll_down"), 1000, 2000)
        assertEquals("swipe", down.getString("action"))
        assertTrue(down.getInt("y") > down.getInt("endY"))

        val up = WhaleVirtualScreenHelper.normalizeActionRequest(sid, JSONObject().put("action", "scroll_up"), 1000, 2000)
        assertEquals("swipe", up.getString("action"))
        assertTrue(up.getInt("y") < up.getInt("endY"))
    }

    @Test
    fun `key alias and lowercase enter normalize to keyevent ENTER`() {
        val norm = WhaleVirtualScreenHelper.normalizeActionRequest(
            sid,
            JSONObject().put("action", "key").put("key", "enter"),
        )
        assertEquals("keyevent", norm.getString("action"))
        assertEquals("ENTER", norm.getString("key"))

        val ret = WhaleVirtualScreenHelper.normalizeActionRequest(sid, JSONObject().put("action", "return"))
        assertEquals("keyevent", ret.getString("action"))
        assertEquals("ENTER", ret.getString("key"))
    }

    @Test
    fun `formatErrorOutcome returns structured errorCode and recoveryHint`() {
        val json = JSONObject(WhaleVirtualScreenHelper.formatErrorOutcome("DEVICE_SHELL_DISABLED"))
        assertFalse(json.getBoolean("ok"))
        assertEquals("DEVICE_SHELL_DISABLED", json.getString("errorCode"))
        assertTrue(json.getString("message").contains("AI Shell"))
        assertTrue(json.getString("recoveryHint").contains("Shizuku"))

        val busy = JSONObject(WhaleVirtualScreenHelper.formatErrorOutcome("VIRTUAL_SCREEN_BUSY"))
        assertEquals("VIRTUAL_SCREEN_BUSY", busy.getString("errorCode"))
        assertTrue(busy.getString("recoveryHint").contains("重试"))
    }
}
