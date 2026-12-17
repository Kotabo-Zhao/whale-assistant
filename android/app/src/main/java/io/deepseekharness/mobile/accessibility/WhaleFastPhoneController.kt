package io.deepseekharness.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Whale 高性能原生手机控制引擎 v2（零 PRoot、零外部桥接延迟）。
 *
 * 核心性能与能力升级：
 * 1. 语义剪枝控件树（[WhaleUiTreeCompactor]）：剔除 70%–85% 布局噪声，分配 `#ref` 短编号与中心坐标；
 * 2. 多策略目标定位：`#ref` O(1) 命中 → `viewId` → 可见文本/描述模糊匹配（自动上溯可点击父容器）→ 坐标；
 * 3. 手势自动回退：面对 Flutter / Jetpack Compose / WebView 无 viewId 或忽略 ACTION_CLICK 的控件，自动无缝切换 `dispatchGesture` 触控与滑动；
 * 4. 原子多步批量执行（`fastBatch`）：单次 LLM 轮次内完成最多 8 步连贯操作并回传最新精简控件树，大幅降低多步屏控延迟；
 * 5. 坚守全部系统级安全底线：锁屏/熄屏拦截、受保护系统包拦截、密码/验证码/支付/权限敏感窗口零妥协拦截。
 */
internal class WhaleFastPhoneController(private val service: DeepSeekAccessibilityService) {
    data class ScreenCaptureResult(
        val ok: Boolean,
        val jpeg: ByteArray? = null,
        val width: Int = 0,
        val height: Int = 0,
        val packageName: String = "",
        val error: String? = null,
    )

