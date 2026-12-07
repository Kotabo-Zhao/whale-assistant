package io.deepseekharness.mobile.companion

import android.os.SystemClock
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import io.deepseekharness.mobile.virtualscreen.VirtualScreenCommands
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 副屏 Agent 工具层的参数容错归一化、瞬态重试与错误码翻译。
 * 解决 LLM 常见参数别名（click/input/key/x1/y1/浮点数/缺省 durationMs）导致的必败问题，
 * 并把底层被吞掉的 errorCode 翻译成 Agent 可理解、可自愈的结构化指引。
 */
internal object WhaleVirtualScreenHelper {

    fun normalizeActionRequest(
        sessionId: String,
        rawArgs: JSONObject,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
    ): JSONObject {
        val w = if (screenWidth > 0) screenWidth else 1080
        val h = if (screenHeight > 0) screenHeight else 2400
        val rawVerb = rawArgs.optString("action", "").trim()
            .ifBlank { rawArgs.optString("type", "").trim() }
            .lowercase()

        val out = JSONObject()
        out.put("sessionId", sessionId)

        when (rawVerb) {
            "click", "tap" -> {
                out.put("action", "tap")
                putIntCoord(out, "x", rawArgs, listOf("x", "cx", "x1"), w / 2)
                putIntCoord(out, "y", rawArgs, listOf("y", "cy", "y1"), h / 2)
            }
            "long_click", "longpress", "long_press" -> {
                out.put("action", "long_press")
                putIntCoord(out, "x", rawArgs, listOf("x", "cx", "x1"), w / 2)
                putIntCoord(out, "y", rawArgs, listOf("y", "cy", "y1"), h / 2)
                val dur = readInt(rawArgs, listOf("durationMs", "duration", "ms"), 800).coerceIn(500, 3000)
                out.put("durationMs", dur)
            }
            "swipe" -> {
                out.put("action", "swipe")
                putIntCoord(out, "x", rawArgs, listOf("x", "x1", "startX", "fromX"), w / 2)
                putIntCoord(out, "y", rawArgs, listOf("y", "y1", "startY", "fromY"), (h * 0.72).roundToInt())
                putIntCoord(out, "endX", rawArgs, listOf("endX", "x2", "toX"), w / 2)
                putIntCoord(out, "endY", rawArgs, listOf("endY", "y2", "toY"), (h * 0.28).roundToInt())
                val dur = readInt(rawArgs, listOf("durationMs", "duration", "ms"), 360).coerceIn(100, 2000)
                out.put("durationMs", dur)
            }
            "scroll_down", "scrolldown", "page_down" -> {
                out.put("action", "swipe")
                out.put("x", w / 2)
                out.put("y", (h * 0.74).roundToInt())
                out.put("endX", w / 2)
                out.put("endY", (h * 0.26).roundToInt())
                out.put("durationMs", readInt(rawArgs, listOf("durationMs", "duration"), 360).coerceIn(100, 2000))
            }
            "scroll_up", "scrollup", "page_up" -> {
                out.put("action", "swipe")
                out.put("x", w / 2)
                out.put("y", (h * 0.28).roundToInt())
                out.put("endX", w / 2)
                out.put("endY", (h * 0.74).roundToInt())
                out.put("durationMs", readInt(rawArgs, listOf("durationMs", "duration"), 360).coerceIn(100, 2000))
            }
            "input", "type", "settext", "set_text", "text" -> {
                out.put("action", "text")
                out.put("text", rawArgs.optString("text", rawArgs.optString("value", "")))
                if (rawArgs.has("submit")) out.put("submit", rawArgs.optBoolean("submit", false))
            }
            "key", "press", "keyevent", "key_event" -> {
                out.put("action", "keyevent")
                out.put("key", normalizeKeyName(rawArgs.optString("key", rawArgs.optString("keyCode", "ENTER"))))
            }
            "enter", "return" -> {
                out.put("action", "keyevent")
                out.put("key", "ENTER")
            }
            "back" -> {
                out.put("action", "back")
            }
            "tree", "ui_tree", "dump" -> {
                out.put("action", "tree")
                out.put("maxDepth", readInt(rawArgs, listOf("maxDepth", "depth"), 5).coerceIn(2, 10))
            }
            "target", "switch", "switch_app", "launch" -> {
                out.put("action", "target")
                val target = rawArgs.optString("target", rawArgs.optString("packageName", rawArgs.optString("app", ""))).trim()
                out.put("target", target)
                out.put("prewarm", rawArgs.optBoolean("prewarm", true))
                out.put("rollback", rawArgs.optBoolean("rollback", true))
            }
            else -> {
                // 其余合法动作（follow/stop/restart/reconnect/config）原样透传字段
                val iter = rawArgs.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    if (k != "sessionId") out.put(k, rawArgs.get(k))
                }
                out.put("action", rawVerb)
            }
        }
        return out
    }

    fun normalizeKeyName(raw: String): String {
        return when (raw.trim().uppercase()) {
            "RETURN", "SEARCH", "GO", "SEND", "66" -> "ENTER"
            "BACKSPACE", "DELETE", "67" -> "DEL"
            "4" -> "BACK"
            "61" -> "TAB"
            "62" -> "SPACE"
            "111", "ESCAPE" -> "ESC"
            "UP", "19" -> "DPAD_UP"
            "DOWN", "20" -> "DPAD_DOWN"
            "LEFT", "21" -> "DPAD_LEFT"
            "RIGHT", "22" -> "DPAD_RIGHT"
            "CENTER", "OK", "23" -> "DPAD_CENTER"
            "" -> "ENTER"
            else -> raw.trim().uppercase()
        }
    }

    fun formatErrorOutcome(errorCode: String?, fallbackMessage: String = ""): String {
        val code = errorCode?.trim().orEmpty().ifBlank { "VIRTUAL_SCREEN_ERROR" }
        val (msg, hint) = when (code) {
            "DEVICE_SHELL_DISABLED" ->
                "AI Shell 未开启，无法访问副屏" to "请提示用户在「设置 → 设备 Shell 设置」开启 AI Shell 并授权 Shizuku。"
            "VIRTUAL_SCREEN_NOT_STARTED" ->
                "副屏尚未启动" to "请先调用 whale_virtual_screen_control(action='start', target='应用名或包名') 启动副屏。"
            "VIRTUAL_SCREEN_BUSY" ->
                "副屏正在初始化或上一步操作未完成" to "请等待约 0.5 秒后重试当前操作，或先调用 whale_virtual_screen_control(action='state') 确认会话已就绪。"
            "VIRTUAL_SCREEN_LOCKED" ->
                "设备处于锁屏或熄屏状态，副屏已暂停" to "请提示用户先解锁手机屏幕后再继续。"
            "VIRTUAL_SCREEN_STOPPED" ->
                "副屏会话已停止或已切换" to "请重新调用 whale_virtual_screen_control(action='state') 获取最新 sessionId，或重新 start。"
            "VIRTUAL_SCREEN_TEXT_UNSUPPORTED" ->
                "目标输入框不支持当前文字直接注入" to "请先 tap 点击输入框获取焦点，或改用 ASCII/剪贴板方式输入。"
            "VIRTUAL_SCREEN_INVALID" ->
                "副屏动作参数不合法" to "请检查 action（tap/swipe/scroll_down/scroll_up/text/tree/back/keyevent/target）与整数坐标参数。"
            else ->
                (fallbackMessage.ifBlank { "副屏操作未完成" }) to "可先调用 whale_virtual_screen_control(action='state') 检查副屏与 Shizuku 状态，必要时调用 whale_automation_heal。"
        }
        return JSONObject()
            .put("ok", false)
            .put("errorCode", code)
            .put("message", msg)
            .put("recoveryHint", hint)
            .toString()
    }

    /** 遇到瞬态 VIRTUAL_SCREEN_BUSY 时自动短暂退避重试一次。 */
    fun executeWithBusyRetry(command: String, payload: String): DeviceCommandResult {
        val first = VirtualScreenCommands.execute(command, payload)
        if (first.ok || first.errorCode != "VIRTUAL_SCREEN_BUSY") return first
        SystemClock.sleep(350L)
        return VirtualScreenCommands.execute(command, payload)
    }

    private fun readInt(obj: JSONObject, keys: List<String>, default: Int): Int {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)
            when (v) {
                is Int -> return v
                is Long -> return v.toInt()
                is Double -> if (v.isFinite()) return v.roundToInt()
                is Float -> if (v.isFinite()) return v.roundToInt()
                is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return it.roundToInt() }
            }
        }
        return default
    }

    private fun putIntCoord(out: JSONObject, targetKey: String, raw: JSONObject, aliases: List<String>, default: Int) {
        out.put(targetKey, readInt(raw, aliases, default).coerceAtLeast(0))
    }
}
