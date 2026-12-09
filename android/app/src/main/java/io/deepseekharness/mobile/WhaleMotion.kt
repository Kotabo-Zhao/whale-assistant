package io.deepseekharness.mobile

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.PathInterpolator
import android.webkit.WebView

/**
 * 原生界面风格动效（界面共四套：simple / cute / phantom / pixel）。
 *
 * - 极简·精密仪器（simple）：140ms 指数减速曲线 + 4dp 轻位移，零过冲；
 * - 鲸鱼娘·宝可梦图鉴（cute）：250ms 柔和微弹曲线 + 10dp 轻浮入场 + 掌机弹性按压回弹；
 * - 怪盗·女神异闻录（phantom）：165ms 锐利过冲切入曲线 + 2dp 斜切重击按压回弹；
 * - 像素·复古游戏（pixel）：110ms 利落零过冲 JRPG 窗口切换 + 2dp 硬位移像素按压反馈。
 * - 全程使用 `withLayer()` 硬件合成层，并在系统省电模式/低电量/减少动效时自动降级为零开销直切。
 */
internal object WhaleMotion {
    private val grokCurve = PathInterpolator(0.16f, 1f, 0.3f, 1f)
    private val cuteCurve = PathInterpolator(0.22f, 1.16f, 0.36f, 1f)
    private val phantomCurve = PathInterpolator(0.18f, 1.32f, 0.32f, 1f)
    private val pixelCurve = PathInterpolator(0.2f, 1f, 0.2f, 1f)

    private fun styleOf(context: Context): String =
        context.getSharedPreferences("whale-interface", 0).getString("style", "cute") ?: "cute"

    fun enabled(context: Context? = null): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled()) return false
        if (context == null) return true
        return WhalePowerGovernor.current(context) != WhalePowerGovernor.Profile.ECO
    }

    fun enter(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationY = 0f
        val profile = WhalePowerGovernor.current(view.context)
        if (!ValueAnimator.areAnimatorsEnabled() || profile == WhalePowerGovernor.Profile.ECO) return

        val style = styleOf(view.context)
        val scale = WhalePowerGovernor.durationScale(profile)
        val baseMs = when (style) {
            "pixel" -> 110L
            "simple" -> 140L
            "phantom" -> 165L
            else -> 250L
        }
        val duration = (baseMs * scale).toLong().coerceAtLeast(80L)
        val liftDp = when (style) {
            "pixel" -> 2f
            "simple" -> 4f
            "phantom" -> 10f
            else -> 10f
        }
        val startScale = when (style) {
            "pixel" -> 0.99f
            "simple" -> 0.985f
            "phantom" -> 0.92f
            else -> 0.96f
        }
        val curve = when (style) {
            "pixel" -> pixelCurve
            "simple" -> grokCurve
            "phantom" -> phantomCurve
            else -> cuteCurve
        }

        view.alpha = 0f
        view.scaleX = startScale
        view.scaleY = startScale
        view.translationY = liftDp * view.resources.displayMetrics.density
        view.animate()
            .withLayer()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(duration)
            .setInterpolator(curve)
            .withEndAction {
                view.alpha = 1f
                view.scaleX = 1f
                view.scaleY = 1f
                view.translationY = 0f
            }
            .start()
    }

    fun overlay(params: android.view.WindowManager.LayoutParams, critical: Boolean = false) {
        params.windowAnimations = if (!enabled()) 0 else if (critical) R.style.WhaleControlMotion else R.style.WhaleOverlayMotion
    }

    fun feedback(view: View) {
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationY = 0f
        val profile = WhalePowerGovernor.current(view.context)
        if (!ValueAnimator.areAnimatorsEnabled() || profile == WhalePowerGovernor.Profile.ECO) return

        val style = styleOf(view.context)
        val density = view.resources.displayMetrics.density
        if (style == "pixel") {
            // 16-Bit 像素硬位移按压：干脆右下偏移 2dp 后立即复位，零弹性过冲
            val pxShift = 2f * density
            view.animate()
                .withLayer()
                .translationX(pxShift)
                .translationY(pxShift)
                .setDuration(40L)
                .withEndAction {
                    view.animate()
                        .withLayer()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(70L)
                        .setInterpolator(pixelCurve)
                        .start()
                }
                .start()
            return
        }
        if (style == "phantom") {
            // 怪盗团波普重击按压：干脆切入阴影后凌厉回弹
            view.animate()
                .withLayer()
                .translationX(2f * density)
                .translationY(2f * density)
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(38L)
                .withEndAction {
                    view.animate()
                        .withLayer()
                        .translationX(0f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(135L)
                        .setInterpolator(phantomCurve)
                        .start()
                }
                .start()
            return
        }

        val cute = style != "simple"
        val downScale = if (cute) 0.935f else 0.97f
        view.animate()
            .withLayer()
            .scaleX(downScale)
            .scaleY(downScale)
            .setDuration(46L)
            .withEndAction {
                view.animate()
                    .withLayer()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(if (cute) 175L else 105L)
                    .setInterpolator(if (cute) cuteCurve else grokCurve)
                    .start()
            }
            .start()
    }

    fun webCSS() = """
        @keyframes whale-surface-in {from{opacity:0;transform:translate3d(0,5px,0)}to{opacity:1;transform:translate3d(0,0,0)}}
        button,input,textarea {transition:background-color 120ms ease-out,border-color 120ms ease-out,opacity 120ms ease-out,transform 110ms ease-out}
        button:active {transform:scale(.975)}
        [role=dialog],[role=menu] {animation:whale-surface-in 180ms cubic-bezier(.16,1,.3,1) backwards}
        @media(prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;transition:none!important}button:active{transform:none}}
        :root[data-motion-reduced=true] *,:root[data-motion-reduced=true] *::before,:root[data-motion-reduced=true] *::after,
        :root[data-power-profile=eco] *,:root[data-power-profile=eco] *::before,:root[data-power-profile=eco] *::after{animation:none!important;transition:none!important}
        :root[data-motion-reduced=true] button:active,:root[data-power-profile=eco] button:active{transform:none}
    """.trimIndent()

    fun sync(web: WebView) {
        val profile = WhalePowerGovernor.current(web.context)
        val reduced = !ValueAnimator.areAnimatorsEnabled() || profile == WhalePowerGovernor.Profile.ECO
        web.evaluateJavascript(
            "if(document.documentElement){document.documentElement.dataset.motionReduced='$reduced';document.documentElement.dataset.powerProfile='${profile.wireValue}';}",
            null,
        )
    }
}
