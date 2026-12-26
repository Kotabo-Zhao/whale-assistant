package io.deepseekharness.mobile.companion

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * 桌宠端 3 套主题 × 10 种状态独立极简微光矢量动画（60 FPS 原生 Canvas）：
 * - phantom（怪盗团·女神异闻录 5）：绯红锯齿五角星 / 怪盗白面具剪影 / 预告信锐角闪光
 * - cute（鲸鱼娘·宝可梦洛托姆图鉴）：轻晃精灵球 / 水系双层海浪 / 洛托姆雷达指针 / 星芒脉冲
 * - simple（极简）：Grok 同款六瓣星花/菱形棱镜/声呐雷达/双齿轮
 */
internal class WhaleVectorStatusView(context: Context) : View(context) {
    private val stylePref = io.deepseekharness.mobile.AppThemePreference.interfaceStyle(context)
    private val baseColor = when (stylePref) {
        "phantom" -> Color.parseColor("#E60012")
        "pixel" -> Color.parseColor("#D8B467")
        "cute" -> Color.parseColor("#1C8EF9")
        else -> io.deepseekharness.mobile.WhaleDesign.of(context).accent
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = baseColor
    }
    private val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = baseColor
        alpha = 96
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = baseColor
    }
    private val rotomRedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EE4B59")
    }
    private val rect = RectF()
    private val path = Path()
    private var t = 0f
    private var category = "thinking"

    private val motionReduced = runCatching {
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            t = it.animatedValue as Float
            invalidate()
        }
    }

    fun setCategoryColor(category: String) {
        this.category = category
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!motionReduced && !animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val r = s * 0.38f
        val sw = maxOf(1.6f, s * 0.088f)
        strokePaint.strokeWidth = sw
        softPaint.strokeWidth = sw * 0.85f
        val ang = t * 360f
        val rad = t * Math.PI * 2.0
        val rock = (sin(rad) * 8.0).toFloat()

        when (category) {
            "code" -> {
                rect.set(cx - r, cy - r * 0.82f, cx + r, cy + r * 0.82f)
                canvas.drawRoundRect(rect, s * 0.14f, s * 0.14f, softPaint)
                val px = cx - r * 0.45f
                canvas.drawLine(px, cy - r * 0.28f, px + r * 0.34f, cy, strokePaint)
                canvas.drawLine(px + r * 0.34f, cy, px, cy + r * 0.28f, strokePaint)
                strokePaint.alpha = (100 + 155 * (0.5 + 0.5 * sin(rad * 2.0))).toInt()
                canvas.drawLine(cx + r * 0.08f, cy + r * 0.28f, cx + r * 0.52f, cy + r * 0.28f, strokePaint)
                strokePaint.alpha = 255
            }
            "web" -> {
                canvas.drawCircle(cx, cy, r, softPaint)
                if (stylePref == "cute") {
                    canvas.save(); canvas.rotate(ang, cx, cy)
                    path.reset()
                    path.moveTo(cx, cy - r * 0.78f); path.lineTo(cx + r * 0.28f, cy)
                    path.lineTo(cx, cy + r * 0.78f); path.lineTo(cx - r * 0.28f, cy); path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.restore()
                } else {
                    rect.set(cx - r, cy - r, cx + r, cy + r)
                    canvas.drawArc(rect, ang, 100f, false, strokePaint)
                    canvas.drawCircle(cx + (cos(rad) * r).toFloat(), cy + (sin(rad) * r).toFloat(), sw * 0.9f, fillPaint)
                }
            }
            "file" -> {
                rect.set(cx - r * 0.78f, cy - r, cx + r * 0.78f, cy + r)
                canvas.drawRoundRect(rect, s * 0.12f, s * 0.12f, softPaint)
                for (i in 0..2) {
                    val y = cy - r * 0.42f + i * r * 0.42f
                    val prog = ((t + i * 0.26f) % 1f)
                    val len = r * (0.35f + 0.55f * sin(prog * Math.PI).toFloat())
                    canvas.drawLine(cx - r * 0.42f, y, cx - r * 0.42f + len, y, strokePaint)
                }
            }
            "tasks" -> {
                canvas.drawCircle(cx, cy, r * 0.92f, softPaint)
                val pulse = 0.65f + 0.35f * sin(rad).toFloat()
                strokePaint.alpha = (160 + 95 * pulse).toInt().coerceIn(0, 255)
                canvas.drawLine(cx - r * 0.42f, cy + r * 0.02f, cx - r * 0.1f, cy + r * 0.36f, strokePaint)
                canvas.drawLine(cx - r * 0.1f, cy + r * 0.36f, cx + r * 0.46f, cy - r * 0.32f, strokePaint)
                strokePaint.alpha = 255
            }
            "memory" -> {
                val pts = Array(3) { i ->
                    val a = rad * 0.5 + i * (Math.PI * 2.0 / 3.0)
                    Pair(cx + (cos(a) * r * 0.82f).toFloat(), cy + (sin(a) * r * 0.82f).toFloat())
                }
                for (i in 0..2) {
                    val j = (i + 1) % 3
                    canvas.drawLine(pts[i].first, pts[i].second, pts[j].first, pts[j].second, softPaint)
                }
                pts.forEachIndexed { i, (x, y) ->
                    val p = 0.7f + 0.45f * sin(rad * 2.0 + i * 2.0).toFloat()
                    canvas.drawCircle(x, y, sw * 0.85f * p, fillPaint)
                }
            }
            "phone" -> {
                for (i in 0..1) {
                    val prog = (t + i * 0.5f) % 1f
                    strokePaint.alpha = ((1f - prog) * 240).toInt().coerceIn(0, 255)
                    canvas.drawCircle(cx, cy, r * (0.25f + prog * 0.82f), strokePaint)
                }
                strokePaint.alpha = 255
                canvas.drawCircle(cx, cy, sw * 0.9f, fillPaint)
            }
            "worker" -> {
                drawSpokes(canvas, cx - r * 0.34f, cy - r * 0.22f, r * 0.48f, ang, 6)
                drawSpokes(canvas, cx + r * 0.36f, cy + r * 0.26f, r * 0.38f, -ang * 1.25f, 6)
            }
            "analyzing", "reasoning" -> {
                if (stylePref == "phantom") {
                    // 怪盗团预告信斜切对话卡 + 跃动三点
                    path.reset()
                    path.moveTo(cx - r * 0.92f, cy - r * 0.48f)
                    path.lineTo(cx + r * 0.96f, cy - r * 0.62f)
                    path.lineTo(cx + r * 0.84f, cy + r * 0.62f)
                    path.lineTo(cx - r * 0.88f, cy + r * 0.72f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    for (i in -1..1) {
                        val lift = sin(rad * 2.2 + i * 1.1).toFloat() * r * 0.16f
                        canvas.drawCircle(cx + i * r * 0.4f, cy + r * 0.08f - lift, sw * 0.78f, fillPaint)
                    }
                } else if (stylePref == "cute") {
                    // 鲸鱼娘双层海浪波纹
                    for (row in 0..1) {
                        val baseY = cy + (if (row == 0) -r * 0.28f else r * 0.32f)
                        path.reset()
                        for (k in 0..10) {
                            val fx = cx - r + (2f * r * k / 10f)
                            val fy = baseY + sin(rad * 1.5 + k * 0.75 + row * 1.5).toFloat() * r * 0.22f
                            if (k == 0) path.moveTo(fx, fy) else path.lineTo(fx, fy)
                        }
                        canvas.drawPath(path, if (row == 0) strokePaint else softPaint)
                    }
                } else {
                    // 极简菱形棱镜旋转
                    canvas.save(); canvas.rotate(ang * 0.7f, cx, cy)
                    path.reset()
                    path.moveTo(cx, cy - r); path.lineTo(cx + r, cy); path.lineTo(cx, cy + r); path.lineTo(cx - r, cy); path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.restore()
                }
            }
            else -> {
                if (stylePref == "phantom") {
                    // 怪盗团尖翼面具剪影轻摆
                    canvas.save(); canvas.rotate(rock, cx, cy)
                    path.reset()
                    path.moveTo(cx - r * 0.95f, cy - r * 0.42f)
                    path.lineTo(cx, cy - r * 0.08f)
                    path.lineTo(cx + r * 0.95f, cy - r * 0.42f)
                    path.lineTo(cx + r * 0.72f, cy + r * 0.42f)
                    path.lineTo(cx, cy + r * 0.18f)
                    path.lineTo(cx - r * 0.72f, cy + r * 0.42f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(cx - r * 0.36f, cy + r * 0.04f, sw * 0.8f, fillPaint)
                    canvas.drawCircle(cx + r * 0.36f, cy + r * 0.04f, sw * 0.8f, fillPaint)
                    canvas.restore()
                } else if (stylePref == "cute") {
                    // 宝可梦洛托姆轻晃精灵球 + 冒升水系小泡泡
                    canvas.save(); canvas.rotate(rock * 1.4f, cx, cy)
                    rect.set(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f)
                    canvas.drawArc(rect, 180f, 180f, true, rotomRedPaint)
                    canvas.drawCircle(cx, cy, r * 0.85f, strokePaint)
                    canvas.drawLine(cx - r * 0.85f, cy, cx + r * 0.85f, cy, strokePaint)
                    canvas.drawCircle(cx, cy, r * 0.28f, fillPaint)
                    canvas.restore()
                    val by = ((t * 1.4f) % 1f) * r * 0.55f
                    canvas.drawCircle(cx + r * 0.72f, cy - r * 0.4f - by, sw * 0.65f, fillPaint)
                } else {
                    drawSpokes(canvas, cx, cy, r, ang * 0.85f, 6)
                    val pulse = 0.78f + 0.3f * sin(rad * 2.0).toFloat()
                    canvas.drawCircle(cx, cy, sw * 0.95f * pulse, fillPaint)
                }
            }
        }
    }

    private fun drawSpokes(canvas: Canvas, cx: Float, cy: Float, radius: Float, deg: Float, count: Int) {
        canvas.save()
        canvas.rotate(deg, cx, cy)
        val inner = radius * 0.36f
        for (i in 0 until count) {
            val a = Math.toRadians(i * (360.0 / count))
            val wave = 0.78f + 0.22f * sin(t * Math.PI * 2.0 + i * 1.05).toFloat()
            val outer = radius * wave
            canvas.drawLine(
                cx + (cos(a) * inner).toFloat(),
                cy + (sin(a) * inner).toFloat(),
                cx + (cos(a) * outer).toFloat(),
                cy + (sin(a) * outer).toFloat(),
                strokePaint,
            )
        }
        canvas.restore()
    }
}
