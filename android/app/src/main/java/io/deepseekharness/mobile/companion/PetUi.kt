package io.deepseekharness.mobile.companion

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import io.deepseekharness.mobile.AppLanguage
import io.deepseekharness.mobile.AppThemePreference
import io.deepseekharness.mobile.R
import kotlin.math.roundToInt

/**
 * Quiet-Luxury & Borderless Tonal Design Tokens for all native Android overlay windows.
 * Uses subtle tonal stepping + whisper-thin 1px translucent edges instead of heavy 2dp borders.
 */
internal class PetUi(private val context: Context) {
    val palette = AppThemePreference.palette(AppLanguage.localizedContext(context))
    val dark: Boolean = (palette.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val styleName = context.getSharedPreferences("whale-interface", 0).getString("style", "cute") ?: "cute"
    val simple = styleName == "simple"
    val usagi = styleName == "usagi"
    val pixel = styleName == "pixel"

    val surface: Int = when {
        pixel -> Color.parseColor(if (dark) "#0E1A4A" else "#FBF7EC")
        usagi -> Color.parseColor(if (dark) "#231D17" else "#FFFDF7")
        simple -> Color.parseColor(if (dark) "#141517" else "#FFFFFF")
        else -> Color.parseColor(if (dark) "#111D30" else "#FFFFFF")
    }
    val canvas: Int = when {
        pixel -> Color.parseColor(if (dark) "#060917" else "#F4EDE0")
        usagi -> Color.parseColor(if (dark) "#1D1712" else "#FFF7E2")
        simple -> Color.parseColor(if (dark) "#0C0D0F" else "#F7F6F2")
        else -> Color.parseColor(if (dark) "#09111D" else "#DCEEFF")
    }
    val ink: Int = when {
        pixel -> Color.parseColor(if (dark) "#F5F0E3" else "#171C36")
        usagi -> Color.parseColor(if (dark) "#F5ECDC" else "#3D2616")
        simple -> Color.parseColor(if (dark) "#F2F2F0" else "#111214")
        else -> Color.parseColor(if (dark) "#EAF1FB" else "#0F223D")
    }
    val muted: Int = when {
        pixel -> Color.parseColor(if (dark) "#A6B2D8" else "#525978")
        usagi -> Color.parseColor(if (dark) "#B7A28A" else "#7E624A")
        simple -> Color.parseColor(if (dark) "#96989E" else "#6A6D73")
        else -> Color.parseColor(if (dark) "#8AA2C2" else "#5C7394")
    }
    val accent: Int = when {
        pixel -> Color.parseColor(if (dark) "#D8B467" else "#1E3A8A")
        usagi -> Color.parseColor(if (dark) "#F0B85A" else "#D98B24")
        simple -> Color.parseColor(if (dark) "#F05A2B" else "#D9481E")
        else -> Color.parseColor(if (dark) "#67B8FF" else "#2E7CF6")
    }
    val rose: Int = when {
        pixel -> Color.parseColor(if (dark) "#9FD3FF" else "#B83B42")
        usagi -> Color.parseColor(if (dark) "#EB8DA0" else "#E87A90")
        simple -> Color.parseColor(if (dark) "#F05A2B" else "#D9481E")
        else -> Color.parseColor(if (dark) "#F59BB9" else "#F27AA3")
    }
    val honey: Int = palette.getColor(R.color.pet_honey)
    val soft: Int = when {
        pixel -> Color.parseColor(if (dark) "#162768" else "#EBE1CB")
        usagi -> Color.parseColor(if (dark) "#2E261E" else "#F6EDD6")
        simple -> Color.parseColor(if (dark) "#1C1E22" else "#EFECE6")
        else -> Color.parseColor(if (dark) "#142238" else "#E8F0F9")
    }
    val primary: Int = when {
        pixel -> Color.parseColor(if (dark) "#D8B467" else "#1E3A8A")
        usagi -> Color.parseColor(if (dark) "#D99634" else "#FFE478")
        simple -> Color.parseColor(if (dark) "#F05A2B" else "#D9481E")
        else -> Color.parseColor(if (dark) "#3B8EF5" else "#2E7CF6")
    }
    val onPrimary: Int = when {
        pixel -> Color.parseColor(if (dark) "#090C1F" else "#F8F4E8")
        usagi -> Color.parseColor(if (dark) "#1A130B" else "#3D2616")
        else -> Color.parseColor("#FFFFFF")
    }
    // Theme-aligned stroke/border alpha (Final Fantasy silver-ivory / sumi-indigo frame, Usagi manga ink, Simple/Cute hairline)
    val line: Int = when {
        pixel -> Color.parseColor(if (dark) "#E6DEC8" else "#1E2752")
        usagi -> if (dark) Color.argb(64, 217, 160, 123) else Color.argb(72, 61, 38, 22)
        simple -> if (dark) Color.argb(26, 255, 255, 255) else Color.argb(24, 17, 18, 20)
        else -> if (dark) Color.argb(28, 180, 216, 255) else Color.argb(22, 15, 34, 61)
    }
    val alert: Int = palette.getColor(R.color.pet_alert)
    val answer: Int = when {
        pixel -> Color.parseColor(if (dark) "#142466" else "#F5EEDC")
        usagi -> Color.parseColor(if (dark) "#28211A" else "#FFFBF0")
        simple -> Color.parseColor(if (dark) "#18191C" else "#F7F6F2")
        else -> Color.parseColor(if (dark) "#16263F" else "#F4F8FD")
    }

    fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
    fun string(id: Int): String = palette.getString(id)

    fun shape(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = when {
            pixel -> 0f
            simple -> dp(minOf(6, radius)).toFloat()
            else -> dp(radius).toFloat()
        }
        if (stroke != null) setStroke(if (pixel) dp(2) else 1, stroke)
    }

    fun action(fill: Int, radius: Int, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf((accent and 0x00ffffff) or 0x1E000000), shape(fill, radius, stroke), null)

    fun divider() = View(context).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
    }

