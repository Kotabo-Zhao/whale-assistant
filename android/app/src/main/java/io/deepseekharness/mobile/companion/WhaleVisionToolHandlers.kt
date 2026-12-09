package io.deepseekharness.mobile.companion

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import io.deepseekharness.mobile.accessibility.DeepSeekAccessibilityService
import io.deepseekharness.mobile.accessibility.WhaleFastPhoneController
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * 从庞大的 WhaleNativeToolRegistry 拆分出的多模态视觉与点击自检处理模块：
 * - `whale_phone_vision`：截屏 + 精简控件树融合识屏；
 * - `whale_phone_vision_click`：视觉定位点击 + Post-Action 450ms 页面变化自检；
 * - 副屏截屏叠加 0–1000 归一化坐标网格，使副屏与主屏视觉精度完全对齐。
 */
internal object WhaleVisionToolHandlers {

    fun handlePhoneVision(
        app: Context,
        name: String,
        question: String,
        withNotice: (String, () -> WhaleFastPhoneController.ScreenCaptureResult) -> WhaleFastPhoneController.ScreenCaptureResult,
    ): WhaleNativeToolRegistry.ToolOutcome {
        val service = DeepSeekAccessibilityService.current()
            ?: throw IllegalStateException("无障碍服务未开启，请先在「我的 → 手机能力」中开启鲸鱼助手无障碍服务")
        val cap = withNotice("正在看图识屏…") { service.captureScreenJpeg(annotateRefs = true) }
        if (!cap.ok || cap.jpeg == null) {
            return WhaleNativeToolRegistry.ToolOutcome(
                name,
                "看图识屏受限",
                false,
                JSONObject().put("error", cap.error ?: "截屏失败").toString(),
            )
        }
        val uiTree = runCatching { service.fastControl("fastTree", "").takeIf { it.ok }?.text.orEmpty() }.getOrDefault("")
        val analysis = WhaleVisionScreenAnalyzer.analyzeScreen(
            context = app,
            jpeg = cap.jpeg,
            screenWidth = cap.width,
            screenHeight = cap.height,
            packageName = cap.packageName,
            question = question,
            locateTarget = false,
            uiTreeSummary = uiTree,
        )
        return WhaleNativeToolRegistry.ToolOutcome(
            name,
            if (analysis.ok) "多模态看图识屏完成" else "视觉识屏失败",
            analysis.ok,
            JSONObject()
                .put("packageName", cap.packageName)
                .put("screenWidth", cap.width)
                .put("screenHeight", cap.height)
                .put("provider", analysis.provider)
                .put("model", analysis.model)
                .put("analysis", analysis.text)
                .toString(),
        )
    }

