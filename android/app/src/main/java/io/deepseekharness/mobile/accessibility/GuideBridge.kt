package io.deepseekharness.mobile.accessibility

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.deepseekharness.mobile.AppForeground
import io.deepseekharness.mobile.AppLanguage
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** No externally supplied commands. Only a foreground user or the guide-only tile can start it. */
internal object GuideBridge {
    private val ui by lazy { Handler(Looper.getMainLooper()) }

    private fun status(context: Context, service: DeepSeekAccessibilityService?): String = when {
        service == null && AccessibilityAutomationStore.serviceStatus(context) == "enabled_disconnected" -> "reconnecting"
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
        val quickNavigation = request.opt("quickNavigation") == true && mode == Mode.ASSIST && !study
        val requested = if (study) Vocabulary.APP else request.optString("launchPackage").takeIf { it.isNotBlank() }
        val lookup = if (command == "guideStart" && request.has("findLabel")) {
            if (study || quickNavigation || request.opt("findLabel") !is String) null
            else GuideArrival.forLabel(requested, request.getString("findLabel").trim())
        } else null
        if (command == "guideStart" && request.has("findLabel") && lookup == null) {
            return JSONObject().put("ok", false).put("status", "invalidLabel")
        }
        // Only return the user's existing choices to the foreground setup sheet. Do package
        // lookups on the calling dashboard worker rather than slowing down overlay drawing.
        val apps = if (command == "guideStatus" && !study && AppForeground.isForeground())
            launchTargets(context) else null
        return dispatch {
            val service = DeepSeekAccessibilityService.current()
            val normal = status(context, service)
            val launch = requested?.takeIf { it in AndroidGuideScreen.selected(context) &&
                AccessibilityAutomationStore.packageAllowed(context, it) }?.let { name ->
                context.packageManager.getLaunchIntentForPackage(name)?.takeIf { it.component?.packageName == name }
            }
            val state = when {
                requested == null || normal !in setOf("ready", "packages") -> normal
                requested !in AndroidGuideScreen.selected(context) -> "packages"
                launch == null -> "missing"
                else -> normal
            }
            val ok = when (command) {
                "guideStop" -> { service?.guide?.stop(); true }
                "guideStart" -> state == "ready" && service != null && AppForeground.isForeground() &&
                    (!study || mode == Mode.ASSIST) && start(service, mode, voice && !study, study, quickNavigation, lookup) &&
                    (requested == null || runCatching {
                        checkNotNull(launch)
                        check(requested in AndroidGuideScreen.selected(context) &&
                            AccessibilityAutomationStore.packageAllowed(context, requested))
                        context.startActivity(launch.setPackage(requested).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }.getOrElse { service.guide?.stop(); false })
                else -> command == "guideStatus"
            }
            JSONObject().put("ok", ok).put("status", state)
                .put("active", service?.guide != null).put("self", context.packageName)
                .put("allowed", AndroidGuideScreen.selected(context).size)
                .put("apps", apps?.takeIf { state == "ready" && AppForeground.isForeground() })
        }
    }

    private fun launchTargets(context: Context): JSONArray {
        val packages = AndroidGuideScreen.selected(context)
        if (packages.isEmpty()) return JSONArray()
        val manager = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val visible = runCatching { manager.queryIntentActivities(launcher, 0) }.getOrDefault(emptyList())
        return JSONArray(visible.asSequence()
            .filter { it.activityInfo?.packageName in packages }
            .distinctBy { it.activityInfo.packageName }
            .map { info ->
                val name = info.activityInfo.packageName
                val label = runCatching { info.loadLabel(manager).toString() }.getOrDefault(name)
                    .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
                    .trim().take(80).ifBlank { name }
                JSONObject().put("packageName", name).put("label", label)
            }.sortedBy { it.optString("label") }.take(100).toList())
    }

    fun toggleGuideOnly(context: Context): Boolean {
        val service = DeepSeekAccessibilityService.current() ?: return false
        service.guide?.let { it.stop(); return true }
        return status(context, service) == "ready" && start(service, Mode.GUIDE, false)
    }

    private fun start(service: DeepSeekAccessibilityService, mode: Mode, voice: Boolean, studyOnly: Boolean = false,
                      quickNavigation: Boolean = false, arrival: GuideArrival? = null): Boolean {
        if (service.guide != null || service.isLockedOrScreenOff()) return false
        val overlay = GuideOverlay(service, AndroidGuideScreen(service, studyOnly), mode, AppLanguage.current(service) == "en",
            voice, studyOnly = studyOnly, quickNavigation = quickNavigation, arrival = arrival,
            onClosed = { if (service.guide === it) service.guide = null })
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