    fun text(value: CharSequence, size: Float, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        letterSpacing = if (bold) -0.015f else 0f
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun leadingIcon(view: TextView, id: Int, size: Int = 16) = with(view) {
        val icon = requireNotNull(palette.getDrawable(id)).mutate().apply {
            setTint(currentTextColor)
            setBounds(0, 0, dp(size), dp(size))
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = dp(6)
    }

    fun header(title: String, subtitle: String? = null, end: View? = null, icon: Int = R.drawable.ic_pet_whale): LinearLayout {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(10), dp(10))
        }
        row.background = GradientDrawable().apply {
            setColor(surface)
            val r = dp(if (pixel) 0 else if (simple) 18 else 24).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        if (simple) {
            row.addView(android.widget.ImageView(context).apply {
                setImageDrawable(palette.getDrawable(icon)?.mutate()?.apply { setTint(accent) })
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = shape(soft, 12)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        } else {
            row.addView(PetPortrait(context, this, icon), LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
            addView(text(title, 15.5f, ink, true).apply { ViewCompat.setAccessibilityHeading(this, true) })
            if (!subtitle.isNullOrBlank()) addView(text(subtitle, 11.5f, muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (end != null) row.addView(end)
        return row
    }

    fun close(onClick: () -> Unit) = text("×", 21f, muted).apply {
        contentDescription = string(R.string.pet_menu_close)
        gravity = Gravity.CENTER
        minWidth = dp(40)
        minHeight = dp(40)
        background = action(Color.TRANSPARENT, 999)
        isFocusable = true
        setOnClickListener { io.deepseekharness.mobile.WhaleMotion.feedback(this); onClick() }
    }

    fun editor(field: EditText) = field.apply {
        setTextColor(ink)
        setHintTextColor(muted)
        textSize = 15f
        gravity = Gravity.TOP or Gravity.START
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = shape(soft, 16)
    }

    fun dialogBuilder(title: String, subtitle: String?, icon: Int, end: View? = null): AlertDialog.Builder {
        val darkMode = palette.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val theme = if (darkMode) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        return AlertDialog.Builder(context, theme).setCustomTitle(header(title, subtitle, end, icon))
    }

    fun finishDialog(dialog: AlertDialog, widthDp: Int = 364) {
        dialog.window?.apply {
            setWindowAnimations(if (io.deepseekharness.mobile.WhaleMotion.enabled()) R.style.WhaleOverlayMotion else 0)
            setBackgroundDrawable(shape(surface, 24, line))
            setLayout(
                minOf(dp(widthDp), (context.resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(1)),
                WindowManager.LayoutParams.WRAP_CONTENT,
            )
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        for (id in listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE)) {
            dialog.getButton(id)?.apply {
                isAllCaps = false
                minHeight = dp(44)
                setTextColor(if (id == AlertDialog.BUTTON_POSITIVE) onPrimary else accent)
                background = action(if (id == AlertDialog.BUTTON_POSITIVE) primary else Color.TRANSPARENT, 999)
            }
        }
    }
}
