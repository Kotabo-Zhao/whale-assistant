package io.deepseekharness.mobile.companion

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import kotlin.math.roundToInt

/**
 * 桌宠对话表面跟 App 主对话用同一套外观。
 * 数字对齐 src/whale-stitch-themes.css（最后加载、盖过前面的气泡样式）：
 * 用户气泡按 cute / simple / phantom / pixel 分，助手回复按主题呈现，输入条同步主题风格。
 */
internal object ChatChrome {
    data class Tokens(
        val canvas: Int,
        val ink: Int,
        val muted: Int,
        val surface: Int,
    )

    data class Radii(val topLeft: Int, val topRight: Int, val bottomRight: Int, val bottomLeft: Int)

    data class Bubble(
        val fill: Int,
        val fillEnd: Int,
        val text: Int,
        val stroke: Int,
        val strokeDp: Float,
        val radii: Radii,
        val padH: Int,
        val padTop: Int,
        val padBottom: Int,
        val lineHeight: Float,
        val bold: Boolean,
    )

    data class Composer(
        val fill: Int,
        val stroke: Int,
        val strokeDp: Float,
        val radiusDp: Int,
        val sendFill: Int,
        val sendText: Int,
        val sendStroke: Int,
        val sendRadiusDp: Int,
    )

    data class Approval(
        val fill: Int,
        val ink: Int,
        val muted: Int,
        val stroke: Int,
        val strokeDp: Float,
        val radiusDp: Int,
        val primaryFill: Int,
        val primaryText: Int,
    )

    fun tokens(style: String, dark: Boolean): Tokens = when (style) {
        "simple" -> if (dark) Tokens(0xFF111214.toInt(), 0xFFF2F2EE.toInt(), 0xFF8C8F96.toInt(), 0xFF18191C.toInt())
        else Tokens(0xFFF8F8F5.toInt(), 0xFF111214.toInt(), 0xFF6B6D70.toInt(), 0xFFFFFFFF.toInt())
        "phantom" -> if (dark) Tokens(0xFF0D0D11.toInt(), 0xFFFAFAFA.toInt(), 0xFFB4B4C4.toInt(), 0xFF17171F.toInt())
        else Tokens(0xFFF5F2EB.toInt(), 0xFF0F0F14.toInt(), 0xFF52525C.toInt(), 0xFFFFFFFF.toInt())
        "pixel" -> if (dark) Tokens(0xFF060917.toInt(), 0xFFF5F0E3.toInt(), 0xFFA6B2D8.toInt(), 0xFF0E1A4A.toInt())
        else Tokens(0xFFF4EDE0.toInt(), 0xFF171C36.toInt(), 0xFF525978.toInt(), 0xFFFBF7EC.toInt())
        else -> if (dark) Tokens(0xFF0B172A.toInt(), 0xFFF0F7FF.toInt(), 0xFF8FB2DA.toInt(), 0xFF13233E.toInt())
        else Tokens(0xFFEDF5FC.toInt(), 0xFF11223B.toInt(), 0xFF4E6B8F.toInt(), 0xFFFFFFFF.toInt())
    }

