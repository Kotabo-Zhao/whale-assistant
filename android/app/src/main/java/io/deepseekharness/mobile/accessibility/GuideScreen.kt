@file:Suppress("DEPRECATION")

package io.deepseekharness.mobile.accessibility

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Proposal
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.runtime.audit.AuditEvent
import io.deepseekharness.mobile.runtime.audit.AuditResult
import io.deepseekharness.mobile.runtime.audit.PrivateAuditLog

/** A formerly visible child disappeared during a read. Never reuse the partial tree. */
internal class IncompleteGuideFrame(val transient: Boolean = false) : IllegalStateException()
internal class SensitiveGuideFrame : IllegalStateException()

/** Retry an interrupted read once. Never retry an action, a denial or an exhausted budget. */
internal inline fun <T> completeGuideRead(valid: () -> Boolean, read: () -> T): T =
    try { read() } catch (error: IncompleteGuideFrame) {
        if (!error.transient || !valid()) throw error
        read()
    }

internal interface GuideScreen {
    val changes: FreefallFrames? get() = null
    fun read(valid: () -> Boolean): Frame
    fun readWindow(expected: FreefallProtocol.Window, valid: () -> Boolean): Frame =
        read(valid).also { check(it.window == expected) }
    fun act(frame: Frame, result: Resolution, approved: Proposal?, mode: Mode, valid: () -> Boolean): Boolean
}

internal class AndroidGuideScreen(private val service: DeepSeekAccessibilityService, private val studyOnly: Boolean = false) : GuideScreen {
    companion object {
        /** An explicit allow-list is required here even when general automation is unrestricted. */
        fun selected(context: Context) = AccessibilityAutomationStore.allowedPackages(context)
            .filter { it != context.packageName && it != AccessibilityAutomationPolicy.SELF_PACKAGE }
            .filter(AccessibilityAutomationPolicy::validPackage).toSet()
    }

    override val changes get() = service.screenChanges
    private val audit = PrivateAuditLog(service)
    private fun permitted(name: String): Boolean = (!studyOnly || name == Vocabulary.APP) && name in selected(service) &&
        AccessibilityAutomationStore.packageAllowed(service, name) && !service.isLockedOrScreenOff() &&
        DeepSeekAccessibilityService.current() === service

    private fun <T> withRoot(block: (AccessibilityNodeInfo) -> T): T {
        check(!service.isLockedOrScreenOff())
        val windows = service.windows
        try {
            val top = windows.asSequence()
                .filter { Build.VERSION.SDK_INT < 30 || it.displayId == Display.DEFAULT_DISPLAY }
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .maxByOrNull { it.layer }
            check(top != null && (top.isFocused || top.isActive))
            val root = checkNotNull(GuideNodes.root(top))
            try {
                check(root.windowId == top.id && permitted(root.packageName?.toString().orEmpty()))
                // An input method, permission sheet or system UI can take the focus.
                // Never fall back to a different app underneath such a window.
                val active = checkNotNull(service.rootInActiveWindow)
                try { check(active.windowId == top.id && active.packageName?.toString() == root.packageName?.toString()) }
                finally { active.recycle() }
                return block(root)
            } finally { root.recycle() }
        } finally { windows.forEach { it.recycle() } }
    }

    private fun <T> guarded(observing: Boolean, version: Long, work: () -> T): T {
        var success = false
        return try {
            DeviceControlState.foregroundRoute(version) { work() }.also { success = it != false }
        } finally {
            audit.record(if (observing) AuditEvent.ACCESSIBILITY_READ else AuditEvent.ACCESSIBILITY_ACTION,
                if (success) AuditResult.SUCCEEDED else AuditResult.DENIED)
        }
    }

    override fun read(valid: () -> Boolean): Frame = capture(null, valid)

    override fun readWindow(expected: FreefallProtocol.Window, valid: () -> Boolean): Frame = capture(expected, valid)

    private fun capture(expected: FreefallProtocol.Window?, valid: () -> Boolean): Frame {
        val version = DeviceControlState.admissionVersion()
        return guarded(true, version) {
            var original: FreefallProtocol.Window? = null
            completeGuideRead(valid) {
                check(valid())
                withRoot { root ->
                    val current = FreefallProtocol.Window(root.packageName.toString(), root.windowId)
                    check(expected == null || current == expected)
                    if (original != null && original != current) throw IncompleteGuideFrame()
                    original = current
                    GuideNodes.snapshot(root, version, valid)
                }
            }
        }
    }

    override fun act(frame: Frame, result: Resolution, approved: Proposal?, mode: Mode, valid: () -> Boolean): Boolean =
        guarded(false, frame.admission) {
            if (mode != Mode.ASSIST || !valid()) return@guarded false
            withRoot { root ->
                val current = GuideNodes.snapshot(root, frame.admission, valid)
                // A final redraw may race the user's confirmation. Autonomous answer choices
                // and scrolls require the exact old frame, even if their label still exists.
                val checked = when (result) {
                    is Resolution.Review -> {
                        if (approved == null || approved.frame != frame || approved.target != result.target ||
                            current != frame && !approved.userReviewed) return@withRoot false
                        approved.refresh(current, mode, SystemClock.elapsedRealtime()) ?: return@withRoot false
                    }
                    is Resolution.Move -> if (approved != null || current != frame) return@withRoot false else null
                    else -> return@withRoot false
                }
                val liveAction = checked?.let { Resolution.Review(it.target) } ?: result
                service.guideAction {
                    GuideNodes.perform(root, current, liveAction, service.guideEcho) {
                        DeviceControlState.checkRoute(frame.admission)
                        val live = service.rootInActiveWindow
                        try {
                            permitted(frame.window.app) && live != null && live.windowId == frame.window.id &&
                                live.packageName?.toString() == frame.window.app &&
                                (checked == null || checked.valid(current, mode, SystemClock.elapsedRealtime())) && valid()
                        } finally { live?.recycle() }
                    }
                }
            }
        }
}
