package io.deepseekharness.mobile.accessibility

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box

/** Noninteractive highlight. Its layout is never used as an input coordinate. */
@Suppress("ViewConstructor") // Programmatic only. The reviewed target box is required.
internal class GuideMarker(context: Context, private val box: Box) : View(context) {
    private val unit = resources.displayMetrics.density
    private val location = IntArray(2)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = false
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(location)
        rect.set(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
        rect.offset(-location[0].toFloat(), -location[1].toFloat())
        rect.inset(-3 * unit, -3 * unit)
        edge.color = 0xffffffff.toInt()
        edge.strokeWidth = 6 * unit
        canvas.drawRoundRect(rect, 12 * unit, 12 * unit, edge)
        edge.color = 0xff1162f8.toInt()
        edge.strokeWidth = 3 * unit
        canvas.drawRoundRect(rect, 12 * unit, 12 * unit, edge)
    }
}

/** The compass is a native drawing so it remains legible at every display density. */
internal class GuideCompass(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needle = Path().apply {
        moveTo(7f, -7f)
        lineTo(3.4f, 3.4f)
        lineTo(-7f, 7f)
        lineTo(-3.4f, -3.4f)
        close()
    }
    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        val unit = minOf(width, height) / 48f
        canvas.scale(unit, unit)
        paint.style = Paint.Style.STROKE
        paint.color = 0xffffffff.toInt()
        paint.strokeWidth = 1.8f
        canvas.drawCircle(0f, 0f, 12.4f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawPath(needle, paint)
        paint.color = 0xff1365ed.toInt()
        canvas.drawCircle(0f, 0f, 1.6f, paint)
        canvas.restore()
    }
}