    fun bubble(style: String, dark: Boolean, user: Boolean): Bubble {
        val tone = tokens(style, dark)
        if (!user) return assistant(style, dark, tone)
        return when (style) {
            "simple" -> if (dark) {
                solid(0xFFF2F2EE.toInt(), 0xFF111214.toInt(), Radii(4, 4, 4, 4), 15, 11, 11, 1.45f, false)
            } else {
                solid(0xFF141517.toInt(), Color.WHITE, Radii(4, 4, 4, 4), 15, 11, 11, 1.45f, false)
            }
            "phantom" -> solid(
                0xFFE60012.toInt(),
                0xFFFFFFFF.toInt(),
                Radii(2, 2, 2, 2),
                14,
                10,
                10,
                1.45f,
                true,
                stroke = if (dark) 0xFFFFFFFF.toInt() else 0xFF0A0A0E.toInt(),
                strokeDp = 2.5f,
            )
            "pixel" -> Bubble(
                fill = if (dark) 0xFF4B1D35.toInt() else 0xFF223E96.toInt(),
                fillEnd = if (dark) 0xFF1B0915.toInt() else 0xFF0C1845.toInt(),
                text = if (dark) 0xFFFAF4E8.toInt() else 0xFFF8F4E8.toInt(),
                stroke = 0xFFD8B467.toInt(),
                strokeDp = 2f,
                radii = Radii(0, 0, 0, 0),
                padH = 14,
                padTop = 10,
                padBottom = 10,
                lineHeight = 1.45f,
                bold = false,
            )
            else -> Bubble(
                fill = 0xFF2CA0FF.toInt(),
                fillEnd = 0xFF1468C9.toInt(),
                text = Color.WHITE,
                stroke = 0xFF14223B.toInt(),
                strokeDp = 2.5f,
                radii = Radii(20, 20, 6, 20),
                padH = 14,
                padTop = 10,
                padBottom = 10,
                lineHeight = 1.45f,
                bold = false,
            )
        }
    }

    fun composer(style: String, dark: Boolean): Composer {
        val tone = tokens(style, dark)
        return when (style) {
            "simple" -> Composer(
                fill = Color.TRANSPARENT,
                stroke = Color.TRANSPARENT,
                strokeDp = 0f,
                radiusDp = 4,
                sendFill = if (dark) 0xFFF05A2B.toInt() else 0xFFD9481E.toInt(),
                sendText = Color.WHITE,
                sendStroke = Color.TRANSPARENT,
                sendRadiusDp = 4,
            )
            "phantom" -> Composer(
                fill = tone.surface,
                stroke = if (dark) 0xFFFAFAFA.toInt() else 0xFF0D0D11.toInt(),
                strokeDp = 2.5f,
                radiusDp = 0,
                sendFill = 0xFFE60012.toInt(),
                sendText = 0xFFFFFFFF.toInt(),
                sendStroke = 0xFF0A0A0E.toInt(),
                sendRadiusDp = 0,
            )
            "pixel" -> Composer(
                fill = tone.surface,
                stroke = if (dark) 0xFFE6DEC8.toInt() else 0xFF1E2752.toInt(),
                strokeDp = 2f,
                radiusDp = 0,
                sendFill = 0xFFD8B467.toInt(),
                sendText = 0xFF090C1F.toInt(),
                sendStroke = 0xFF090C1F.toInt(),
                sendRadiusDp = 0,
            )
            else -> Composer(
                fill = tone.surface,
                stroke = if (dark) 0xFF3D6CA8.toInt() else 0xFF14223B.toInt(),
                strokeDp = 2.5f,
                radiusDp = 22,
                sendFill = if (dark) 0xFFFF4D5B.toInt() else 0xFFEE3B48.toInt(),
                sendText = Color.WHITE,
                sendStroke = 0xFF14223B.toInt(),
                sendRadiusDp = 999,
            )
        }
    }

    fun approval(style: String, dark: Boolean): Approval {
        val tone = tokens(style, dark)
        val composer = composer(style, dark)
        return when (style) {
            "simple" -> Approval(tone.surface, tone.ink, tone.muted, if (dark) argb(46, 255, 255, 255) else 0xFFD4D4CC.toInt(), 1f, 4, composer.sendFill, composer.sendText)
            "phantom" -> Approval(tone.surface, tone.ink, tone.muted, 0xFFE60012.toInt(), 2.5f, 0, composer.sendFill, composer.sendText)
            "pixel" -> Approval(tone.surface, tone.ink, tone.muted, 0xFFD8B467.toInt(), 2f, 0, composer.sendFill, composer.sendText)
            else -> Approval(
                fill = composer.fill,
                ink = tone.ink,
                muted = tone.muted,
                stroke = composer.stroke,
                strokeDp = 2f,
                radiusDp = 20,
                primaryFill = composer.sendFill,
                primaryText = Color.WHITE,
            )
        }
    }