    fun handlePhoneVisionClick(
        app: Context,
        name: String,
        target: String,
        withCaptureNotice: (String, () -> WhaleFastPhoneController.ScreenCaptureResult) -> WhaleFastPhoneController.ScreenCaptureResult,
        withTapNotice: (String, () -> DeviceCommandResult) -> DeviceCommandResult,
    ): WhaleNativeToolRegistry.ToolOutcome {
        val service = DeepSeekAccessibilityService.current()
            ?: throw IllegalStateException("无障碍服务未开启，请先在「我的 → 手机能力」中开启鲸鱼助手无障碍服务")
        require(target.isNotEmpty()) { "缺少要视觉定位点击的目标 target" }
        // 先刷新控件树并分配 #ref，再截图标注，确保画面中的 #ref 与 lastSnapshot 完全一致
        val beforeTree = runCatching { service.fastControl("fastTree", "").takeIf { it.ok }?.text.orEmpty() }.getOrDefault("")
        val cap = withCaptureNotice("视觉定位「${target.take(10)}」…") { service.captureScreenJpeg(annotateRefs = true) }
        if (!cap.ok || cap.jpeg == null) {
            return WhaleNativeToolRegistry.ToolOutcome(
                name,
                "视觉截屏受限",
                false,
                JSONObject().put("error", cap.error ?: "截屏失败").toString(),
                mutating = true,
            )
        }
        val loc = WhaleVisionScreenAnalyzer.analyzeScreen(
            context = app,
            jpeg = cap.jpeg,
            screenWidth = cap.width,
            screenHeight = cap.height,
            packageName = cap.packageName,
            question = target,
            locateTarget = true,
            uiTreeSummary = beforeTree,
        )
        if (!loc.ok || (loc.ref == null && (loc.x == null || loc.y == null))) {
            return WhaleNativeToolRegistry.ToolOutcome(
                name,
                "未能在画面中找到目标",
                false,
                JSONObject().put("error", loc.text).put("provider", loc.provider).put("model", loc.model).toString(),
                mutating = true,
            )
        }
        val tapJson = JSONObject().put("action", "click")
        if (loc.ref != null) tapJson.put("ref", loc.ref)
        if (loc.x != null && loc.y != null) tapJson.put("x", loc.x).put("y", loc.y)
        var tapRes = withTapNotice("视觉点击「${loc.text.take(10)}」") { service.fastControl("fastAct", tapJson.toString()) }

        // Post-Action Dual-Mode Closed-Loop Verification：
        // 1) 等待 450ms 对比无障碍控件树变化；
        // 2) 若通过 #ref 点击后控件树无变化且持有视觉归一化坐标 (x, y)，自动触发一次精确坐标回退点击（绕过失效/伪装节点）；
        // 3) 若控件树仍无变化（常见于 Canvas/WebView/Flutter/游戏），执行 16×16 像素亮度差分确认画面是否真实变化。
        var groundingMode = if (loc.ref != null) "som_ref" else "som_coord"
        var fallbackCoordTap = false
        var visualChangeRatio = -1.0
        var screenChanged = false
        var verifyHint = ""
        if (tapRes.ok) {
            runCatching { Thread.sleep(450L) }
            var afterTree = runCatching { service.fastControl("fastTree", "").takeIf { it.ok }?.text.orEmpty() }.getOrDefault("")
            screenChanged = beforeTree.isBlank() || afterTree.isBlank() || afterTree != beforeTree

            if (!screenChanged && loc.ref != null && loc.x != null && loc.y != null) {
                val coordOnly = JSONObject()
                    .put("action", "click")
                    .put("x", loc.x)
                    .put("y", loc.y)
                val retryRes = withTapNotice("坐标复核点击「${loc.text.take(10)}」") {
                    service.fastControl("fastAct", coordOnly.toString())
                }
                if (retryRes.ok) {
                    tapRes = retryRes
                    fallbackCoordTap = true
                    groundingMode = "som_coord_fallback"
                    runCatching { Thread.sleep(400L) }
                    afterTree = runCatching { service.fastControl("fastTree", "").takeIf { it.ok }?.text.orEmpty() }.getOrDefault("")
                    screenChanged = beforeTree.isBlank() || afterTree.isBlank() || afterTree != beforeTree
                }
            }

            if (!screenChanged) {
                val afterCap = runCatching { service.captureScreenJpeg(annotateRefs = false) }.getOrNull()
                if (afterCap != null && afterCap.ok && afterCap.jpeg != null) {
                    visualChangeRatio = computeVisualChangeRatio(cap.jpeg, afterCap.jpeg)
                    if (visualChangeRatio >= 0.035) {
                        screenChanged = true
                    }
                }
            }

            if (!screenChanged) {
                verifyHint = "已尝试双模视觉点击与坐标复核，但控件树与画面像素均未检测到显著变化（可能被遮挡或目标不可点），建议重新看屏确认。"
                if (cap.packageName.isNotBlank()) {
                    runCatching {
                        WhaleMobileAppTipsStore.recordTip(app, cap.packageName, "点击「${loc.text.take(18)}」后页面未立即变化，需注意弹窗遮挡或先刷新控件树")
                    }
                }
            }
        }
        val posDesc = if (loc.ref != null && !fallbackCoordTap) "#${loc.ref}" else "(${loc.x},${loc.y})"
        return WhaleNativeToolRegistry.ToolOutcome(
            name,
            "视觉点击「${loc.text}」$posDesc",
            tapRes.ok,
            JSONObject()
                .put("clicked", tapRes.ok)
                .put("verifiedScreenChanged", screenChanged)
                .put("groundingMode", groundingMode)
                .put("fallbackCoordTap", fallbackCoordTap)
                .apply { if (visualChangeRatio >= 0.0) put("visualChangeRatio", Math.round(visualChangeRatio * 1000.0) / 1000.0) }
                .put("label", loc.text)
                .put("ref", loc.ref ?: JSONObject.NULL)
                .put("x", loc.x ?: JSONObject.NULL)
                .put("y", loc.y ?: JSONObject.NULL)
                .put("detail", tapRes.text)
                .apply { if (verifyHint.isNotBlank()) put("verifyHint", verifyHint) }
                .toString(),
            mutating = true,
        )
    }