    fun captureScreenJpeg(annotateRefs: Boolean = true): ScreenCaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenCaptureResult(false, error = "无障碍截屏需要 Android 11（API 30）及以上系统")
        }
        val pair = requireSafeRoot()
        if (pair == null) {
            val err = safeGuardError()
            return ScreenCaptureResult(false, error = err.text)
        }
        val (_, pkg) = pair
        val metrics = service.resources.displayMetrics
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<ScreenCaptureResult?>(null)
        service.takeScreenshot(
            android.view.Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    try {
                        val hw = screenshot.hardwareBuffer
                        val cs = screenshot.colorSpace
                        val wrapped = android.graphics.Bitmap.wrapHardwareBuffer(hw, cs)
                        hw.close()
                        if (wrapped == null) {
                            resultRef.set(ScreenCaptureResult(false, error = "无法解码屏幕帧缓冲"))
                            return
                        }
                        val soft = wrapped.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        wrapped.recycle()
                        val maxSide = 1080f
                        val scale = minOf(1f, maxSide / maxOf(soft.width, soft.height).coerceAtLeast(1))
                        val scaled = if (scale < 0.99f) {
                            android.graphics.Bitmap.createScaledBitmap(
                                soft,
                                (soft.width * scale).toInt().coerceAtLeast(1),
                                (soft.height * scale).toInt().coerceAtLeast(1),
                                true,
                            ).also { soft.recycle() }
                        } else {
                            soft
                        }
                        val finalBmp = if (annotateRefs) {
                            val mutableBmp = scaled.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                            scaled.recycle()
                            runCatching {
                                val elements = lastSnapshot.get()?.takeIf { it.packageName == pkg }?.elements
                                    ?: WhaleUiTreeCompactor.compact(collectRawNodes(pair.first), metrics.widthPixels, metrics.heightPixels, 60)
                                drawSetOfMarkOverlay(mutableBmp, elements, metrics.widthPixels, metrics.heightPixels)
                            }
                            mutableBmp
                        } else {
                            scaled
                        }
                        val out = java.io.ByteArrayOutputStream()
                        finalBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, out)
                        finalBmp.recycle()
                        resultRef.set(
                            ScreenCaptureResult(
                                ok = true,
                                jpeg = out.toByteArray(),
                                width = metrics.widthPixels,
                                height = metrics.heightPixels,
                                packageName = pkg,
                            ),
                        )
                    } catch (t: Throwable) {
                        resultRef.set(ScreenCaptureResult(false, error = "截屏压缩失败：${t.message ?: t.javaClass.simpleName}"))
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    resultRef.set(ScreenCaptureResult(false, error = "系统无障碍截屏被拒绝（错误码 $errorCode），可能是受保护画面或截屏频率过快"))
                    latch.countDown()
                }
            },
        )
        val done = latch.await(5, TimeUnit.SECONDS)
        if (!done) return ScreenCaptureResult(false, error = "无障碍截屏超时")
        return resultRef.get() ?: ScreenCaptureResult(false, error = "未获取到截屏结果")
    }
    private data class CachedSnapshot(
        val packageName: String,
        val capturedAtMs: Long,
        val elements: List<WhaleUiTreeCompactor.CompactElement>,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastSnapshot = AtomicReference<CachedSnapshot?>(null)

    fun execute(command: String, param: String): DeviceCommandResult {
        return when (command) {
            "formRead", "formWrite", "formApprovedClick" -> FormSurface.access(service,command,JSONObject(param))
            "navigationRead", "navigationSelect" -> NavigationSurface.access(service,JSONObject(param).also {
                require(it.has("ref") == (command == "navigationSelect"))
            })
            "fastTree" -> captureFastTree()
            "fastAct" -> executeSingleAction(runCatching { JSONObject(param.ifBlank { "{}" }) }.getOrElse { JSONObject() })
            "fastBatch" -> executeBatch(param)
            else -> DeviceCommandResult(false, 1, "不支持的快速屏控命令：$command", false, "FAST_CONTROL_INVALID")
        }
    }

    private fun findTargetAppRoot(): AccessibilityNodeInfo? {
        val ownPkg = service.packageName
        for (attempt in 0 until 3) {
            val active = service.rootInActiveWindow
            val activePkg = active?.packageName?.toString().orEmpty()
            if (active != null && activePkg.isNotEmpty() && activePkg != ownPkg && AccessibilityAutomationPolicy.validPackage(activePkg)) {
                return active
            }
            val windows = runCatching { service.windows }.getOrNull().orEmpty()
            val candidate = windows
                .asSequence()
                .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedWith(compareByDescending<android.view.accessibility.AccessibilityWindowInfo> { it.isActive }.thenByDescending { it.layer })
                .mapNotNull { runCatching { it.root }.getOrNull() }
                .firstOrNull { node ->
                    val pkg = node.packageName?.toString().orEmpty()
                    pkg.isNotEmpty() && pkg != ownPkg
                }
            if (candidate != null) return candidate
            if (active != null && activePkg != ownPkg) return active
            if (attempt < 2) SystemClock.sleep(160L)
        }
        return service.rootInActiveWindow?.takeIf { it.packageName?.toString() != ownPkg }
    }

    private fun requireSafeRoot(extendedRead: Boolean = false): Pair<AccessibilityNodeInfo, String>? {
        if (service.isLockedOrScreenOff()) return null
        val root = findTargetAppRoot() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (!AccessibilityAutomationPolicy.validPackage(pkg)) return null
        if (service.containsSensitiveWindow(root,extendedRead)) return null
        return root to pkg
    }

    private fun safeGuardError(): DeviceCommandResult {
        if (service.isLockedOrScreenOff()) {
            return DeviceCommandResult(false, 1, "设备已锁定或屏幕未交互", false, "ACCESSIBILITY_DEVICE_LOCKED")
        }
        val root = findTargetAppRoot()
            ?: return DeviceCommandResult(false, 1, "当前没有可读取的应用窗口", false, "ACCESSIBILITY_WINDOW_UNAVAILABLE")
        val pkg = root.packageName?.toString().orEmpty()
        if (!AccessibilityAutomationPolicy.validPackage(pkg)) {
            return DeviceCommandResult(false, 1, "受保护的系统应用或无效包名，已拒绝自动化：$pkg", false, "ACCESSIBILITY_PACKAGE_DENIED")
        }
        if (service.containsSensitiveWindow(root)) {
            return DeviceCommandResult(false, 1, "检测到密码、验证码、支付或权限敏感窗口，已拒绝自动化", false, "ACCESSIBILITY_SENSITIVE_WINDOW")
        }
        return DeviceCommandResult(false, 1, "窗口不可用", false, "ACCESSIBILITY_WINDOW_UNAVAILABLE")
    }

    private fun captureFastTree(): DeviceCommandResult {
        val t0 = SystemClock.elapsedRealtime()
        val pair = requireSafeRoot(extendedRead = true) ?: return safeGuardError()
        val (root, pkg) = pair
        val metrics = service.resources.displayMetrics
        val rawNodes = collectRawNodes(root)
        val compact = WhaleUiTreeCompactor.compact(rawNodes, metrics.widthPixels, metrics.heightPixels, MAX_COMPACT_ELEMENTS)
        lastSnapshot.set(CachedSnapshot(pkg, System.currentTimeMillis(), compact))

        val payload = JSONObject()
            .put("packageName", pkg)
            .put("width", metrics.widthPixels)
            .put("height", metrics.heightPixels)
            .put("rawCount", rawNodes.size)
            .put("count", compact.size)
            .put("elapsedMs", (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L))
            .put("elements", WhaleUiTreeCompactor.toJsonArray(compact))
        return DeviceCommandResult(true, 0, payload.toString(), compact.size >= MAX_COMPACT_ELEMENTS, null)
    }

    private fun executeBatch(param: String): DeviceCommandResult {
        val rootJson = runCatching { JSONObject(param.ifBlank { "{}" }) }.getOrNull()
        val stepsArr = rootJson?.optJSONArray("steps")
            ?: runCatching { JSONArray(param) }.getOrNull()
            ?: return DeviceCommandResult(false, 1, "请提供 steps 步骤数组", false, "FAST_BATCH_INVALID")
        val count = stepsArr.length().coerceAtMost(MAX_BATCH_STEPS)
        if (count == 0) return DeviceCommandResult(false, 1, "步骤数组不能为空", false, "FAST_BATCH_EMPTY")

        val results = JSONArray()
        var allOk = true
        var driftReason = ""
        for (i in 0 until count) {
            val step = stepsArr.optJSONObject(i) ?: continue
            val stepAction = step.optString("action", "").trim().lowercase()
            val (beforePkg, beforeFp) = currentTreeFingerprint()
            var res = executeSingleAction(step)
            // 若未找到目标控件，先尝试本地静默清理开屏广告/推广弹窗并重试一次（零额外模型调用）
            if (!res.ok && res.errorCode == "ACCESSIBILITY_NODE_NOT_FOUND") {
                val dismissed = performDismissPopup()
                if (dismissed.ok) {
                    SystemClock.sleep(260L)
                    res = executeSingleAction(step)
                }
            }
            results.put(
                JSONObject()
                    .put("step", i + 1)
                    .put("action", stepAction)
                    .put("ok", res.ok)
                    .put("detail", res.text.take(180)),
            )
            if (!res.ok) {
                allOk = false
                break
            }
            if (i < count - 1) {
                val settleMs = step.optLong("waitMs", DEFAULT_STEP_SETTLE_MS).coerceIn(120L, 1200L)
                SystemClock.sleep(settleMs)
                val (afterPkg, afterFp) = currentTreeFingerprint()
                val drift = WhalePhoneControlEnhancer.detectBatchDrift(
                    action = stepAction,
                    beforePkg = beforePkg,
                    afterPkg = afterPkg,
                    beforeFingerprint = beforeFp,
                    afterFingerprint = afterFp,
                    expectedCrossApp = step.optBoolean("allowAppSwitch", false),
                )
                if (drift.drifted) {
                    driftReason = drift.reason
                    allOk = false
                    break
                }
                if (stepAction != "wait" && hasUpcomingRefStep(stepsArr, i + 1, count)) {
                    refreshSnapshot()
                }
            }
        }
        SystemClock.sleep(100L)
        val afterTree = captureFastTree()
        val out = JSONObject()
            .put("ok", allOk)
            .put("executed", results.length())
            .put("results", results)
            .apply { if (driftReason.isNotEmpty()) put("driftDetected", true).put("driftReason", driftReason) }
        if (afterTree.ok) {
            out.put("screen", runCatching { JSONObject(afterTree.text) }.getOrElse { afterTree.text })
        }
        return DeviceCommandResult(allOk, if (allOk) 0 else 1, out.toString(), false, if (allOk) null else "FAST_BATCH_PARTIAL")
    }

    private fun hasUpcomingRefStep(stepsArr: JSONArray, startIdx: Int, count: Int): Boolean {
        for (j in startIdx until count) {
            val nextStep = stepsArr.optJSONObject(j) ?: continue
            if (nextStep.optInt("ref", -1) > 0) return true
        }
        return false
    }

    private fun refreshSnapshot() {
        val pair = requireSafeRoot() ?: return
        val (root, pkg) = pair
        val metrics = service.resources.displayMetrics
        val compact = WhaleUiTreeCompactor.compact(collectRawNodes(root), metrics.widthPixels, metrics.heightPixels, MAX_COMPACT_ELEMENTS)
        lastSnapshot.set(CachedSnapshot(pkg, System.currentTimeMillis(), compact))
    }

    /** Strict clock-tab navigation: no fuzzy matches, coordinates, gestures or fallback clicks. */
    private fun clockTab(root: AccessibilityNodeInfo, pkg: String, args: JSONObject, click: Boolean): DeviceCommandResult {
        fun denied() = DeviceCommandResult(false, 1, "时钟目标不可用", false, "CLOCK_TARGET_UNAVAILABLE")
        if (pkg != "com.android.deskclock" || !AccessibilityAutomationStore.packageAllowed(service, pkg) ||
            service.rootInActiveWindow?.windowId != root.windowId) return denied()
        val tab = args.optString("tab")
        val labels = when (tab) {
            "timer" -> setOf("定时器", "计时器", "Timer")
            "stopwatch" -> setOf("秒表", "Stopwatch")
            else -> return denied()
        }
        val hits = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || ++visited > 500) return
            if (node.isVisibleToUser && node.isEnabled && !node.isPassword &&
                node.packageName?.toString() == pkg && node.className?.toString() == "android.widget.LinearLayout" &&
                node.contentDescription?.toString() in labels && (node.isClickable || node.isSelected)) hits.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        val node = hits.singleOrNull() ?: return denied()
        if (visited > 500 || !node.refresh() || !node.isVisibleToUser || node.contentDescription?.toString() !in labels) return denied()
        val selected = node.isSelected
        if (click && !selected) {
            if (!node.isClickable || service.rootInActiveWindow?.windowId != node.windowId ||
                !node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return denied()
        }
        val result = JSONObject().put("packageName", pkg).put("tab", tab).put("selected", selected)
        return DeviceCommandResult(true, 0, result.toString(), false, null)
    }

    private fun executeSingleAction(args: JSONObject): DeviceCommandResult {
        val action = args.str("action", "").trim().lowercase()
        if (action == "wait") {
            val ms = args.optLong("ms", 300L).coerceIn(50L, 2000L)
            SystemClock.sleep(ms)
            return DeviceCommandResult(true, 0, "已等待 ${ms}ms", false, null)
        }
        val expected = args.optString("expectedPackage")
        val boundScroll = expected.isNotBlank() && action == "scroll_forward"
        val pair = requireSafeRoot(extendedRead = boundScroll) ?: return safeGuardError()
        val (root, pkg) = pair
        if (expected.isNotBlank() && (expected != pkg || service.rootInActiveWindow?.windowId != root.windowId))
            return safeGuardError()

        return when (action) {
            "clock_check", "clock_select" -> clockTab(root, pkg, args, action == "clock_select")
            "back" -> {
                val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                DeviceCommandResult(ok, if (ok) 0 else 1, if (ok) "已执行返回" else "返回失败", false, if (ok) null else "GLOBAL_BACK_FAILED")
            }
            "home" -> {
                val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                DeviceCommandResult(ok, if (ok) 0 else 1, if (ok) "已回到桌面" else "返回桌面失败", false, if (ok) null else "GLOBAL_HOME_FAILED")
            }
            "recents" -> {
                val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                DeviceCommandResult(ok, if (ok) 0 else 1, if (ok) "已打开最近任务" else "打开最近任务失败", false, if (ok) null else "GLOBAL_RECENTS_FAILED")
            }
            "swipe", "scroll", "scroll_forward", "scroll_backward" -> performSwipe(args, if (action == "scroll") "swipe" else action)
            "click", "long_click" -> performTapOrClick(root, pkg, args, longClick = action == "long_click")
            "input", "settext" -> performInput(root, pkg, args)
            "dismiss_popup", "close_ad" -> performDismissPopup()
            else -> DeviceCommandResult(false, 1, "不支持的操作类型：$action", false, "FAST_ACTION_UNSUPPORTED")
        }
    }

    private fun performTapOrClick(
        root: AccessibilityNodeInfo,
        pkg: String,
        args: JSONObject,
        longClick: Boolean,
    ): DeviceCommandResult {
        val ref = args.optInt("ref", -1)
        val viewId = args.str("viewId", "").trim()
        val text = args.str("text", "").trim()
        val hasCoords = args.has("x") && args.has("y")

        // Strategy 1: O(1) lookup from latest compact snapshot by #ref
        if (ref > 0) {
            val snap = lastSnapshot.get()
            val hit = snap?.takeIf { it.packageName == pkg }?.elements?.firstOrNull { it.ref == ref }
            if (hit != null) {
                val liveNode = if (hit.viewId.isNotEmpty()) findNodeByViewId(root, hit.viewId, hit.cx, hit.cy, hit.label) else null
                if (liveNode != null && !liveNode.isPassword && !AccessibilityAutomationPolicy.containsSensitiveText(liveNode.viewIdResourceName)) {
                    val clickable = findClickableAncestor(liveNode)
                    val act = if (longClick) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                    if (clickable != null) {
                        val beforeFp = currentTreeFingerprint().second
                        if (clickable.performAction(act)) {
                            SystemClock.sleep(200L)
                            val afterFp = currentTreeFingerprint().second
                            if (beforeFp.isNotEmpty() && beforeFp == afterFp) {
                                val gestured = dispatchTapGesture(hit.cx.toFloat(), hit.cy.toFloat(), if (longClick) 600L else 55L)
                                if (gestured) {
                                    return DeviceCommandResult(true, 0, "已通过 #${ref} 点击并手势校验补点「${hit.label.ifBlank { hit.viewId }}」", false, null)
                                }
                            }
                            return DeviceCommandResult(true, 0, "已通过 #${ref} 点击「${hit.label.ifBlank { hit.viewId }}」", false, null)
                        }
                    }
                }
                val ok = dispatchTapGesture(hit.cx.toFloat(), hit.cy.toFloat(), if (longClick) 600L else 55L)
                return DeviceCommandResult(
                    ok,
                    if (ok) 0 else 1,
                    if (ok) "已通过手势点击 #${ref} (${hit.cx},${hit.cy})" else "手势点击失败",
                    false,
                    if (ok) null else "GESTURE_TAP_FAILED",
                )
            }
        }

        // Strategy 2: Match by viewId or visible text/contentDescription in live tree
        val matched = when {
            viewId.isNotEmpty() -> findNodeByViewId(root, viewId)
            text.isNotEmpty() -> findNodeByText(root, text)
            else -> null
        }
        if (matched != null) {
            if (matched.isPassword || AccessibilityAutomationPolicy.containsSensitiveText(matched.viewIdResourceName)) {
                return DeviceCommandResult(false, 1, "目标控件属于敏感区域，已拒绝操作", false, "ACCESSIBILITY_SENSITIVE_WINDOW")
            }
            val clickable = findClickableAncestor(matched)
            val act = if (longClick) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            if (clickable != null && clickable.performAction(act)) {
                return DeviceCommandResult(true, 0, "已点击「${text.ifBlank { viewId }}」", false, null)
            }
            val rect = Rect().also(matched::getBoundsInScreen)
            if (rect.width() > 0 && rect.height() > 0) {
                val ok = dispatchTapGesture(rect.exactCenterX(), rect.exactCenterY(), if (longClick) 600L else 55L)
                return DeviceCommandResult(
                    ok,
                    if (ok) 0 else 1,
                    if (ok) "已通过手势点击「${text.ifBlank { viewId }}」" else "手势点击失败",
                    false,
                    if (ok) null else "GESTURE_TAP_FAILED",
                )
            }
        }

        // Strategy 3: Explicit (x, y) coordinates gesture tap
        if (hasCoords) {
            val x = args.optDouble("x", -1.0).toFloat()
            val y = args.optDouble("y", -1.0).toFloat()
            if (x >= 0f && y >= 0f) {
                val ok = dispatchTapGesture(x, y, if (longClick) 600L else 55L)
                return DeviceCommandResult(
                    ok,
                    if (ok) 0 else 1,
                    if (ok) "已点击坐标 (${x.toInt()},${y.toInt()})" else "坐标手势点击失败",
                    false,
                    if (ok) null else "GESTURE_TAP_FAILED",
                )
            }
        }

        return DeviceCommandResult(false, 1, "未找到匹配目标控件（请先刷新屏幕控件树或检查 #ref/text）", false, "ACCESSIBILITY_NODE_NOT_FOUND")
    }

    private fun currentTreeFingerprint(): Pair<String, String> {
        val pair = requireSafeRoot() ?: return "" to ""
        val (root, pkg) = pair
        val metrics = service.resources.displayMetrics
        val compact = WhaleUiTreeCompactor.compact(collectRawNodes(root), metrics.widthPixels, metrics.heightPixels, 48)
        return pkg to WhalePhoneControlEnhancer.computeFingerprint(pkg, compact)
    }

    private fun performDismissPopup(): DeviceCommandResult {
        val pair = requireSafeRoot() ?: return safeGuardError()
        val (root, pkg) = pair
        val metrics = service.resources.displayMetrics
        val compact = WhaleUiTreeCompactor.compact(collectRawNodes(root), metrics.widthPixels, metrics.heightPixels, MAX_COMPACT_ELEMENTS)
        val popupTarget = WhalePhoneControlEnhancer.findDismissiblePopupTarget(compact)
            ?: return DeviceCommandResult(false, 1, "当前页面未检测到可安全关闭的开屏广告或推广弹窗", false, "POPUP_NOT_FOUND")
        val ok = dispatchTapGesture(popupTarget.cx.toFloat(), popupTarget.cy.toFloat(), 55L)
        return DeviceCommandResult(
            ok,
            if (ok) 0 else 1,
            if (ok) "已自动关闭弹窗「${popupTarget.label}」($pkg)" else "尝试关闭弹窗失败",
            false,
            if (ok) null else "POPUP_DISMISS_FAILED",
        )
    }

    private fun performInput(root: AccessibilityNodeInfo, pkg: String, args: JSONObject): DeviceCommandResult {
        val inputText = args.str("text", "")
        if (inputText.isEmpty() || inputText.length > 512) {
            return DeviceCommandResult(false, 1, "输入文本为空或超过 512 字符", false, "ACCESSIBILITY_ACTION_INVALID")
        }
        if (AccessibilityAutomationPolicy.containsSensitiveText(inputText)) {
            return DeviceCommandResult(false, 1, "输入内容触发敏感信息保护，已拒绝", false, "ACCESSIBILITY_SENSITIVE_WINDOW")
        }

        val ref = args.optInt("ref", -1)
        val viewId = args.str("viewId", "").trim()
        var target: AccessibilityNodeInfo? = when {
            viewId.isNotEmpty() -> findNodeByViewId(root, viewId)
            ref > 0 -> {
                val hit = lastSnapshot.get()?.takeIf { it.packageName == pkg }?.elements?.firstOrNull { it.ref == ref }
                if (hit != null && hit.viewId.isNotEmpty()) findNodeByViewId(root, hit.viewId, hit.cx, hit.cy, hit.label)
                else {
                    if (hit != null) {
                        dispatchTapGesture(hit.cx.toFloat(), hit.cy.toFloat(), 50L)
                        SystemClock.sleep(100L)
                    }
                    service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                }
            }
            else -> root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        }

        if (target == null) {
            return DeviceCommandResult(false, 1, "未找到可用的输入框控件", false, "ACCESSIBILITY_NODE_NOT_FOUND")
        }
        if (target.isPassword || AccessibilityAutomationPolicy.containsSensitiveText(target.viewIdResourceName)) {
            return DeviceCommandResult(false, 1, "密码输入框禁止自动填充", false, "ACCESSIBILITY_SENSITIVE_WINDOW")
        }
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, inputText)
        }
        var ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
        if (!ok) {
            // Fallback for WebView / custom inputs (e.g. Baicizhan spelling box): clipboard + ACTION_PASTE
            ok = runCatching {
                val cm = service.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("whale_input", inputText))
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                SystemClock.sleep(80L)
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }.getOrDefault(false)
        }
        return DeviceCommandResult(
            ok,
            if (ok) 0 else 1,
            if (ok) "已输入文本（${inputText.length} 字）" else "输入框拒绝写入文本（可能是自绘/网页输入框，已尝试剪贴板粘贴）",
            false,
            if (ok) null else "ACCESSIBILITY_ACTION_REJECTED",
        )
    }

    private fun performSwipe(args: JSONObject, action: String): DeviceCommandResult {
        val metrics = service.resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(320f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(480f)
        val dir = args.str("direction", "").trim().lowercase().ifEmpty {
            if (action == "scroll_backward") "down" else "up"
        }
        val (x1, y1, x2, y2) = when (dir) {
            "down" -> listOf(w * 0.5f, h * 0.30f, w * 0.5f, h * 0.78f)
            "left" -> listOf(w * 0.82f, h * 0.5f, w * 0.18f, h * 0.5f)
            "right" -> listOf(w * 0.18f, h * 0.5f, w * 0.82f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.76f, w * 0.5f, h * 0.26f)
        }
        val duration = args.optLong("durationMs", 220L).coerceIn(100L, 800L)
        val ok = dispatchSwipeGesture(x1, y1, x2, y2, duration)
        return DeviceCommandResult(
            ok,
            if (ok) 0 else 1,
            if (ok) "已向 $dir 滑动屏幕" else "滑动手势被系统拒绝",
            false,
            if (ok) null else "GESTURE_SWIPE_FAILED",
        )
    }

    private fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureSync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchSwipeGesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureSync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchGestureSync(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed.set(true)
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }
        val dispatched = runCatching { service.dispatchGesture(gesture, callback, mainHandler) }.getOrDefault(false)
        if (!dispatched) return false
        return runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) && completed.get() }.getOrDefault(false)
    }

    private fun collectRawNodes(root: AccessibilityNodeInfo): List<WhaleUiTreeCompactor.RawNode> {
        val out = ArrayList<WhaleUiTreeCompactor.RawNode>(128)
        fun walk(node: AccessibilityNodeInfo?, parentIdx: Int, depth: Int) {
            if (node == null || depth > MAX_WALK_DEPTH || out.size >= MAX_RAW_NODES) return
            val myIdx = out.size
            val rect = Rect().also(node::getBoundsInScreen)
            val editable = node.isEditable
            out.add(
                WhaleUiTreeCompactor.RawNode(
                    index = myIdx,
                    parentIndex = parentIdx,
                    className = node.className?.toString()?.substringAfterLast('.').orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    text = if (editable) "" else service.safeText(node.text),
                    contentDesc = if (editable) "" else service.safeText(node.contentDescription),
                    hint = if (editable) "" else service.safeText(node.hintText),
                    clickable = node.isClickable,
                    editable = editable,
                    scrollable = node.isScrollable,
                    visible = node.isVisibleToUser,
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                ),
            )
            for (i in 0 until node.childCount) {
                if (out.size >= MAX_RAW_NODES) break
                walk(node.getChild(i), myIdx, depth + 1)
            }
        }
        walk(root, -1, 0)
        return out
    }

    private fun findNodeByViewId(
        root: AccessibilityNodeInfo,
        targetId: String,
        targetCx: Int? = null,
        targetCy: Int? = null,
        labelHint: String = "",
    ): AccessibilityNodeInfo? {
        val direct = runCatching { root.findAccessibilityNodeInfosByViewId(targetId) }
            .getOrNull()
            .orEmpty()
            .filter { it.isVisibleToUser }
        val candidates = if (direct.isNotEmpty()) {
            direct
        } else {
            // Support short suffix id (e.g. "btn_search" matching "com.demo:id/btn_search")
            val suffix = "/$targetId"
            val matches = ArrayList<AccessibilityNodeInfo>()
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > MAX_WALK_DEPTH || matches.size >= 32) return
                val id = node.viewIdResourceName.orEmpty()
                if (node.isVisibleToUser && (id == targetId || id.endsWith(suffix))) {
                    matches.add(node)
                }
                for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
            }
            walk(root, 0)
            matches
        }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        val hint = labelHint.trim()
        fun nodeLabel(n: AccessibilityNodeInfo): String {
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            return if (t.isNotEmpty()) t else d
        }
        if (targetCx != null && targetCy != null) {
            return candidates.minByOrNull { node ->
                val rect = Rect().also(node::getBoundsInScreen)
                val dx = (rect.centerX() - targetCx).toLong()
                val dy = (rect.centerY() - targetCy).toLong()
                val distSq = dx * dx + dy * dy
                val labelPenalty = if (hint.isNotEmpty()) {
                    val lbl = nodeLabel(node)
                    when {
                        lbl.equals(hint, ignoreCase = true) -> 0L
                        lbl.isNotEmpty() && (lbl.contains(hint, ignoreCase = true) || hint.contains(lbl, ignoreCase = true)) -> 2500L
                        else -> 40_000L
                    }
                } else 0L
                distSq + labelPenalty
            }
        }
        if (hint.isNotEmpty()) {
            candidates.firstOrNull { nodeLabel(it).equals(hint, ignoreCase = true) }?.let { return it }
            candidates.firstOrNull { nodeLabel(it).contains(hint, ignoreCase = true) }?.let { return it }
        }
        return candidates.first()
    }

    private fun findNodeByText(root: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val needle = query.trim()
        var exact: AccessibilityNodeInfo? = null
        var fuzzy: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || exact != null || depth > MAX_WALK_DEPTH) return
            if (node.isVisibleToUser && !node.isPassword) {
                val t = node.text?.toString()?.trim().orEmpty()
                val d = node.contentDescription?.toString()?.trim().orEmpty()
                if (t.equals(needle, ignoreCase = true) || d.equals(needle, ignoreCase = true)) {
                    exact = node
                    return
                }
                if (fuzzy == null && (t.contains(needle, ignoreCase = true) || d.contains(needle, ignoreCase = true))) {
                    fuzzy = node
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return exact ?: fuzzy
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || found != null || depth > MAX_WALK_DEPTH) return
            if (node.isVisibleToUser && node.isEditable && !node.isPassword) {
                found = node
                return
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return found
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops <= 4) {
            if (cur.isClickable) return cur
            cur = cur.parent
            hops += 1
        }
        return null
    }

    /** Set-of-Mark (SoM)：在截屏上叠加可交互控件的 #ref 红框与高对比编号，大幅降低视觉坐标漂移。 */
    private fun drawSetOfMarkOverlay(
        bitmap: android.graphics.Bitmap,
        elements: List<WhaleUiTreeCompactor.CompactElement>,
        screenW: Int,
        screenH: Int,
    ) {
        if (elements.isEmpty() || screenW <= 0 || screenH <= 0) return
        val sx = bitmap.width.toFloat() / screenW.toFloat()
        val sy = bitmap.height.toFloat() / screenH.toFloat()
        val canvas = android.graphics.Canvas(bitmap)
        // 叠加极淡 10×10 归一化坐标网格（0–1000），显著提升视觉模型点击定位精度
        val gridPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1f
            color = android.graphics.Color.argb(42, 255, 255, 255)
        }
        val tickPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 16f
            color = android.graphics.Color.argb(130, 255, 230, 120)
        }
        for (step in 1..9) {
            val gx = bitmap.width * step / 10f
            val gy = bitmap.height * step / 10f
            canvas.drawLine(gx, 0f, gx, bitmap.height.toFloat(), gridPaint)
            canvas.drawLine(0f, gy, bitmap.width.toFloat(), gy, gridPaint)
            if (step == 2 || step == 5 || step == 8) {
                canvas.drawText("${step * 100}", gx + 2f, 18f, tickPaint)
                canvas.drawText("${step * 100}", 4f, gy - 3f, tickPaint)
            }
        }
        val boxPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 2.5f
            color = android.graphics.Color.argb(210, 239, 68, 68)
        }
        val tagBg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = android.graphics.Color.argb(230, 220, 38, 38)
        }
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 20f
            isFakeBoldText = true
        }
        for (el in elements.take(45)) {
            if (!el.clickable && !el.editable) continue
            val l = (el.left * sx).coerceIn(0f, bitmap.width - 1f)
            val t = (el.top * sy).coerceIn(0f, bitmap.height - 1f)
            val r = (el.right * sx).coerceIn(l + 4f, bitmap.width.toFloat())
            val b = (el.bottom * sy).coerceIn(t + 4f, bitmap.height.toFloat())
            canvas.drawRect(l, t, r, b, boxPaint)
            val tag = "#${el.ref}"
            val tw = textPaint.measureText(tag)
            val bgR = (l + tw + 10f).coerceAtMost(bitmap.width.toFloat())
            val bgB = (t + 24f).coerceAtMost(bitmap.height.toFloat())
            canvas.drawRect(l, t, bgR, bgB, tagBg)
            canvas.drawText(tag, l + 4f, (t + 18f).coerceAtMost(bitmap.height - 2f), textPaint)
        }
    }

    private fun JSONObject.str(key: String, fallback: String = ""): String =
        if (!has(key) || isNull(key)) fallback else optString(key, fallback)

    companion object {
        private const val MAX_WALK_DEPTH = 24
        private const val MAX_RAW_NODES = 320
        private const val MAX_COMPACT_ELEMENTS = 80
        private const val MAX_BATCH_STEPS = 8
        private const val DEFAULT_STEP_SETTLE_MS = 120L
    }
}