    /** 和 src/chat/whaleMessageParts.ts 的 approvalCardCopy 同一套终态文案。 */
    fun approvalDetail(state: String, english: Boolean = false): String = if (english) when (state) {
        "pending" -> ""
        "accepted" -> "Approved."
        "failed" -> "Could not complete this action. Check the result."
        "declined" -> "Skipped."
        "cancelled" -> "Task stopped."
        "expired" -> "Request expired."
        "already" -> "Already handled."
        else -> "This request is no longer active."
    } else when (state) {
        "pending" -> ""
        "accepted" -> "已批准，正在执行。"
        "failed" -> "操作未能完成，请核对结果。"
        "declined" -> "已取消这次操作。"
        "cancelled" -> "任务已停止，这次确认不再执行。"
        "expired" -> "这条确认已过期，没有执行。"
        "already" -> "已经确认过了，没有再次执行。"
        else -> "任务已经结束，这次点击没有再执行。"
    }

    fun background(fill: Int, fillEnd: Int, stroke: Int, strokeDp: Float, radii: Radii, density: Float): GradientDrawable {
        val drawable = if (fillEnd != fill) {
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fill, fillEnd))
        } else {
            GradientDrawable().apply { setColor(fill) }
        }
        val tl = radii.topLeft * density
        val tr = radii.topRight * density
        val br = radii.bottomRight * density
        val bl = radii.bottomLeft * density
        drawable.cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
        if (strokeDp > 0f && stroke != Color.TRANSPARENT) {
            drawable.setStroke((strokeDp * density).roundToInt().coerceAtLeast(1), stroke)
        }
        return drawable
    }

    private fun assistant(style: String, dark: Boolean, tone: Tokens): Bubble {
        if (style == "phantom") {
            return solid(
                tone.surface,
                tone.ink,
                Radii(2, 2, 2, 2),
                14,
                10,
                10,
                1.55f,
                false,
                stroke = if (dark) 0xFFFAFAFA.toInt() else 0xFF0D0D11.toInt(),
                strokeDp = 2.5f,
            )
        }
        if (style == "pixel") {
            return Bubble(
                fill = if (dark) 0xFF1D3588.toInt() else 0xFFFFFDF6.toInt(),
                fillEnd = if (dark) 0xFF070E30.toInt() else 0xFFF5EEDC.toInt(),
                text = tone.ink,
                stroke = if (dark) 0xFFE6DEC8.toInt() else 0xFF1E2752.toInt(),
                strokeDp = 2f,
                radii = Radii(0, 0, 0, 0),
                padH = 14,
                padTop = 10,
                padBottom = 10,
                lineHeight = 1.55f,
                bold = false,
            )
        }
        if (style != "simple") {
            // cute — Pokémon Rotom Phone Battle Dialogue Frame
            return solid(
                tone.surface,
                tone.ink,
                Radii(18, 18, 18, 6),
                15,
                12,
                12,
                1.62f,
                false,
                stroke = if (dark) 0xFF3D6CA8.toInt() else 0xFF14223B.toInt(),
                strokeDp = 2.5f,
            )
        }
        return Bubble(
            fill = Color.TRANSPARENT,
            fillEnd = Color.TRANSPARENT,
            text = tone.ink,
            stroke = Color.TRANSPARENT,
            strokeDp = 0f,
            radii = Radii(0, 0, 0, 0),
            padH = 0,
            padTop = 4,
            padBottom = 8,
            lineHeight = 1.66f,
            bold = false,
        )
    }

    private fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
        (alpha shl 24) or (red shl 16) or (green shl 8) or blue

    private fun solid(
        fill: Int,
        text: Int,
        radii: Radii,
        padH: Int,
        padTop: Int,
        padBottom: Int,
        lineHeight: Float,
        bold: Boolean,
        stroke: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f,
    ) = Bubble(fill, fill, text, stroke, strokeDp, radii, padH, padTop, padBottom, lineHeight, bold)
}