    /** 轻量 16×16 亮度差分，用于 Canvas/WebView/游戏等无障碍树静态场景的点击后画面变化检测。 */
    internal fun computeVisualChangeRatio(beforeJpeg: ByteArray, afterJpeg: ByteArray): Double {
        return runCatching {
            val b1 = BitmapFactory.decodeByteArray(beforeJpeg, 0, beforeJpeg.size) ?: return -1.0
            val b2 = BitmapFactory.decodeByteArray(afterJpeg, 0, afterJpeg.size) ?: run { b1.recycle(); return -1.0 }
            val s1 = android.graphics.Bitmap.createScaledBitmap(b1, 16, 16, true)
            val s2 = android.graphics.Bitmap.createScaledBitmap(b2, 16, 16, true)
            b1.recycle()
            b2.recycle()
            var changed = 0
            val total = 16 * 16
            for (y in 0 until 16) {
                for (x in 0 until 16) {
                    val p1 = s1.getPixel(x, y)
                    val p2 = s2.getPixel(x, y)
                    val l1 = (Color.red(p1) * 30 + Color.green(p1) * 59 + Color.blue(p1) * 11) / 100
                    val l2 = (Color.red(p2) * 30 + Color.green(p2) * 59 + Color.blue(p2) * 11) / 100
                    if (kotlin.math.abs(l1 - l2) >= 18) changed += 1
                }
            }
            s1.recycle()
            s2.recycle()
            changed.toDouble() / total.toDouble()
        }.getOrDefault(-1.0)
    }

    /** 给副屏 JPEG 叠加与主屏一致的极淡 10×10 归一化（0–1000）坐标网格与 200/500/800 刻度。 */
    fun overlayNormalizedGrid(jpeg: ByteArray): ByteArray {
        return runCatching {
            val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
            val bmp = src.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            src.recycle()
            val canvas = Canvas(bmp)
            val w = bmp.width.toFloat()
            val h = bmp.height.toFloat()
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(46, 255, 255, 255)
                strokeWidth = 1f
            }
            val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 255, 240, 140)
                textSize = (w * 0.022f).coerceIn(14f, 24f)
            }
            for (step in 1..9) {
                val ratio = step / 10f
                val gx = w * ratio
                val gy = h * ratio
                canvas.drawLine(gx, 0f, gx, h, gridPaint)
                canvas.drawLine(0f, gy, w, gy, gridPaint)
                if (step in setOf(2, 5, 8)) {
                    val label = (step * 100).toString()
                    canvas.drawText(label, gx + 3f, tickPaint.textSize + 4f, tickPaint)
                    canvas.drawText(label, 4f, gy - 3f, tickPaint)
                }
            }
            val out = ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
            bmp.recycle()
            out.toByteArray()
        }.getOrDefault(jpeg)
    }
}
