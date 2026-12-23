package io.deepseekharness.mobile.accessibility

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.deepseekharness.mobile.AppForeground
import io.deepseekharness.mobile.AppLanguage
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** No externally supplied commands. Only a foreground user or the guide-only tile can start it. */
internal object GuideBridge {
    private val ui by lazy { Handler(Looper.getMainLooper()) }

    private fun status(context: Context, service: DeepSeekAccessibilityService?): String = when {
        service == null -> "permission"
        AndroidGuideScreen.selected(context).isEmpty() -> "packages"
        service.isLockedOrScreenOff() -> "locked"
        DeviceControlState.current.phase in setOf("paused", "stopped") -> "paused"
        else -> "ready"
    }

    fun dashboard(context: Context, request: JSONObject): JSONObject {
        val command = request.optString("operation")
        val mode = if (request.optString("mode") == "drive") Mode.ASSIST else Mode.GUIDE
        val voice = request.optBoolean("voice", false)
        val study = request.optBoolean("study", false)
        return dispatch {
            val service = DeepSeekAccessibilityService.current()
            val normal = status(context, service)
            val launch = if (study) context.packageManager.getLaunchIntentForPackage(Vocabulary.APP) else null
            val state = when {
                !study || normal !in setOf("ready", "packages") -> normal
                launch == null -> "missing"
                Vocabulary.APP !in AndroidGuideScreen.selected(context) -> "packages"
                else -> normal
            }
            val ok = when (command) {
                "guideStop" -> { service?.guide?.stop(); true }
                "guideStart" -> state == "ready" && service != null && AppForeground.isForeground() &&
                    if (!study) start(service, mode, voice)
                    else mode == Mode.ASSIST && launch != null && start(service, mode, false, true) &&
                        runCatching {
                            context.startActivity(launch.setPackage(Vocabulary.APP)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                            true
                        }.getOrElse { service.guide?.stop(); false }
                else -> command == "guideStatus"
            }
            JSONObject().put("ok", ok).put("status", state)
                .put("active", service?.guide != null).put("self", context.packageName)
                .put("allowed", AndroidGuideScreen.selected(context).size)
        }
    }

    fun toggleGuideOnly(context: Context): Boolean {
        val service = DeepSeekAccessibilityService.current() ?: return false
        service.guide?.let { it.stop(); return true }
        return status(context, service) == "ready" && start(service, Mode.GUIDE, false)
    }

    private fun start(service: DeepSeekAccessibilityService, mode: Mode, voice: Boolean, studyOnly: Boolean = false): Boolean {
        if (service.guide != null || service.isLockedOrScreenOff()) return false
        val overlay = GuideOverlay(service, AndroidGuideScreen(service, studyOnly), mode, AppLanguage.current(service) == "en",
            voice, studyOnly = studyOnly, onClosed = { if (service.guide === it) service.guide = null })
        service.guide = overlay
        return overlay.start()
    }

    fun stopActive() {
        val existing = DeepSeekAccessibilityService.current()?.guide ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) existing.stop() else ui.post { existing.stop() }
    }

    private fun dispatch(work: () -> JSONObject): JSONObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return work()
        val task = FutureTask(work)
        check(ui.post(task))
        return try {
            task.get(3, TimeUnit.SECONDS)
        } finally {
            ui.removeCallbacks(task)
            task.cancel(false)
        }
    }
}
