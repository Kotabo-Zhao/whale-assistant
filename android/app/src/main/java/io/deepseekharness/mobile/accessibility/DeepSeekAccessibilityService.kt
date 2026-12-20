package io.deepseekharness.mobile.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.deepseekharness.mobile.AppThemePreference
import io.deepseekharness.mobile.R
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import io.deepseekharness.mobile.virtualscreen.VirtualScreenTextPolicy
import io.deepseekharness.mobile.runtime.audit.AuditEvent
import io.deepseekharness.mobile.runtime.audit.AuditResult
import io.deepseekharness.mobile.runtime.audit.PrivateAuditLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 需要用户在系统设置中手动开启的无障碍服务。
 *
 * 服务只保存当前窗口的短时引用，不监听或上传事件流；动作必须来自白名单应用、
 * 稳定的完整 viewId，并且由原生策略再次检查锁屏、敏感窗口与频率限制。
 */
class DeepSeekAccessibilityService : AccessibilityService() {
    private var lastActionAt = 0L
    /** 只记录任务台账动作的成功时间，避免把无关动作误当成任务现场的稳定期。 */
    @Volatile private var automationTaskActionAt = 0L
    @Volatile private var automationTaskReceipt: AutomationTaskActionReceipt? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingConfirmation = AtomicReference<PendingConfirmation?>(null)

    /**
     * 任务台账（`automationTask` 命令）。单槽位、只记状态、**不执行动作**——见 [AutomationTaskLedger]。
     */
    private val automationTaskLedger = AutomationTaskLedger()
    private val automationRuleGesture = AutomationRuleGestureTracker()
    private val fastController by lazy { WhaleFastPhoneController(this) }

    internal fun captureScreenJpeg(annotateRefs: Boolean = false): WhaleFastPhoneController.ScreenCaptureResult = fastController.captureScreenJpeg(annotateRefs)

    /** Shares the cooldown, outstanding approvals and recovery boundary with ordinary actions. */
    @Synchronized internal fun guideAction(dispatch: () -> Boolean): Boolean {
        if (isLockedOrScreenOff() || pendingConfirmation.get() != null ||
            SystemClock.elapsedRealtime() - lastActionAt < ACTION_INTERVAL_MS ||
            AutomationTaskInterruptionStore.orphaned(AutomationTaskInterruptionStore(this).pending(), automationTaskLedger.snapshot())) return false
        val accepted = dispatch()
        if (accepted) lastActionAt = SystemClock.elapsedRealtime()
        return accepted
    }

    internal fun fastControl(command: String, param: String): DeviceCommandResult {
        val observed = command == "fastTree" || command == "navigationRead" || command == "formRead"
        val result = io.deepseekharness.mobile.DeviceControlState.execute(
            this,
            observed,
            if (observed) "极速读取界面" else "极速操控",
        ) {
            fastController.execute(command, param)
        }
        val event = if (observed) AuditEvent.ACCESSIBILITY_READ else AuditEvent.ACCESSIBILITY_ACTION
        val auditResult = if (result.ok) AuditResult.SUCCEEDED else AuditResult.DENIED
        PrivateAuditLog(this).record(event, auditResult, result.errorCode)
        return result
    }

    /**
     * 事件驱动自动化的闸门状态（四层节流 + 配额 + 节点指纹 + 连续失败计数）。
     *
     * 只在主线程访问：所有读写都发生在 [onAccessibilityEvent] 与它派生的排期回调里（两者都跑在主线程），
     * 因此这里不需要额外加锁，也不该加——加锁会让「事件量大时按节流丢弃、不排队堆积」变成阻塞等待。
     */
    private val automationGate = AutomationGateState()

    /**
     * 已排期的「稍后重新判定」令牌（`wait` 动作或规则的 `matchDelayMs`）。
     *
     * 同时只允许一个在飞：每个新令牌都会替换掉旧的，旧令牌醒来后按身份比对自行放弃（见 [reevaluateAutomation]），
     * 所以密集事件不会堆积出一串待执行的排期任务。
     */
    private val automationReevalToken = AtomicReference<AutomationReevalToken?>(null)

    @Volatile internal var guide: GuideOverlay? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        guide?.stop()
        super.onConfigurationChanged(newConfig)
    }

    override fun onServiceConnected() {
        guide?.stop()
        super.onServiceConnected()
        serviceRef.set(this)
        // 新连接 = 新的事件时间基准。上一次连接的动作时间戳/配额/指纹留着会让刚连上的服务被"冷却中"挡住。
        automationGate.reset()
        automationWindows.reset()
        automationReevalToken.set(null)
        automationTaskActionAt = 0L
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            // 第 1 层节流：与闸门里的 EVENT_THROTTLE_MS 同源（配置里的 notificationTimeout 也写成 100）。
            notificationTimeout = AutomationRuleGate.EVENT_THROTTLE_MS
        }
        io.deepseekharness.mobile.companion.EntrustWork.signal(applicationContext)
    }

    /**
     * 事件入口。**只做一件事**：按第 1 层节流决定这次事件要不要评估，然后同步评估一次。
     *
     * 被节流的事件直接丢弃（不排队、不补做），异常一律吞掉（自动化评估不能让无障碍服务崩掉）。
     * 事件驱动的自动化与既有行为互不影响：既有链路是「外部请求 + 原生确认浮层」，准入/白名单/审计仍在
     * [executeChecked] 与 [performConfirmedAction] 里；自动化这条路自己实现后端
     * （[AndroidAutomationNodeBackend]），因为它执行的是规则，不是外部请求。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.packageName?.toString() != packageName && (
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            screenChanges.notifyChange(event.windowId, event.eventTime)
        }
        if (event != null && io.deepseekharness.mobile.companion.WhaleMacroEngine.isRecording()) {
            runCatching { io.deepseekharness.mobile.companion.WhaleMacroEngine.onAccessibilityClick(applicationContext, event) }
        }
        if (event == null) return
        guide?.let { overlay ->
            runCatching {
                if (isLockedOrScreenOff()) overlay.stop() else overlay.event(event)
            }.onFailure { overlay.stop() }
        }
        try {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                io.deepseekharness.mobile.companion.EntrustWork.windowChanged(applicationContext)
            val nowMs = SystemClock.elapsedRealtime()
            observeAutomationTaskEvent(event, nowMs)
            handleAutomationEvent(event, nowMs)
            io.deepseekharness.mobile.companion.WhaleAutoMemoryObserver.onAccessibilityEvent(this, event)
        } catch (_: Throwable) {
            // 任何异常都当作"这次不动作"。
        }
    }

    internal val screenChanges = FreefallFrames(SystemClock::uptimeMillis)
    internal val guideEcho = FreefallEcho(SystemClock::uptimeMillis)

    /** A signal only starts verification. Neither receiving it nor timing out proves arrival. */
    internal fun awaitWindowSettled(dispatchedAt: Long, cancelled: () -> Boolean) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        val age = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - dispatchedAt).coerceAtLeast(0)
        screenChanges.awaitQuiet(SystemClock.uptimeMillis() - age, { !cancelled() && !isLockedOrScreenOff() })
    }

    override fun onInterrupt() {
        guide?.stop()
        cancelPendingConfirmation()
    }

    override fun onDestroy() {
        guide?.stop()
        cancelPendingConfirmation()
        // 与 [AutomationReevalToken] 的身份比对配对：置空之后，已排期的重新判定会发现"令牌不是自己"而放弃。
        automationReevalToken.set(null)
        automationTaskActionAt = 0L
        automationTaskReceipt = null
        serviceRef.compareAndSet(this, null)
        super.onDestroy()
    }

    @Synchronized
    fun execute(command: String, param: String): DeviceCommandResult {
        val observed = command in setOf("accessibilityTree", "automationTask")
        val result = io.deepseekharness.mobile.DeviceControlState.execute(this, observed,
            if(observed) "读取控件" else when(command) { "inputText" -> "输入"; "accessibilityBack" -> "返回"; else -> "操作" }) {
            executeChecked(command, param)
        }
        val event = if (command in setOf("accessibilityAction", "accessibilityBack", "tap", "inputText")) AuditEvent.ACCESSIBILITY_ACTION else AuditEvent.ACCESSIBILITY_READ
        val auditResult = when {
            result.ok -> AuditResult.SUCCEEDED
            result.errorCode?.let(CONFIRMATION_CANCEL_CODES::contains) == true -> AuditResult.CANCELLED
            else -> AuditResult.DENIED
        }
        PrivateAuditLog(this).record(event, auditResult, result.errorCode)
        return result
    }

    private fun executeChecked(command: String, param: String): DeviceCommandResult {
        val now = SystemClock.elapsedRealtime()
        if (isLockedOrScreenOff()) return failure("ACCESSIBILITY_DEVICE_LOCKED", "设备已锁定或屏幕未交互")
        if (now - lastActionAt < ACTION_INTERVAL_MS && command in setOf("accessibilityAction", "accessibilityBack", "tap", "inputText")) {
            if (command == "accessibilityAction") {
                AccessibilityAutomationPolicy.parseAction(param)?.let { notePreDispatchRejection(it, "ACCESSIBILITY_RATE_LIMITED", now) }
            }
            return failure("ACCESSIBILITY_RATE_LIMITED", "无障碍动作过于频繁，请稍后再试")
        }
        if (command in setOf("accessibilityAction", "accessibilityBack", "tap", "inputText") &&
            AutomationTaskInterruptionStore.orphaned(AutomationTaskInterruptionStore(this).pending(), automationTaskLedger.snapshot())) {
            return failure(AutomationTaskCodes.INTERRUPTED, "之前的任务可能中断，请先检查现场并在任务卡片确认")
        }
        val root = rootInActiveWindow ?: return failure("ACCESSIBILITY_WINDOW_UNAVAILABLE", "当前没有可读取的应用窗口")
        val packageName = root.packageName?.toString().orEmpty()
        if (!AccessibilityAutomationStore.packageAllowed(this, packageName)) {
            return failure("ACCESSIBILITY_PACKAGE_DENIED", "当前应用不在无障碍自动化白名单中")
        }
        if (containsSensitiveWindow(root)) return failure("ACCESSIBILITY_SENSITIVE_WINDOW", "检测到密码、验证码、支付或权限窗口，已拒绝自动化")
        return when (command) {
            "accessibilityTree" -> if (param.isBlank()) tree(root, packageName)
            else failure("ACCESSIBILITY_ACTION_INVALID", "无障碍层级读取不接受参数")
            "accessibilityBack" -> taskBack(packageName, param)
            "accessibilityAction" -> action(root, packageName, param).also {
                if (it.ok) {
                    lastActionAt = now
                    noteAutomationTaskAction(now)
                }
            }
            "tap", "inputText" -> observedAction(root, packageName, command, param).also {
                if (it.ok) {
                    lastActionAt = now
                    noteAutomationTaskAction(now)
                }
            }
            // 事件驱动自动化的入口：报告规则统计并打开本进程的事件评估（详见 [automationRules]）。
            "automationRules" -> automationRules(packageName, param)
            // 计划式执行的入口：只做闸门与记账，动作仍各走各的命令（详见 [automationTask]）。
            "automationTask" -> automationTask(root, packageName, param)
            else -> failure("DEVICE_COMMAND_INVALID", "无障碍命令不受支持")
        }
    }

    /** A global back is only allowed for the currently gated task step. */
    private fun taskBack(packageName: String, param: String): DeviceCommandResult {
        if (param.isNotEmpty()) return failure("ACCESSIBILITY_ACTION_INVALID", "返回动作不接受参数")
        return synchronized(automationTaskLedger) {
            val snapshot = automationTaskLedger.snapshot()
            if (snapshot.taskId.isEmpty() || snapshot.status != AutomationTaskStatus.RUNNING) return@synchronized failure(AutomationTaskCodes.STEP_OUT_OF_ORDER, "请先规划并放行返回步骤")
            val dispatchAt = SystemClock.elapsedRealtime()
            val refusal = AutomationTaskActionPolicy.refusal(snapshot, packageName, AutomationTaskActions.BACK,
                AutomationTaskActions.BACK_TARGET, dispatchAt, automationTaskReceipt)
            if (refusal != null) return@synchronized failure(refusal, "任务未放行返回动作或状态已变化")
            if (isLockedOrScreenOff()) return@synchronized failure("ACCESSIBILITY_DEVICE_LOCKED", "设备已锁定或屏幕未交互")
            val current = rootInActiveWindow ?: return@synchronized failure("ACCESSIBILITY_WINDOW_UNAVAILABLE", "当前没有可读取的应用窗口")
            if (current.packageName?.toString() != packageName || !AccessibilityAutomationStore.packageAllowed(this, packageName))
                return@synchronized failure("ACCESSIBILITY_PACKAGE_DENIED", "返回前前台应用已变化")
            if (containsSensitiveWindow(current)) return@synchronized failure("ACCESSIBILITY_SENSITIVE_WINDOW", "返回前检测到敏感窗口")
            if (AutomationTaskActionPolicy.staleAtDispatch(snapshot, runCatching { windowDigest(current) }.getOrNull()))
                return@synchronized failure(AutomationTaskCodes.TARGET_STALE, "放行后界面已变化，请重新核对")
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) return@synchronized failure("ACCESSIBILITY_ACTION_REJECTED", "系统未接受返回动作")
            lastActionAt = dispatchAt
            noteAutomationTaskAction(dispatchAt)
            automationTaskReceipt = AutomationTaskEvidence.receipt(snapshot, packageName, AutomationTaskActions.BACK, AutomationTaskActions.BACK_TARGET, dispatchAt)
            DeviceCommandResult(true, 0, "系统已接受返回动作，请重新读取界面核验", false, null)
        }
    }

    /** 坐标及输入工具复用节点动作：白名单、敏感窗口和设备端确认均不能被绕过。 */
    private fun observedAction(root: AccessibilityNodeInfo, packageName: String, command: String, param: String): DeviceCommandResult {
        val node = if (command == "inputText") {
            if (param.length !in 1..512 || param.any { it.code < 32 || it.code == 127 }) {
                return failure("ACCESSIBILITY_ACTION_INVALID", "输入长度或格式无效")
            }
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } else {
            if (!Regex("^[0-9]{1,5},[0-9]{1,5}$").matches(param)) return failure("ACCESSIBILITY_ACTION_INVALID", "坐标格式无效")
            val coordinates = param.split(',').map(String::toInt)
            val nodes = ArrayList<AccessibilityNodeInfo>()
            fun collect(current: AccessibilityNodeInfo?, depth: Int) {
                if (current == null || depth > MAX_TREE_DEPTH || nodes.size >= MAX_TREE_NODES) return
                nodes.add(current)
                for (index in 0 until current.childCount) collect(current.getChild(index), depth + 1)
            }
            collect(root, 0)
            nodes.lastOrNull { candidate ->
                candidate.isVisibleToUser && candidate.isClickable && !candidate.viewIdResourceName.isNullOrEmpty() &&
                    Rect().also(candidate::getBoundsInScreen).contains(coordinates[0], coordinates[1])
            }
        } ?: return failure("ACCESSIBILITY_NODE_NOT_FOUND", "目标位置或输入框没有可用的控件标识，请重新读取节点树")
        val id = node.viewIdResourceName ?: return failure("ACCESSIBILITY_NODE_NOT_FOUND", "目标控件没有稳定的资源标识")
        val request = JSONObject().put("packageName", packageName)
            .put("action", if (command == "tap") "click" else "setText")
            .put("selector", JSONObject().put("viewId", id))
        if (command == "inputText") request.put("text", param)
        return action(root, packageName, request.toString())
    }

    private fun tree(root: AccessibilityNodeInfo, packageName: String): DeviceCommandResult {
        val metrics=resources.displayMetrics
        val result = JSONObject().put("packageName",packageName).put("coordinateSpace","display_pixels")
            .put("observedAtMs",System.currentTimeMillis()).put("width",metrics.widthPixels).put("height",metrics.heightPixels)
            .put("truncated",false)
        val nodes = JSONArray()
        appendNodes(root, nodes, 0)
        result.put("nodes", nodes).put("truncated",nodes.length()>=MAX_TREE_NODES)
        return DeviceCommandResult(true, 0, result.toString(), nodes.length() >= MAX_TREE_NODES, null)
    }

    private fun appendNodes(node: AccessibilityNodeInfo?, result: JSONArray, depth: Int) {
        if (node == null || depth > MAX_TREE_DEPTH || result.length() >= MAX_TREE_NODES) return
        val viewId = node.viewIdResourceName
        val text = if (node.isEditable) "" else safeText(node.text)
        val hint = if (node.isEditable) "" else safeText(node.hintText)
        val description = if (node.isEditable) "" else safeText(node.contentDescription)
        val bounds = Rect().also(node::getBoundsInScreen)
        val entry = JSONObject()
            .put("className", node.className?.toString()?.take(120).orEmpty())
            .put("viewId", viewId.orEmpty())
            .put("text", text)
            .put("hint", hint)
            .put("contentDescription", description)
            .put("clickable", node.isClickable)
            .put("editable", node.isEditable)
            .put("scrollable", node.isScrollable)
            .put("bounds", JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom))
        result.put(entry)
        for (index in 0 until node.childCount) {
            if (result.length() >= MAX_TREE_NODES) break
            appendNodes(node.getChild(index), result, depth + 1)
        }
    }

    private fun action(root: AccessibilityNodeInfo, packageName: String, param: String): DeviceCommandResult {
        val request = AccessibilityAutomationPolicy.parseAction(param)
            ?: return failure("ACCESSIBILITY_ACTION_INVALID", "无障碍动作参数无效")
        if (request.packageName != packageName) return failure("ACCESSIBILITY_PACKAGE_DENIED", "动作目标不是当前前台应用")
        val taskRefusal = AutomationTaskActionPolicy.refusal(automationTaskLedger.snapshot(), packageName, request.action, request.viewId, SystemClock.elapsedRealtime(), automationTaskReceipt)
        if (taskRefusal != null) return failure(taskRefusal, "当前任务未放行此动作，请检查步骤或任务状态")
        val node = findByViewId(root, request.viewId) ?: run {
            notePreDispatchRejection(request, "ACCESSIBILITY_NODE_NOT_FOUND", SystemClock.elapsedRealtime())
            return failure("ACCESSIBILITY_NODE_NOT_FOUND", "未找到唯一的目标节点")
        }
        if (node.packageName?.toString() != packageName || node.isPassword ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.viewIdResourceName)
        ) return failure("ACCESSIBILITY_ACTION_REJECTED", "目标节点不允许此操作")
        val requiresConfirmation = AccessibilityConfirmationPolicy.requires(request.action, request.viewId, node.text?.toString(), node.contentDescription?.toString())
        val guard = if (requiresConfirmation) confirmationGuard(root, node) ?: return failure("ACCESSIBILITY_CONFIRM_STALE", "无法核对当前页面，请由用户操作") else null
        if (requiresConfirmation) {
            if (Looper.myLooper() == Looper.getMainLooper()) return failure("ACCESSIBILITY_CONFIRM_CANCELLED", "无法在主线程等待用户确认")
            val label = (node.text?.toString()?.takeIf { it.isNotBlank() } ?: node.contentDescription?.toString().orEmpty()).take(MAX_TEXT_CHARS)
            val taskBefore = automationTaskLedger.snapshot()
            val stepBefore = taskBefore.steps.singleOrNull { it.status == AutomationTaskStepStatus.PENDING && it.startedAtMs != null }
            val confirmationStart = SystemClock.elapsedRealtime()
            when (requestConfirmation(request, label)) {
                ConfirmationOutcome.APPROVED -> {
                    if (taskBefore.status == AutomationTaskStatus.RUNNING && (stepBefore == null || !automationTaskLedger.allowConfirmationWait(
                            taskBefore.taskId, stepBefore.id, stepBefore.attemptsUsed, confirmationStart, SystemClock.elapsedRealtime()))) {
                        return failure("ACCESSIBILITY_CONFIRM_STALE", "确认期间任务状态已变化，请重新核对")
                    }
                }
                ConfirmationOutcome.REJECTED -> return failure("ACCESSIBILITY_CONFIRM_REJECTED", "用户拒绝执行")
                ConfirmationOutcome.TIMEOUT -> return failure("ACCESSIBILITY_CONFIRM_TIMEOUT", "确认超时，未执行")
                ConfirmationOutcome.CANCELLED -> return failure("ACCESSIBILITY_CONFIRM_CANCELLED", "确认已取消")
            }
        }
        return executeConfirmedAction(request, guard)
    }

    /** 在无障碍覆盖层中显示一次性确认，等待发生在设备桥工作线程。 */
    private fun requestConfirmation(request: AccessibilityAutomationPolicy.ActionRequest, label: String): ConfirmationOutcome {
        val confirmation = PendingConfirmation(request, label)
        if (!pendingConfirmation.compareAndSet(null, confirmation)) return ConfirmationOutcome.CANCELLED
        mainHandler.post { showConfirmation(confirmation) }
        return try {
            if (!confirmation.latch.await(CONFIRMATION_TIMEOUT_MS, TimeUnit.SECONDS)) {
                confirmation.cancelled.set(true)
                ConfirmationOutcome.TIMEOUT
            } else if (confirmation.cancelled.get()) {
                ConfirmationOutcome.CANCELLED
            } else if (confirmation.approved.get()) {
                ConfirmationOutcome.APPROVED
            } else ConfirmationOutcome.REJECTED
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            confirmation.cancelled.set(true)
            ConfirmationOutcome.CANCELLED
        } finally {
            pendingConfirmation.compareAndSet(confirmation, null)
            mainHandler.post { removeConfirmation(confirmation) }
        }
    }

    private fun showConfirmation(confirmation: PendingConfirmation) {
        if (confirmation.cancelled.get() || pendingConfirmation.get() !== confirmation) return
        val windowManager = getSystemService(WindowManager::class.java) ?: return finishConfirmation(confirmation, false)
        // 这块面板是「盖在目标应用之上的原生浮层」，因此按 colors.xml 里 overlay_* 那组令牌跟随
        // **已保存的应用主题**，而不是写死白底黑字：写死的话，深色主题下这块白板会刺眼地糊在
        // 目标应用上，也和用户刚在设置里选好的配色对不上。
        // 控件默认样式也要跟主题走：AccessibilityService 里直接 new Button(this) 会按**系统**
        // 深浅解析 AppCompat 默认样式，沿用悬浮球那套 ContextThemeWrapper + palette() 即可。
        val ui: Context = ContextThemeWrapper(AppThemePreference.palette(this), R.style.AppTheme)
        val surface = AppThemePreference.color(this, R.color.overlay_panel_background)
        val foreground = AppThemePreference.color(this, R.color.overlay_panel_foreground)
        val muted = AppThemePreference.color(this, R.color.overlay_panel_muted_foreground)
        val panel = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 24)
            setBackgroundColor(surface)
        }
        val title = TextView(ui).apply {
            text = "确认无障碍动作"
            textSize = 19f
            setTextColor(foreground)
        }
        val details = TextView(ui).apply {
            val label = confirmation.label.ifBlank { "未提供文字标签" }
            text = "应用：${confirmation.request.packageName}\n控件：$label\n标识：${confirmation.request.viewId}\n请核对下方应用中的目标、接收对象和内容，再决定是否执行。"
            textSize = 14f
            setTextColor(muted)
            setPadding(0, 16, 0, 18)
        }
        val buttons = LinearLayout(ui).apply { gravity = Gravity.END }
        val reject = Button(ui).apply {
            text = "拒绝"
            setOnClickListener { finishConfirmation(confirmation, false) }
        }
        val approve = Button(ui).apply {
            text = "确认执行"
            setOnClickListener { finishConfirmation(confirmation, true) }
        }
        buttons.addView(reject)
        buttons.addView(approve)
        panel.addView(title)
        panel.addView(details)
        panel.addView(buttons)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 72
            this.title = "Harness 无障碍确认"
        }
        try {
            windowManager.addView(panel, params)
            confirmation.windowManager = windowManager
            confirmation.panel = panel
        } catch (_: Throwable) {
            finishConfirmation(confirmation, false)
        }
    }

    private fun finishConfirmation(confirmation: PendingConfirmation, approved: Boolean) {
        confirmation.approved.set(approved)
        if (!confirmation.latch.countDownIfOpen()) return
    }

    private fun removeConfirmation(confirmation: PendingConfirmation) {
        val panel = confirmation.panel ?: return
        try {
            confirmation.windowManager?.removeViewImmediate(panel)
        } catch (_: Throwable) {
        }
        confirmation.panel = null
        confirmation.windowManager = null
    }

    private fun cancelPendingConfirmation() {
        pendingConfirmation.get()?.let {
            it.cancelled.set(true)
            finishConfirmation(it, false)
            mainHandler.post { removeConfirmation(it) }
        }
    }

    /** 确认后重新获取当前窗口并在无障碍主线程执行节点动作。 */
    private fun executeConfirmedAction(request: AccessibilityAutomationPolicy.ActionRequest, guard: AccessibilityConfirmationPolicy.Guard? = null): DeviceCommandResult {
        if (Looper.myLooper() == Looper.getMainLooper()) return performConfirmedAction(request, guard)
        val latch = CountDownLatch(1)
        val result = AtomicReference<DeviceCommandResult>()
        val expired = java.util.concurrent.atomic.AtomicBoolean(false)
        mainHandler.post {
            if (!expired.get()) result.set(performConfirmedAction(request, guard))
            latch.countDown()
        }
        return try {
            if (latch.await(CONFIRMATION_TIMEOUT_MS, TimeUnit.SECONDS)) {
                result.get() ?: failure("ACCESSIBILITY_ACTION_CANCELLED", "无障碍动作未完成")
            } else {
                expired.set(true)
                failure("ACCESSIBILITY_ACTION_TIMEOUT", "无障碍动作执行超时，已开始的动作结果需要核查")
            }
        } catch (_: InterruptedException) {
            expired.set(true)
            Thread.currentThread().interrupt()
            failure("ACCESSIBILITY_ACTION_CANCELLED", "无障碍动作已取消")
        }
    }

    private fun performConfirmedAction(request: AccessibilityAutomationPolicy.ActionRequest, guard: AccessibilityConfirmationPolicy.Guard?): DeviceCommandResult {
        val now = SystemClock.elapsedRealtime()
        if (isLockedOrScreenOff()) return failure("ACCESSIBILITY_DEVICE_LOCKED", "设备已锁定或屏幕未交互")
        if (now - lastActionAt < ACTION_INTERVAL_MS) {
            notePreDispatchRejection(request, "ACCESSIBILITY_RATE_LIMITED", now)
            return failure("ACCESSIBILITY_RATE_LIMITED", "无障碍动作过于频繁，请稍后再试")
        }
        val root = rootInActiveWindow ?: return failure("ACCESSIBILITY_WINDOW_UNAVAILABLE", "当前没有可读取的应用窗口")
        val packageName = root.packageName?.toString().orEmpty()
        if (packageName != request.packageName || !AccessibilityAutomationStore.packageAllowed(this, packageName)) {
            return failure("ACCESSIBILITY_PACKAGE_DENIED", "确认后前台应用已变化")
        }
        if (containsSensitiveWindow(root)) return failure("ACCESSIBILITY_SENSITIVE_WINDOW", "确认后检测到敏感窗口")
        val node = findByViewId(root, request.viewId) ?: run {
            notePreDispatchRejection(request, "ACCESSIBILITY_NODE_NOT_FOUND", SystemClock.elapsedRealtime())
            return failure("ACCESSIBILITY_NODE_NOT_FOUND", "确认后未找到唯一的目标节点")
        }
        if (node.packageName?.toString() != packageName || node.isPassword ||
            AccessibilityAutomationPolicy.containsSensitiveText(node.viewIdResourceName)
        ) return failure("ACCESSIBILITY_ACTION_REJECTED", "确认后目标节点不允许此操作")
        if (guard != null && !AccessibilityConfirmationPolicy.unchanged(guard, confirmationGuard(root, node))) return failure("ACCESSIBILITY_CONFIRM_STALE", "页面或输入内容已变化，请重新核对")
        // Serialize the last gate check with cancel/plan so no action is dispatched after cancellation wins.
        return synchronized(automationTaskLedger) {
        val dispatchAt = SystemClock.elapsedRealtime()
        val snapshot = automationTaskLedger.snapshot()
        val taskRefusal = AutomationTaskActionPolicy.refusal(snapshot, packageName, request.action, request.viewId, dispatchAt, automationTaskReceipt)
        if (taskRefusal != null) return@synchronized failure(taskRefusal, "任务状态已变化或未放行此动作")
        if (snapshot.status == AutomationTaskStatus.RUNNING) {
            val current = rootInActiveWindow
            val currentDigest = if (current?.packageName?.toString() == packageName) runCatching { windowDigest(current) }.getOrNull() else null
            if (AutomationTaskActionPolicy.staleAtDispatch(snapshot, currentDigest))
                return@synchronized failure(AutomationTaskCodes.TARGET_STALE, "放行后界面已变化，请重新核对")
        }
        val success = when (request.action) {
            "click" -> node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            "setText" -> if (!node.isEditable || request.text == null || AccessibilityAutomationPolicy.containsSensitiveText(request.text)) false
            else node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, request.text)
            })
            "scroll" -> node.isScrollable && node.performAction(
                if (request.direction == "forward") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            )
            else -> false
        }
        if (success) {
            lastActionAt = dispatchAt
            noteAutomationTaskAction(dispatchAt)
            automationTaskReceipt = AutomationTaskEvidence.receipt(automationTaskLedger.snapshot(), packageName, request.action, request.viewId, dispatchAt, request.text)
            DeviceCommandResult(true, 0, "操作已执行", false, null)
        } else failure("ACCESSIBILITY_ACTION_REJECTED", "目标节点不允许此操作")
        }
    }

    /** Serializes a pre-dispatch rejection with task cancellation and actual dispatch. */
    private fun notePreDispatchRejection(request: AccessibilityAutomationPolicy.ActionRequest, code: String, now: Long) {
        synchronized(automationTaskLedger) {
            val snapshot = automationTaskLedger.snapshot()
            val refusal = AutomationTaskActionPolicy.refusal(snapshot, request.packageName, request.action, request.viewId, now, automationTaskReceipt)
            if (snapshot.status == AutomationTaskStatus.RUNNING && refusal == null) {
                automationTaskReceipt = AutomationTaskEvidence.rejected(snapshot, request.packageName, request.action, request.viewId, now, code)
            }
        }
    }

    /**
     * 任务动作成功后的短暂稳定期。动作触发的窗口事件会在这个时间窗内到达，不能把它们误判成抢占。
     */
    private fun noteAutomationTaskAction(nowMs: Long) {
        if (automationTaskLedger.snapshot().status == AutomationTaskStatus.RUNNING) {
            automationTaskActionAt = nowMs
        }
    }

    /** Short-lived in-memory fingerprints prevent a confirmation from being reused after a visible context change. */
    private fun confirmationGuard(root: AccessibilityNodeInfo, node: AccessibilityNodeInfo): AccessibilityConfirmationPolicy.Guard? = runCatching {
        val targetText = node.text?.toString().orEmpty()
        val targetDescription = node.contentDescription?.toString().orEmpty()
        val target = AutomationTaskEvidence.textDigest("${targetText.length}:$targetText$targetDescription") ?: return@runCatching null
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focus?.isPassword == true) return@runCatching null
        val focusedText = focus?.text?.toString()
        val focusHash = if (focusedText != null) AutomationTaskEvidence.textDigest(focusedText) ?: return@runCatching null else null
        AccessibilityConfirmationPolicy.Guard(windowDigest(root), target, focus?.viewIdResourceName, focusHash)
    }.getOrNull()

    private fun findByViewId(root: AccessibilityNodeInfo?, viewId: String): AccessibilityNodeInfo? {
        val matches = root?.findAccessibilityNodeInfosByViewId(viewId).orEmpty()
        return matches.singleOrNull()
    }

    internal fun safeText(value: CharSequence?): String {
        val text = value?.toString().orEmpty()
        if (text.length > MAX_TEXT_CHARS) return text.take(MAX_TEXT_CHARS)
        return text
    }

    internal fun containsSensitiveWindow(root: AccessibilityNodeInfo, extendedRead: Boolean = false): Boolean {
        // A large read can inspect more nodes than the compact output. Never return a partial safety verdict.
        val limit = if (extendedRead) MAX_READ_SCAN_NODES else MAX_SENSITIVE_SCAN_NODES
        val deadline = if (extendedRead) SystemClock.elapsedRealtime() + READ_SCAN_TIMEOUT_MS else Long.MAX_VALUE
        var scanned = 0
        fun unsafe(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > MAX_TREE_DEPTH || ++scanned > limit || SystemClock.elapsedRealtime() > deadline) return true
            if (node.isPassword || AccessibilityAutomationPolicy.containsSensitiveText(node.viewIdResourceName) ||
                AccessibilityAutomationPolicy.containsSensitiveText(node.text) ||
                AccessibilityAutomationPolicy.containsSensitiveText(node.hintText) ||
                AccessibilityAutomationPolicy.containsSensitiveText(node.contentDescription)) return true
            val children = node.childCount
            if (children > limit - scanned) return true
            for (index in 0 until children) {
                val child = node.getChild(index)
                if (child == null) {
                    if (extendedRead) return true
                    continue
                }
                try { if (unsafe(child,depth + 1)) return true } finally { child.recycle() }
            }
            return false
        }
        return unsafe(root,0) || SystemClock.elapsedRealtime() > deadline
    }

    internal fun isLockedOrScreenOff(): Boolean {
        val keyguard = getSystemService(KeyguardManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        return keyguard?.isKeyguardLocked == true || power?.isInteractive == false
    }

    /** Focus may belong to a secondary display. Check the top application on display zero. */
    internal fun primaryAppPackage(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val windows = runCatching { windowsOnAllDisplays[android.view.Display.DEFAULT_DISPLAY] }.getOrNull()
        val root = try {
            windows?.filter { it.displayId == android.view.Display.DEFAULT_DISPLAY &&
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.maxByOrNull { it.layer }?.root
                ?: rootInActiveWindow
        } finally { windows?.forEach { it.recycle() } }
        if (root == null) return null
        return try {
            val window = root.window ?: return null
            try { root.packageName?.toString()?.takeIf { window.displayId == android.view.Display.DEFAULT_DISPLAY } }
            finally { window.recycle() }
        } finally { root.recycle() }
    }

    /**
     * 副屏（虚拟显示器）读路径的闸门 + 窗口根节点：只匹配传入的显示编号，**绝不**回退到当前主屏窗口
     * （`rootInActiveWindow`）。这是副屏读取的唯一入口，调用方是 `VirtualScreenTree.dump`。
     *
     * 与既有主屏自动化路径的三点刻意差异（其余闸门共用同一份实现，没有为副屏放宽）：
     * 1. **不查无障碍自动化包白名单**：白名单拦的是「本应用替用户在别处乱点」，而副屏会话是用户在原生
     *    页面里明确选择、并且此刻正看着画面的那块屏；再要求用户把自己的目标应用抄进白名单，只是把同一次
     *    选择做两遍，换不来额外安全。
     * 2. **不做动作频率限制**：这是读路径，本来就不限频（与既有的 accessibilityTree 一致）。
     * 3. **不加文本敏感词拦截**：那是主屏 `inputText` 的事，副屏只写用户自己看得见的那个输入框。
     *
     * 没有放宽的是：锁定/熄屏、敏感窗口（[containsSensitiveWindow]）、以及**只认传入的显示编号**——
     * 0（主屏）与负数一律拒绝，避免这里成为绕过包白名单去读主屏的后门。
     *
     * 返回的 [DisplayAccess.root] 由调用方持有，读完必须 `recycle()`。
     */
    internal fun displayRootFor(displayId: Int): DisplayAccess {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return denied("ACCESSIBILITY_WINDOW_UNAVAILABLE", "系统版本低于 Android 11，没有按显示编号取窗口的公开 API")
        }
        if (displayId <= 0) {
            return denied("ACCESSIBILITY_WINDOW_UNAVAILABLE", "显示编号 $displayId 无效：副屏编号必须大于 0（0 是主屏）")
        }
        if (isLockedOrScreenOff()) {
            return denied("ACCESSIBILITY_DEVICE_LOCKED", "设备已锁定或屏幕未交互")
        }
        val root = displayWindowRoot(displayId)
            ?: return denied("ACCESSIBILITY_WINDOW_UNAVAILABLE", "显示编号 $displayId 上没有可读取的窗口")
        if (containsSensitiveWindow(root)) {
            root.recycle()
            return denied("ACCESSIBILITY_SENSITIVE_WINDOW", "检测到密码、验证码、支付或权限窗口，已拒绝读取")
        }
        PrivateAuditLog(this).record(AuditEvent.ACCESSIBILITY_READ, AuditResult.SUCCEEDED, "display=$displayId")
        return DisplayAccess(root, null, null)
    }

    /**
     * 按显示编号取窗口根节点；找不到返回 null。
     *
     * 只从系统对应显示器的窗口列表里挑 `displayId` 相等的窗口：拿不到就返回 null，**不会**退化成「当前主屏窗口」
     * （宁可让上层如实报「没有可读取的窗口」，也不能悄悄读到别的屏）。
     *
     * 同一显示编号上可能同时存在多个窗口（应用主窗口、弹窗、输入法）。优先级：非输入法且 `isActive` 的窗口
     * → 其它非输入法窗口 → 剩下的（输入法）。`AccessibilityWindowInfo.recycle()` 与它给出的根节点是两回事：
     * 取到根节点后就回收窗口信息，落选的根节点也一并回收，避免在旧版本上把节点池耗光。
     */
    private fun displayWindowRoot(displayId: Int): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val windows = try {
            windowsOnAllDisplays[displayId]
        } catch (_: Throwable) {
            null
        } ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestRank = Int.MAX_VALUE
        for (window in windows) {
            val sameDisplay = window.displayId == displayId
            val root = if (sameDisplay) window.root else null
            val rank = when {
                root == null -> Int.MAX_VALUE
                window.isActive && window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD -> 0
                window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD -> 1
                else -> 2
            }
            window.recycle()
            if (root == null) continue
            if (rank < bestRank) {
                val previous = best
                best = root
                bestRank = rank
                if (previous != null && previous !== root) previous.recycle()
            } else {
                root.recycle()
            }
        }
        return best
    }

    /**
     * 按显示编号取**输入法窗口**的根节点；没有输入法窗口返回 null。
     *
     * 存在的理由：读路径 [displayWindowRoot] 在同一显示编号上只返回一个根节点，且把输入法窗口排在最后
     * （见它的优先级注释）。于是「用户用输入法打进去、但没落到应用窗口节点上」的那段字，在节点树里
     * 完全没有痕迹——`VirtualScreenTree.dump` 只能看到一个空输入框。这里单独把输入法窗口取出来补这个洞。
     *
     * 闸门与 [displayRootFor] 同样严格（系统版本、显示编号、锁定/熄屏）。**刻意不做**整窗敏感拒绝：
     * 输入法窗口里就是用户自己正在打的字，而密码类候选由节点上的 `isPassword` 逐条剔除
     * （见 `VirtualScreenTree.collectImeCandidates`）——整窗拒绝会把正常输入一并挡掉。
     *
     * 同一显示编号上可能有多个输入法窗口（例如分屏），取 `isActive` 的那个。返回的根节点由调用方持有，
     * 读完必须 `recycle()`。
     */
    internal fun displayImeRootFor(displayId: Int): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (displayId <= 0) return null
        if (isLockedOrScreenOff()) return null
        val windows = try {
            getWindows()
        } catch (_: Throwable) {
            null
        } ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestRank = Int.MAX_VALUE
        for (window in windows) {
            val root = if (window.displayId == displayId && window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) window.root else null
            val rank = when {
                root == null -> Int.MAX_VALUE
                window.isActive -> 0
                else -> 1
            }
            window.recycle()
            if (root == null) continue
            if (rank < bestRank) {
                val previous = best
                best = root
                bestRank = rank
                if (previous != null && previous !== root) previous.recycle()
            } else {
                root.recycle()
            }
        }
        return best
    }

    /**
     * 副屏（虚拟显示器）写路径：把文本注入 [displayId] 上窗口里当前聚焦的可编辑节点。
     *
     * 顺序固定且不放松：锁定/熄屏 → 频率限制（[ACTION_INTERVAL_MS]，只有成功才记账）→ 按显示编号取窗口 →
     * 敏感窗口 → `findFocus(FOCUS_INPUT)` 且可编辑。**不查包白名单**的理由见 [displayRootFor]。
     *
     * 刻意不做的一件事：**不按文本内容做敏感词拦截**。既有主屏 `inputText` 会因为文本里出现「密码」「验证码」
     * 这类词而在 `AccessibilityAutomationPolicy.parseAction` 里被整体拒绝，那对副屏是误伤——用户可能就是要
     * 在聊天框里输入这些词。真正拦住敏感输入的是整窗拒绝（[containsSensitiveWindow]）与节点上的 `isPassword`。
     *
     * `ACTION_SET_TEXT` 是远程输入，中文等任意 Unicode 都不需要输入法；这正是 `input text`（只支持可打印
     * ASCII）做不到的那一步。
     */
    @Synchronized
    internal fun injectTextOnDisplay(displayId: Int, text: String): Boolean =
        writeTextOnDisplay(displayId, text).succeeded

    /**
     * 副屏文本写入的分级实现（回退链的后端）：无障碍直接写入 → 聚焦候选输入框后写入 → 剪贴板粘贴。
     *
     * 分工与 [VirtualScreenTextPolicy] 严格分开：**「该走哪几步、失败该报什么码」在策略层**，
     * 这里只负责真正碰 Android API，并把每一级的结果如实记账（[TextWriteResult]）。这里不吞异常、
     * 也不把「写不进去」说成「副屏不可用」——错误码原样交给上层。
     *
     * 刻意不放松的安全判定：
     * - 只作用于传入的 [displayId]（`0` 是主屏，一律拒绝）；
     * - 锁定/熄屏拒绝；敏感窗口（密码、验证码、支付、授权弹窗）整窗拒绝；
     * - `isPassword` 节点永不被写入；
     * - [ACTION_INTERVAL_MS] 节流，且**只有系统接受才推进计时**（被拒不算做过动作）。
     *
     * 剪贴板这一级的真实限制（**待真机验证**）：Android 10 起应用在后台读剪贴板受限，而目标应用属于
     * **另一个进程**。本应用写入剪贴板本身应当成功，但目标输入框能否读到那条 ClipData 由系统与目标应用
     * 决定；`ACTION_PASTE` 返回 false 时如实往下一级报，不假装粘贴成功。
     */
    @Synchronized
    internal fun writeTextOnDisplay(
        displayId: Int,
        text: String,
        submit: Boolean = false,
        clipboardAvailable: Boolean = false,
    ): TextWriteResult {
        VirtualScreenTextPolicy.requireInjectable(text)
        val now = SystemClock.elapsedRealtime()
        val resolved = resolveDisplayInput(displayId, now) ?: return TextWriteResult.denied(
            "ACCESSIBILITY_WINDOW_UNAVAILABLE",
        )
        // 候选输入框：已有聚焦可编辑节点时就是它；否则是第一个可聚焦且可编辑的节点（聚焦→再写入那一支）。
        val focusNode = resolved.focus ?: findFocusable(resolved.root, editableOnly = true)
        val target = resolved.focus
            ?: focusNode
            ?: return TextWriteResult.failure(
                VirtualScreenTextPolicy.TextMethod.UNSUPPORTED,
                VirtualScreenTextPolicy.FailureCode.TEXT_UNSUPPORTED,
                "副屏当前没有可编辑的输入框",
            ).also { resolved.root.recycle() }
        val hasFocusTarget = focusNode != null
        val attempted = if (resolved.focus != null) {
            VirtualScreenTextPolicy.TextMethod.SET_TEXT
        } else {
            VirtualScreenTextPolicy.TextMethod.FOCUS_THEN_SET_TEXT
        }
        // 「聚焦后写入」这一级的真实动作：没有聚焦节点时先取一次焦点（节点自己可点时再补一次点击），
        // 再写入。取焦点失败不提前放弃：SET_TEXT 仍然会试一次，成败由真实回执决定，不靠推测。
        if (resolved.focus == null) acquireFocus(target, displayId)
        val accepted = setText(target, text)
        if (accepted) lastActionAt = SystemClock.elapsedRealtime()
        val result = when {
            // 只有确实写进去了才按回车：写入被拒时绝不提交，否则会把上一次留在输入框里的内容提交出去。
            accepted -> TextWriteResult.success(
                attempted,
                hasFocusTarget,
                submit && pressImeEnter(displayId, target, text.length),
            )
            clipboardAvailable -> pasteInto(displayId, target, text, now, hasFocusTarget, submit)
            else -> TextWriteResult.failure(
                attempted,
                VirtualScreenTextPolicy.FailureCode.TEXT_UNSUPPORTED,
                if (hasFocusTarget) {
                    "输入框拒绝了写入，且剪贴板通道不可用${tapHint(target)}"
                } else {
                    "输入框拒绝了写入（未能取得焦点）"
                },
                hasFocusTarget,
            )
        }
        if (focusNode != null && focusNode !== resolved.focus && focusNode !== target) focusNode.recycle()
        if (target !== resolved.root) target.recycle()
        resolved.root.recycle()
        return result
    }

    /**
     * 「聚焦后写入」的焦点动作：先 `ACTION_FOCUS`，不被接受且节点自己可点时再补一次 `ACTION_CLICK`
     * （对 EditText 而言等同于点进输入框）。
     *
     * 刻意**不合成手势**：本方法跑在无障碍服务进程里，合成手势只能打到默认显示，副屏上的点击由
     * `VirtualScreenInjector` 那条独立通道负责（取不到焦点时失败回执里会带上 [tapHint] 给出的坐标）。
     *
     * 只有系统确实接受（或节点本来就已聚焦）才算一次动作，并推进写节流计时。
     */
    private fun acquireFocus(node: AccessibilityNodeInfo, displayId: Int): Boolean {
        val focused = node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) || node.isFocused
        val clicked = !focused && node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val acquired = focused || clicked
        if (acquired) lastActionAt = SystemClock.elapsedRealtime()
        PrivateAuditLog(this).record(
            AuditEvent.ACCESSIBILITY_ACTION,
            if (acquired) AuditResult.SUCCEEDED else AuditResult.DENIED,
            if (acquired) "display=$displayId ACTION_FOCUS" else "ACCESSIBILITY_FOCUS_REJECTED",
        )
        return acquired
    }

    /**
     * `submit=true` 的后半段：文字**确实写进去之后**，对同一个节点按下一次输入法回车
     * （搜索框等同于提交、聊天框等同于发送）。
     *
     * 只用 `ACTION_IME_ENTER`（API 30 起可用；副屏本身也要求 SDK≥30，这里的版本判断是防御性的，
     * 让低版本设备如实失败而不是崩在 lint/运行期），因此不依赖输入法本身。
     * 写入刚推进过节流，这里等满 [ACTION_INTERVAL_MS] 再发回车，避免两次动作被目标应用合并掉。
     * 返回 false 表示那一刻没送出去，调用方应如实把 `submit` 标成未完成，而不是宣称「已经发送」。
     */
    private fun pressImeEnter(displayId: Int, node: AccessibilityNodeInfo, chars: Int): Boolean {
        // `ACTION_IME_ENTER` 是 API 30（Android 11）才有的动作，而本应用的 minSdk 是 26。
        // 低版本没有任何等价的「让输入法回车」入口：这里如实拒绝并把原因记进审计，绝不按一个别的键
        // 或用别的手段假装提交成功——调用方据此把 submit 标成未完成。真机行为待真机验证。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            PrivateAuditLog(this).record(
                AuditEvent.ACCESSIBILITY_ACTION,
                AuditResult.DENIED,
                "ACCESSIBILITY_IME_ENTER_UNSUPPORTED display=$displayId api=${Build.VERSION.SDK_INT}",
            )
            return false
        }
        val waited = SystemClock.elapsedRealtime() - lastActionAt
        if (waited in 0 until ACTION_INTERVAL_MS) SystemClock.sleep(ACTION_INTERVAL_MS - waited)
        // 走 AccessibilityAction 常量取 id：ACTION_IME_ENTER 的顶层 int 别名并不在所有 compileSdk
        // 的公开存根里，而这个内部类常量从 API 30 起一直是公开的。
        val enterAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        val sent = node.performAction(enterAction)
        if (sent) lastActionAt = SystemClock.elapsedRealtime()
        PrivateAuditLog(this).record(
            AuditEvent.ACCESSIBILITY_ACTION,
            if (sent) AuditResult.SUCCEEDED else AuditResult.DENIED,
            if (sent) "display=$displayId submitted=$chars" else "ACCESSIBILITY_IME_ENTER_REJECTED",
        )
        return sent
    }

    /**
     * 候选输入框写不进去时，把它的屏幕中心坐标写进失败回执：上层（主进程）可以据此先向副屏注入
     * 一次真实点击让它取得焦点，再重试写入。取不到有效矩形时返回空串，不编造坐标。
     */
    private fun tapHint(node: AccessibilityNodeInfo): String {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return if (bounds.isEmpty) {
            ""
        } else {
            "；可先向副屏注入一次点击 (${bounds.centerX()}, ${bounds.centerY()}) 让输入框取得焦点后重试"
        }
    }

    /**
     * 写路径的前置闸门：版本/编号 → 锁定 → 频率限制 → 取窗口 → 敏感窗口 → 解析聚焦/候选输入框。
     *
     * 返回 null 表示拒绝（审计与原因已由 [rejectWrite] 写下）；返回非 null 时 **调用方持有 [WriteScope.root]，
     * 用完必须 `recycle()`**；[WriteScope.focus] 是当前聚焦的可编辑非密码节点（可为 null），属于复用节点无需单独回收。
     */
    private fun resolveDisplayInput(displayId: Int, now: Long): WriteScope? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || displayId <= 0) {
            rejectWrite("ACCESSIBILITY_ACTION_INVALID")
            return null
        }
        if (isLockedOrScreenOff()) {
            rejectWrite("ACCESSIBILITY_DEVICE_LOCKED")
            return null
        }
        if (now - lastActionAt < ACTION_INTERVAL_MS) {
            rejectWrite("ACCESSIBILITY_RATE_LIMITED")
            return null
        }
        val root = displayWindowRoot(displayId) ?: run {
            rejectWrite("ACCESSIBILITY_WINDOW_UNAVAILABLE")
            return null
        }
        if (containsSensitiveWindow(root)) {
            root.recycle()
            rejectWrite("ACCESSIBILITY_SENSITIVE_WINDOW")
            return null
        }
        // 不在这里按下焦点：取焦点是**公开动作**（会推进节流并写审计），只能由真正要写的动作触发。
        // 这一步只如实报告「有没有一个可以写的节点」，把选择权留给调用方。
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && !it.isPassword }
        return WriteScope(root, focus)
    }

    /** 收到确认的聚焦/可编辑节点。 */
    private class WriteScope(val root: AccessibilityNodeInfo, val focus: AccessibilityNodeInfo?)

    /** 无障碍写入原语，单独抽出来便于对照 [VirtualScreenTextPolicy.TextMethod]。 */
    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean = node.performAction(
        AccessibilityNodeInfo.ACTION_SET_TEXT,
        Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        },
    )

    /** 剪贴板分级：本进程写入 ClipData，再对目标节点 `ACTION_PASTE`；失败如实返回码。 */
    private fun pasteInto(
        displayId: Int,
        target: AccessibilityNodeInfo,
        text: String,
        now: Long,
        hasFocusTarget: Boolean,
        submit: Boolean,
    ): TextWriteResult {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return TextWriteResult.failure(
                VirtualScreenTextPolicy.TextMethod.PASTE,
                VirtualScreenTextPolicy.FailureCode.TEXT_UNSUPPORTED,
                "本应用拿不到剪贴板服务",
                hasFocusTarget,
            )
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("DSH 副屏文本", text))
        } catch (error: Throwable) {
            // Android 10+ 对剪贴板写入有限制，失败要如实报，不能回退成「写成功了」。
            return TextWriteResult.failure(
                VirtualScreenTextPolicy.TextMethod.PASTE,
                VirtualScreenTextPolicy.FailureCode.TEXT_UNSUPPORTED,
                "剪贴板写入被系统拒绝（${error.javaClass.simpleName}）",
                hasFocusTarget,
            )
        }
        // 目标输入框没有焦点时 ACTION_PASTE 会被直接拒掉：先要一次焦点，再粘贴；
        // 仍被拒时重试一次（有的实现第一次要焦点、第二次才接受粘贴）。
        // 只多两次进程内调用，没有 sleep，不会拖慢这条回退链。
        if (!target.isFocused) target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        var pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (!pasted) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (pasted) lastActionAt = now
        PrivateAuditLog(this).record(
            AuditEvent.ACCESSIBILITY_ACTION,
            if (pasted) AuditResult.SUCCEEDED else AuditResult.DENIED,
            if (pasted) "display=$displayId ACTION_PASTE" else "ACCESSIBILITY_PASTE_REJECTED",
        )
        return if (pasted) {
            // 粘贴同样只有确实贴进去之后才按回车。
            TextWriteResult.success(
                VirtualScreenTextPolicy.TextMethod.PASTE,
                hasFocusTarget,
                submit && pressImeEnter(displayId, target, text.length),
            )
        } else {
            TextWriteResult.failure(
                VirtualScreenTextPolicy.TextMethod.PASTE,
                VirtualScreenTextPolicy.FailureCode.TEXT_UNSUPPORTED,
                "目标输入框拒绝了剪贴板粘贴",
                hasFocusTarget,
            )
        }
    }

    /**
     * 深度优先找第一个可聚焦且（可选）可编辑的节点。
     *
     * 返回的节点**由调用方持有**，用完必须 `recycle()`；只返回一个节点，不做整棵树快照。
     */
    private fun findFocusable(node: AccessibilityNodeInfo, editableOnly: Boolean = false): AccessibilityNodeInfo? {
        if ((!editableOnly || node.isEditable) && node.isEnabled && node.isFocusable) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findFocusable(child, editableOnly)
            if (found != null) {
                if (found !== child) child.recycle()
                return found
            }
            child.recycle()
        }
        return null
    }

    /** 拒绝结果同时写审计（沿用既有事件类别，不新增枚举）。 */
    private fun denied(code: String, reason: String): DisplayAccess {
        PrivateAuditLog(this).record(AuditEvent.ACCESSIBILITY_READ, AuditResult.DENIED, code)
        return DisplayAccess(null, code, reason)
    }

    /** 写路径的拒绝：写审计后返回 false，调用方不需要再关心错误码。 */
    private fun rejectWrite(code: String): Boolean {
        PrivateAuditLog(this).record(AuditEvent.ACCESSIBILITY_ACTION, AuditResult.DENIED, code)
        return false
    }

    /**
     * 副屏定向访问的判定结果：允许时 [root] 非空（调用方持有，用完必须 `recycle()`）；
     * 否则 [root] 为 null，[code] 是写进审计的稳定错误码，[reason] 是给用户看的中文原因。
     */
    internal class DisplayAccess(val root: AccessibilityNodeInfo?, val code: String?, val reason: String?)

    /**
     * 副屏文本写入某一级的真实结果。
     *
     * [method] 是**实际走到**的那一级（不是计划里的那一级）：没有聚焦节点时是
     * [VirtualScreenTextPolicy.TextMethod.FOCUS_THEN_SET_TEXT]，被拒后改走剪贴板则是
     * [VirtualScreenTextPolicy.TextMethod.PASTE]。[code] 只在 [succeeded] 为 false 时有意义，
     * 取值来自 [VirtualScreenTextPolicy.FailureCode] 或 `ACCESSIBILITY_*` 审计码，原样交给上层。
     */
    internal class TextWriteResult(
        val succeeded: Boolean,
        val method: VirtualScreenTextPolicy.TextMethod,
        val code: String?,
        val detail: String,
        val focusedCandidate: Boolean,
        val submit: Boolean,
    ) {
        companion object {
            fun success(
                method: VirtualScreenTextPolicy.TextMethod,
                focusedCandidate: Boolean,
                submit: Boolean = false,
            ): TextWriteResult = TextWriteResult(true, method, null, "", focusedCandidate, submit)

            fun failure(
                method: VirtualScreenTextPolicy.TextMethod,
                code: String,
                detail: String,
                focusedCandidate: Boolean = false,
            ): TextWriteResult = TextWriteResult(false, method, code, detail, focusedCandidate, false)

            /**
             * 前置闸门（锁定、节流、无窗口、敏感窗口）的拒绝：选用的方法按「聚焦后写入」记账，
             * 因为下一级一定是先取焦点；真正的失败原因在 [code] 里。
             */
            fun denied(code: String): TextWriteResult = TextWriteResult(
                false,
                VirtualScreenTextPolicy.TextMethod.FOCUS_THEN_SET_TEXT,
                code,
                VirtualScreenTextPolicy.failureMessage(code),
                false,
                false,
            )
        }
    }

    // ------------------------------------------------------------------
    // 事件驱动的自动化：规则读取 → 判定 → 闸门 → 执行 → 回报
    // ------------------------------------------------------------------

    /**
     * 用户通过 `automationRules` 命令打开「自动化评估」之后，事件回调才会真的去读规则。
     *
     * 默认关闭，且不落盘：无障碍服务是常驻的，一个进程里第一次连接时不应该在用户还没看过规则的情况下
     * 就开始点界面。这个开关是**会话级**的，进程重启后回到关闭状态。
     */
    private var automationEnabled = false

    /**
     * 用户在设置页按下的总开关（[AutomationRuntime.OFF]/[RUNNING]/[PAUSED]）。
     *
     * 真源是偏好文件 `accessibility_automation_control`（见 [AutomationControlStore]），这里只缓存一份：
     * 每次窗口变化都去读一次 SharedPreferences 没必要，而缓存是进程内的，服务重启后会重新读盘——
     * 也就是说用户在设置页按下的状态跨进程重启继续有效，与上面那个会话级布尔不是一回事。
     *
     * 写入点只有 [applyAutomationRuntime]（桥接命令与设置页都走它）。
     */
    @Volatile
    private var automationRuntimeCache: AutomationRuntime? = null

    /** 运行记录的进程内环形缓冲：给界面回答「刚才发生了什么」。刻意不落盘，见 [AutomationRunHistory]。 */
    private val automationHistory = AutomationRunHistory()

    /**
     * 屏幕周期序号：`resetOn = "screen"` 的配额窗口靠它区分（见 [AutomationRuleExecutor.quotaWindowKey]）。
     *
     * 只在 `TYPE_WINDOW_STATE_CHANGED` 上递增：那是「窗口更新」这个信号本身（对话框弹出、同一 Activity
     * 内的页面切换都算）。`TYPE_WINDOW_CONTENT_CHANGED` 每次文本滚动都会来，拿它当周期会让
     * `screen` 口径退化成「每个事件都是新窗口」，也就是 `maxActions` 彻底失效。
     *
     * 它只重开**次数配额**，不动指纹（[AutomationGateState.syncIdentityWindow] 只认包名/Activity），
     * 所以「窗口更新 → 又点同一个按钮」仍然被指纹挡住，`screen` 不会变成自触发循环。
     */
    private val automationWindows = AutomationWindowState()

    /** 「稍后重新判定」的令牌：只用来标识一次排期（见 [reevaluateAutomation] 的身份比对）。 */
    private class AutomationReevalToken(val dueAtMs: Long)

    /** 一次事件评估的共享上下文：树只读一次，规则判定与执行后端都用它。 */
    private class AutomationTreeSnapshot(
        val tree: AutomationNode?,
        val packageName: String,
        val windowId: Int,
    )

    private class AutomationEvaluation(
        val allowedPackages: Set<String>,
        val whitelistEnabled: Boolean,
        val tree: AutomationTreeSnapshot,
        val deviceLocked: Boolean,
        val sensitiveWindow: Boolean,
    )

    /**
     * 观察任务运行期间的界面事件。
     *
     * AccessibilityEvent 没有可靠的“这是人点的”标记，所以这里只把超出动作稳定期的目标界面变化
     * 记为“外部抢占”。这能阻止旧现场继续执行，同时避免把来源武断地说成用户；恢复时仍由调用方
     * 重新读取目标应用和窗口指纹，确认后才会重新放行。
     */
    private fun observeAutomationTaskEvent(event: AccessibilityEvent, nowMs: Long) {
        val snapshot = automationTaskLedger.snapshot()
        if (snapshot.status != AutomationTaskStatus.RUNNING) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_CLICKED &&
            eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        val actionAt = automationTaskActionAt
        if (actionAt > 0L && nowMs >= actionAt && nowMs - actionAt <= TASK_ACTION_EVENT_GRACE_MS) return
        val eventPackage = event.packageName?.toString().orEmpty()
        if (eventPackage.isBlank()) return
        if (eventPackage != snapshot.packageName || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_CLICKED || eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            automationTaskLedger.markExternalChange()
        }
    }

    /**
     * 事件入口的主体：白名单/锁屏早筛 → 可靠窗口状态更新 → 动作评估节流 → 读树与规则 → 执行。
     *
     * 每一次事件都是「同步评估一次」，没有队列、没有重试：事件太密时前面的层会把它丢掉。
     */
    private fun handleAutomationEvent(event: AccessibilityEvent, nowMs: Long) {
        // 两道开关都要开：`automationEnabled` 由 `automationRules` 命令点亮，运行态是用户在设置页按下的。
        // 总开关默认 OFF，所以进程起来后第一次事件会读一次盘（缓存住），读不到就是关闭：fail-closed。
        if (!automationEnabled || !AutomationControlPolicy.admits(automationRuntime())) return
        val eventPackage = event.packageName?.toString().orEmpty()
        if (!AccessibilityAutomationPolicy.validPackage(eventPackage)) return
        // 系统界面的窗口变化太频繁，也不该成为自动化的输入：它们只是"屏幕上多了个东西"。
        if (eventPackage == "android" || eventPackage == "com.android.systemui") return
        val allowed = AccessibilityAutomationStore.allowedPackages(this)
        val whitelistEnabled = AccessibilityAutomationStore.whitelistEnabled(this)
        // 执行前的第一道白名单：事件包名必须被允许。应用自身包名也在白名单里（策略如此），
        // 但闸门默认额外拒绝对自身执行动作（防自触发），所以这里不需要特殊处理。
        if (!AccessibilityAutomationPolicy.packageAllowed(eventPackage, allowed, whitelistEnabled)) return
        // 按应用暂停：放在白名单之后、读树之前，与白名单早退同级——不读树、不读规则、不写执行记录。
        // 但要**记一条拦截原因**（只累计计数，不写执行记录）：用户按下暂停之后，界面必须能回答
        // 「它到底拦掉了什么」，否则那一页看起来像什么都没发生，而「什么都没发生」正是会被误判成
        // 「自动化坏了」的显示。计数按事件累加，含义是「暂停期间被丢掉的界面事件数」。
        if (AccessibilityAppConfigStore.isPaused(this, eventPackage)) {
            automationHistory.noteBlocked(eventPackage, AutomationGateCodes.APP_PAUSED)
            return
        }
        // 锁屏时不读树、不读规则：拍板口径是"锁屏一律跳过"，连评估都不做。
        if (isLockedOrScreenOff()) return
        val root = rootInActiveWindow ?: return
        val rootPackage = root.packageName?.toString().orEmpty()
        val windowStateChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        // 窗口身份必须先更新；100ms 内切屏可以不执行动作，但不能继续沿用旧 Activity。
        if (!automationWindows.observe(
                eventPackage, event.windowId, rootPackage, root.windowId,
                event.className?.toString(), windowStateChanged,
            )
        ) return
        if (windowStateChanged) {
            automationGate.beginMatchWindow(AutomationRuleExecutor.baseWindowKey(
                automationWindows.screen(rootPackage, root.windowId),
            ))
        }
        // 第 1 层只丢弃动作评估，不丢弃上面的可靠窗口状态。
        if (!AutomationRuleGate.admitEvent(automationGate, nowMs).allowed) return
        val snapshot = buildAutomationTree(root)
        val sensitiveWindow = containsSensitiveWindow(root)
        val rules = loadAutomationRules(snapshot.packageName)
        if (rules.isEmpty()) return
        runAutomationEvaluation(
            AutomationEvaluation(
                allowedPackages = allowed,
                whitelistEnabled = whitelistEnabled,
                tree = snapshot,
                deviceLocked = false,
                sensitiveWindow = sensitiveWindow,
            ),
            rules,
            nowMs,
            apply = true,
            eventSequence = automationWindows.current(snapshot.packageName),
        )
    }

    /** 「稍后重新判定」：`wait` 动作与规则的 `matchDelayMs` 都排到这里；同时只允许一个在飞。 */
    private fun scheduleAutomationReevaluation(delayMs: Int) {
        if (delayMs <= 0) return
        val dueAtMs = SystemClock.elapsedRealtime() + delayMs
        if (automationReevalToken.get()?.dueAtMs?.let { it <= dueAtMs } == true) return
        val token = AutomationReevalToken(dueAtMs)
        automationReevalToken.set(token)
        mainHandler.postDelayed(
            {
                // 身份比对：被更新的排期顶掉、或服务已销毁（令牌被置空）时，这次唤醒什么都不做。
                if (automationReevalToken.get() !== token) return@postDelayed
                automationReevalToken.set(null)
                try {
                    reevaluateAutomation()
                } catch (_: Throwable) {
                    // 自动化的任何异常都不该冒泡到主线程消息循环。
                }
            },
            delayMs.toLong(),
        )
    }

    /**
     * 延迟时间到点后**重新读一遍界面再判定一次**（与事件回调走同一条评估链）。
     *
     * 不缓存事件里的树：`wait` 与 `matchDelayMs` 的语义就是等界面变化，用旧树判定等于没等。
     */
    private fun reevaluateAutomation() {
        if (!automationEnabled || !AutomationControlPolicy.admits(automationRuntime())) return
        val root = rootInActiveWindow ?: return
        val nowMs = SystemClock.elapsedRealtime()
        val allowed = AccessibilityAutomationStore.allowedPackages(this)
        val whitelistEnabled = AccessibilityAutomationStore.whitelistEnabled(this)
        if (!AutomationRuleGate.admitEvent(automationGate, nowMs).allowed) {
            scheduleAutomationReevaluation(AutomationRuleGate.EVENT_THROTTLE_MS.toInt())
            return
        }
        val snapshot = buildAutomationTree(root)
        if (!AccessibilityAutomationPolicy.packageAllowed(snapshot.packageName, allowed, whitelistEnabled)) return
        // 延迟重判定也必须过按应用暂停，否则「暂停前排队的那次 wait/matchDelayMs」会绕过它按下去的那一下。
        // 顺序与上面那道白名单一致（这里已经读了树），所以只省掉规则评估与动作。
        // 同样记一条拦截原因，理由见 handleAutomationEvent 里那一段。
        if (AccessibilityAppConfigStore.isPaused(this, snapshot.packageName)) {
            automationHistory.noteBlocked(snapshot.packageName, AutomationGateCodes.APP_PAUSED)
            return
        }
        if (isLockedOrScreenOff()) return
        val rules = loadAutomationRules(snapshot.packageName)
        if (rules.isEmpty()) return
        runAutomationEvaluation(
            AutomationEvaluation(
                allowedPackages = allowed,
                whitelistEnabled = whitelistEnabled,
                tree = snapshot,
                deviceLocked = false,
                sensitiveWindow = containsSensitiveWindow(root),
            ),
            rules,
            nowMs,
            apply = true,
            // 重判定没有新事件，沿用最近一次窗口更新的周期：`resetOn="screen"` 的配额
            // 不会因为「等待到期」被白白重开一次（那会让 matchDelayMs 变成绕过 maxActions 的口子）。
            eventSequence = automationWindows.current(snapshot.packageName),
        )
    }

    /**
     * 把一次评估交给执行器，然后回报结果。
     *
     * `eventSequence` 是目标应用自己的窗口序号：只在 `resetOn = "screen"` 的规则上起作用
     */
    private fun runAutomationEvaluation(
        evaluation: AutomationEvaluation,
        rules: List<AutomationRule>,
        nowMs: Long,
        apply: Boolean,
        eventSequence: Long,
    ) {
        val snapshot = evaluation.tree
        val root = snapshot.tree ?: return
        val report = AutomationRuleTaskArbiter.runIfIdle({ AutomationTaskInterruptionStore(this).pending() }) {
            AutomationRuleExecutor.execute(
            backend = AndroidAutomationNodeBackend(snapshot.packageName, snapshot.windowId),
            root = root,
            screen = automationWindows.screen(snapshot.packageName, snapshot.windowId),
            rules = rules,
            gate = automationGate,
            nowMs = nowMs,
            allowedPackages = evaluation.allowedPackages,
            whitelistEnabled = evaluation.whitelistEnabled,
            deviceLocked = evaluation.deviceLocked,
            sensitiveWindow = evaluation.sensitiveWindow,
            apply = apply,
            eventSequence = eventSequence,
            )
        }
        if (report == null) {
            automationHistory.noteBlocked(snapshot.packageName, AutomationGateCodes.TASK_ACTIVE)
            return
        }
        handleAutomationReport(report, snapshot.packageName)
    }

    /** 回报：记运行历史 → 审计 → 落盘自动停用 → 提示用户 → 需要的重新判定排期。 */
    private fun handleAutomationReport(report: AutomationExecutionReport, packageName: String) {
        // 记录**必须早于下面的早退**：被闸门全部拦下时 `performed` 是空的，而那正是
        // 「刚才为什么没动作」的唯一数据来源（拦截原因聚合在 `report.skipped` 里）。
        automationHistory.record(packageName, report, SystemClock.elapsedRealtime())
        if (report.performed.isEmpty() && report.autoDisabledRuleIds.isEmpty() && report.notices.isEmpty()) {
            // 只挂了一个排期也要处理（wait / matchDelayMs）。
            report.nextEvaluationDelayMs?.let(::scheduleAutomationReevaluation)
            return
        }
        val audit = PrivateAuditLog(this)
        for (result in report.performed) {
            // 审计只记受控码与结果：不带包名、viewId、界面文本（AuditPolicy.detailPattern 也只接受这个形状）。
            audit.record(
                AuditEvent.ACCESSIBILITY_ACTION,
                if (result.ok) AuditResult.SUCCEEDED else AuditResult.FAILED,
                result.code,
            )
        }
        for (ruleId in report.autoDisabledRuleIds) {
            audit.record(AuditEvent.ACCESSIBILITY_CONFIG, AuditResult.SUCCEEDED, AutomationGateCodes.RULE_DISABLED)
            // 自动停用必须落盘：只在内存里停用的话，进程被系统回收后规则会"复活"，用户会看到它继续点错。
            if (!disableAutomationRule(packageName, ruleId)) {
                notifyAutomation("规则「$ruleId」已自动停用，但写盘失败；请到自动化设置里手动关掉它")
            }
        }
        if (report.notices.isNotEmpty()) notifyAutomation(report.notices.joinToString("；"))
        report.nextEvaluationDelayMs?.let(::scheduleAutomationReevaluation)
    }

    /**
     * 把自动停用的规则写盘（`enabled = false`）。
     *
     * 返回 false 只表示「找到了规则但没写成功」：这种情况必须提示用户，因为进程重启后规则会重新生效。
     */
    private fun disableAutomationRule(packageName: String, ruleId: String): Boolean {
        val store = AutomationRulePreferences.from(this)
        val read = AutomationRuleStore.readPackage(store, packageName)
        if (read !is AutomationRuleStore.PackageRead.Ok) return false
        val updated = read.rules.map { if (it.id == ruleId) it.copy(enabled = false) else it }
        return runCatching { AutomationRuleStore.savePackage(store, packageName, updated) }.isSuccess
    }

    /** 只读取当前应用规则；规则状态使用包名与 ID 的组合键。 */
    private fun loadAutomationRules(packageName: String): List<AutomationRule> {
        if (!AccessibilityAutomationStore.packageAllowed(this, packageName)) return emptyList()
        val read = AutomationRuleStore.readPackage(AutomationRulePreferences.from(this), packageName)
        if (read !is AutomationRuleStore.PackageRead.Ok) return emptyList()
        for (rule in read.rules) {
            if (rule.enabled) automationGate.clearAutoDisabled(rule.stateKey)
        }
        return read.rules
    }

    /**
     * `automationRules` 命令：报告某个包的规则统计，并把本进程的自动化评估置为开启。
     *
     * 参数留空时用当前前台包（由 [executeChecked] 解析后传入）。它**只读**规则文件，不改规则内容：
     * 改规则要走 AI 生成 + 用户在设置页确认的那条链路，不在本命令的范围里。
     *
     * **设备桥没有开启自动化的路径**：总开关不是 [AutomationRuntime.RUNNING] 时这条命令一律拒绝，
     * 且不点亮 `automationEnabled`（「AI 只能关不能开」，见 `docs/AI自动化参数设计.md`）。
     * 开启只能由用户在设置页按下「开始」（桥接命令 `setAccessibilityAutomationRuntime`）。
     */
    private fun automationRules(rootPackage: String, param: String?): DeviceCommandResult {
        val runtime = automationRuntime()
        if (!AutomationControlPolicy.admits(runtime)) {
            automationEnabled = false
            return failure(
                "AUTOMATION_ENABLE_FORBIDDEN",
                "自动化总开关未开启（当前：${AutomationControlPolicy.name(runtime)}）" +
                    "：请先在设置页的「无障碍应用自动化」里点「开始」",
            )
        }
        val requested = param?.trim().orEmpty().ifEmpty { rootPackage }
        if (!AccessibilityAutomationPolicy.validPackage(requested)) {
            return failure("AUTOMATION_RULES_PACKAGE_INVALID", "包名不合法：$requested")
        }
        if (!AccessibilityAutomationStore.packageAllowed(this, requested)) {
            automationEnabled = false
            return failure("AUTOMATION_RULES_PACKAGE_DENIED", "应用 $requested 不在无障碍自动化白名单内")
        }
        val read = AutomationRuleStore.readPackage(AutomationRulePreferences.from(this), requested)
        return when (read) {
            is AutomationRuleStore.PackageRead.Ok -> {
                automationEnabled = true
                val disabled = read.rules.filter { !it.enabled }.map { it.id }
                val text = "包 $requested：规则 ${read.rules.size} 条，启用 ${read.rules.count { it.enabled }} 条" +
                    if (disabled.isEmpty()) "" else "；已停用：${disabled.joinToString("、")}"
                auditAutomationEnabled()
                DeviceCommandResult(true, 0, text, false, null)
            }
            is AutomationRuleStore.PackageRead.Corrupt ->
                failure(read.code, "读取规则失败：${read.message}")
        }
    }

    /**
     * `automationTask` 命令：计划式执行的闸门与记账。
     *
     * 它**不执行动作**：`gate` 只回答「现在能不能发这一步」，动作照旧各走各的命令
     * （`accessibilityAction` / `tap` / `inputText`），所以每个动作前的确认一步不少。
     *
     * 前置闸门沿用 [executeChecked]：整条命令都在锁屏 / 白名单 / 敏感窗口 / 可读窗口检查**之后**才到这里，
     * 所以台账拿到的 `locked` / `packageAllowed` / `sensitiveWindow` 一律是「已满足」的值，
     * 场景类拒绝仍由服务侧直接回答（`ACCESSIBILITY_DEVICE_LOCKED` 等，重发没有意义）。
     * 真正会变的只有前台包名与窗口指纹——那正是「目标走了」与「界面变了」两个判定的来源。
     *
     * 参数与回执形状见 [AutomationTaskWire]；这里只做「取事实 → 问台账 → 拼回执」。
     */
    private fun automationTask(root: AccessibilityNodeInfo, packageName: String, param: String): DeviceCommandResult = synchronized(AutomationTaskInterruptionStore.lock) {
        val ledger = automationTaskLedger
        if (PluginMaintenanceLease.active()) return@synchronized taskFailure(AutomationTaskCodes.BUSY, "插件维护中，请等待完成后重新观察界面", ledger.snapshot(), true)
        val interruption = AutomationTaskInterruptionStore(this)
        val digest = windowDigest(root)
        val facts = AutomationTaskFacts(foregroundPackage = packageName, windowDigest = digest)
        when (val request = AutomationTaskWire.parse(param)) {
            is AutomationTaskRequest.Invalid ->
                taskFailure(request.code, request.message, null, false)
            is AutomationTaskRequest.Plan ->
                if (automationRuleGesture.inFlight()) {
                    taskFailure(AutomationTaskCodes.BUSY, "规则手势仍在执行，请等待结束并重新观察界面", ledger.snapshot(), true)
                } else if (AutomationTaskInterruptionStore.orphaned(interruption.pending(), ledger.snapshot())) {
                    taskFailure(AutomationTaskCodes.INTERRUPTED, "之前的任务可能中断，请先检查现场并在任务卡片确认", ledger.snapshot(), false)
                } else when (val gate = ledger.plan(request.taskId, request.packageName, digest, request.steps).also {
                    if (it is AutomationTaskGate.Proceed) { automationTaskActionAt = 0L; automationTaskReceipt = null }
                }) {
                    is AutomationTaskGate.Proceed -> {
                        if (!interruption.arm()) {
                            ledger.cancel()
                            taskFailure(AutomationTaskCodes.STORAGE_UNAVAILABLE, "无法保存任务中断标记，未执行动作", ledger.snapshot(), false)
                        } else taskAccepted(gate, ledger.snapshot())
                    }
                    is AutomationTaskGate.Refused ->
                        taskFailure(gate.code, gate.message, ledger.snapshot(), gate.retryable)
                }
            is AutomationTaskRequest.Gate ->
                when (val gate = ledger.gate(request.stepId, facts, SystemClock.elapsedRealtime())) {
                    is AutomationTaskGate.Proceed -> {
                        automationTaskReceipt = null
                        taskAccepted(gate, ledger.snapshot())
                    }
                    is AutomationTaskGate.Refused ->
                        taskFailure(gate.code, gate.message, ledger.snapshot(), gate.retryable)
                }
            is AutomationTaskRequest.Record -> {
                val now = SystemClock.elapsedRealtime()
                val current = ledger.snapshot()
                val step = current.steps.firstOrNull { it.id == request.stepId }
                // A failed query is unknown; only a successful lookup with zero matches counts as absent.
                val targetPresent = if (step?.verify == AutomationTaskActions.VERIFY_TARGET_GONE && step.target.isNotBlank()) {
                    runCatching { root.findAccessibilityNodeInfosByViewId(step.target).isNotEmpty() }.getOrNull()
                } else null
                // Compare a transient digest only; never include editable text in the ledger or response.
                val observedTextDigest = if (step?.verify == AutomationTaskActions.VERIFY_TEXT_APPLIED && step.target.isNotBlank()) {
                    runCatching {
                        val node = findByViewId(root, step.target)
                        if (node == null || node.isPassword || !node.isEditable || node.packageName?.toString() != packageName) null
                        else AutomationTaskEvidence.textDigest(node.text?.toString())
                    }.getOrNull()
                } else null
                val outcome = AutomationTaskEvidence.constrain(current.taskId, step, request.outcome, digest, automationTaskReceipt, now, targetPresent, observedTextDigest, current.packageName, packageName)
                ledger.record(request.stepId, request.attempt, outcome, now, digest).let { snapshot ->
                    if (snapshot.lastCode == AutomationTaskCodes.RECORD_INVALID) {
                        taskFailure(
                            AutomationTaskCodes.RECORD_INVALID,
                            snapshot.lastMessage ?: "结果未匹配当前尝试，已忽略",
                            snapshot,
                            false,
                        )
                    } else {
                        automationTaskReceipt = null
                        if (snapshot.status == AutomationTaskStatus.DONE && !AutomationTaskInterruptionStore.requiresReview(snapshot)) interruption.clear()
                        DeviceCommandResult(true, 0, AutomationTaskWire.done(snapshot), false, null)
                    }
                }
            }
            is AutomationTaskRequest.Resume ->
                when (val gate = ledger.resume(request.stepIds, facts)) {
                    is AutomationTaskGate.Proceed -> {
                        automationTaskActionAt = 0L
                        automationTaskReceipt = null
                        taskAccepted(gate, ledger.snapshot())
                    }
                    is AutomationTaskGate.Refused ->
                        taskFailure(gate.code, gate.message, ledger.snapshot(), gate.retryable)
                }
            AutomationTaskRequest.Cancel -> {
                val before = ledger.snapshot()
                if (automationTaskSettled(before.status)) return@synchronized taskFailure(
                    AutomationTaskCodes.ALREADY_SETTLED, "任务已经结束，请重新读取状态", before, false,
                )
                automationTaskReceipt = null
                val snapshot = ledger.cancel()
                if (!AutomationTaskInterruptionStore.requiresReview(before)) interruption.clear()
                DeviceCommandResult(true, 0, AutomationTaskWire.done(snapshot), false, null)
            }
            AutomationTaskRequest.Status ->
                if (AutomationTaskInterruptionStore.orphaned(interruption.pending(), ledger.snapshot()))
                    taskFailure(AutomationTaskCodes.INTERRUPTED, "之前的任务可能中断，请先检查现场并在任务卡片确认", ledger.snapshot(), false)
                else DeviceCommandResult(true, 0, AutomationTaskWire.done(ledger.snapshot()), false, null)
        }
    }

    private fun taskAccepted(gate: AutomationTaskGate.Proceed, snapshot: AutomationTaskSnapshot): DeviceCommandResult =
        DeviceCommandResult(true, 0, AutomationTaskWire.accepted(gate, snapshot), false, null)

    private fun taskFailure(
        code: String,
        message: String,
        snapshot: AutomationTaskSnapshot?,
        retryable: Boolean,
    ): DeviceCommandResult = DeviceCommandResult(
        false,
        1,
        AutomationTaskWire.refused(code, message, retryable, snapshot),
        false,
        code,
    )

    /** 窗口指纹的结构材料：只有类名 / viewId / 边界，**不读文本**（见 [AutomationWindowDigest]）。 */
    private fun windowDigest(root: AccessibilityNodeInfo): String {
        val structure = ArrayList<String>()
        collectStructure(root, 0, intArrayOf(MAX_AUTOMATION_NODES), structure)
        return AutomationWindowDigest.of(root.packageName?.toString().orEmpty(), root.windowId, structure)
    }

    private fun collectStructure(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: IntArray,
        structure: MutableList<String>,
    ) {
        if (depth > MAX_AUTOMATION_DEPTH || budget[0] <= 0) return
        budget[0]--
        val rect = Rect().also(node::getBoundsInScreen)
        structure += AutomationWindowDigest.entry(
            className = node.className?.toString(),
            viewId = node.viewIdResourceName,
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
        )
        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) return
            val child = node.getChild(index) ?: continue
            collectStructure(child, depth + 1, budget, structure)
        }
    }

    /**
     * 改总开关：设置页（经桥接命令 `setAccessibilityAutomationRuntime`）的唯一入口。
     *
     * 状态真源在偏好文件里，这里读**落盘后**的结果再刷新缓存，避免出现「内存说开着、盘上还关着」。
     * 暂停与紧急停止**都不调 `disableSelf()`**：那会把用户在系统设置里开的无障碍服务一起关掉，
     * 连带停掉副屏节点树与悬浮球菜单项——关服务是另一件事，界面必须分开表达。
     * 关到不放行时顺手清掉设备桥那一道会话开关：否则暂停之后旧事件还会走完整个评估链才被拦。
     */
    internal fun applyAutomationRuntime(action: AutomationControlAction): AutomationRuntime {
        val next = AutomationControlStore.apply(this, action)
        automationRuntimeCache = next
        if (!AutomationControlPolicy.admits(next)) {
            automationEnabled = false
        }
        return next
    }

    /**
     * 读缓存，没有就第一次读盘。
     *
     * 事件回调上直接读 SharedPreferences 会在每次窗口变化时各来一次，所以缓存；
     * 缓存只由 [applyAutomationRuntime] 刷新，读到什么就是什么，不做任何推断。
     */
    private fun automationRuntime(): AutomationRuntime =
        automationRuntimeCache ?: AutomationControlStore.runtime(this).also { automationRuntimeCache = it }

    /** 当前运行态：读缓存，首次（或服务刚起来）读一次盘。 */
    internal fun currentAutomationRuntime(): AutomationRuntime = automationRuntime()

    /**
     * 当前任务台账的只读快照。
     *
     * 没有任务时 `taskId` 是空串（台账没有「空任务」这种对象），由桥接侧翻成 `null`；
     * 界面必须把「读不到」与「现在没有任务」分开显示。
     */
    internal fun currentAutomationTask(): AutomationTaskSnapshot = automationTaskLedger.snapshot()

    /** 取消当前任务：未收口的步骤记 `skipped` + `AUTOMATION_TASK_CANCELLED`，动作本身不再发出。 */
    internal fun cancelAutomationTask(): AutomationTaskSnapshot = synchronized(AutomationTaskInterruptionStore.lock) {
        cancelPendingConfirmation()
        val before = automationTaskLedger.snapshot()
        val result = automationTaskLedger.cancel()
        if (!AutomationTaskInterruptionStore.requiresReview(before)) AutomationTaskInterruptionStore(this).clear()
        result
    }

    /** 运行记录的只读快照：最新在前，`packageName` 为 null 表示所有包按时间合并。 */
    internal fun automationRunSnapshot(packageName: String?, limit: Int): List<AutomationRunRecord> =
        automationHistory.runs(packageName, limit)

    /** 拦截原因聚合的只读快照（计数降序）。 */
    internal fun automationBlockedSnapshot(packageName: String?, limit: Int): List<AutomationBlockedReason> =
        automationHistory.blocked(packageName, limit)

    /** 被容量丢弃的记录条数：界面据它如实说明「只保留最近 N 条」。 */
    internal fun automationDroppedCount(): Int = automationHistory.droppedCount

    /** 单个包名的记录条数上限（桥接回报给界面，不写死在前端）。 */
    internal fun automationRunLimit(): Int = automationHistory.limit

    /** 打开自动化评估这件事本身要留痕；detail 只带受控码，不带包名。 */
    private fun auditAutomationEnabled() {
        runCatching {
            PrivateAuditLog(this).record(
                AuditEvent.ACCESSIBILITY_CONFIG,
                AuditResult.SUCCEEDED,
                "AUTOMATION_EVENT_DRIVER_ENABLED",
            )
        }
    }

    /** 回报用户：弹一条短提示。绝不让提示本身影响执行结果（弹不出来就算了）。 */
    private fun notifyAutomation(message: String) {
        runCatching { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    /**
     * 读取当前窗口的界面树，并把它拷成纯 JVM 的 [AutomationNode]。
     *
     * 为什么非要拷贝：`AccessibilityNodeInfo` 的对象会失效（`refresh()` 返回 false），而且在后台线程上
     * 根本不是安全 API；匹配器与执行器的判定又必须能在 JVM 单测里跑（那里没有 Android 框架）。
     * 所以约定是：**服务侧负责把树拷成不可变快照，判定与计数全部用快照**；真正要执行动作时再用
     * [AndroidAutomationNodeBackend.resolveNode] 按路径重新读一次真实节点（届时会再做一次身份校验）。
     */
    private fun buildAutomationTree(root: AccessibilityNodeInfo): AutomationTreeSnapshot {
        val packageName = root.packageName?.toString().orEmpty()
        val budget = intArrayOf(MAX_AUTOMATION_NODES)
        val tree = copyAutomationNode(root, 0, budget)
        return AutomationTreeSnapshot(tree = tree, packageName = packageName, windowId = root.windowId)
    }

    /**
     * 递归拷贝节点（深度与节点数都给上限，超出就截断）。
     *
     * 截断的取舍：走在前面的节点是树的"上半部分"（标题、按钮通常在上面），截断只会丢掉深处的节点；
     * 一旦在某条分支上触顶，同一分支的更深处不再访问，避免用无限递归去读一个正在变化的树。
     */
    private fun copyAutomationNode(node: AccessibilityNodeInfo, depth: Int, budget: IntArray): AutomationNode? {
        if (depth > MAX_AUTOMATION_DEPTH || budget[0] <= 0) return null
        budget[0]--
        val rect = Rect().also(node::getBoundsInScreen)
        val children = ArrayList<AutomationNode>()
        val childCount = node.childCount
        for (index in 0 until childCount) {
            if (budget[0] <= 0) break
            val child = node.getChild(index) ?: continue
            children += copyAutomationNode(child, depth + 1, budget) ?: continue
        }
        return AutomationNode(
            className = node.className?.toString(),
            text = node.text?.toString(),
            viewId = node.viewIdResourceName,
            desc = node.contentDescription?.toString(),
            clickable = node.isClickable,
            enabled = node.isEnabled,
            editable = node.isEditable,
            bounds = AutomationBounds(rect.left, rect.top, rect.right, rect.bottom),
            children = children,
        )
    }

    /**
     * 把纯 JVM 的执行器接到真实的 `AccessibilityNodeInfo` 与手势上。
     *
     * 所有回调都在主线程（事件回调与排期回调都在主线程），所以这里不需要切线程；
     * 也正因为同线程，执行器那次 `resolveNode` 读到的节点几乎总是与判定时的同一个。
     */
    private inner class AndroidAutomationNodeBackend(
        private val packageName: String,
        private val windowId: Int,
    ) : AutomationNodeBackend {

        override fun resolveNode(path: List<Int>, bounds: AutomationBounds): AutomationNodeHandle? {
            val activeRoot = rootInActiveWindow ?: return null
            if (!AutomationWindowState.sameWindow(
                    packageName, windowId, activeRoot.packageName?.toString().orEmpty(), activeRoot.windowId,
                )
            ) return null
            var node: AccessibilityNodeInfo? = activeRoot
            for (index in path) {
                val current = node ?: return null
                node = current.getChild(index) ?: return null
            }
            val resolved = node ?: return null
            return AutomationNodeHandle(resolved, snapshotOf(resolved))
        }

        override fun clickNode(node: Any): BackendOutcome {
            val info = node as? AccessibilityNodeInfo
                ?: return BackendOutcome.Refused("AUTOMATION_NODE_INVALID", "节点对象类型不对")
            if (!info.isClickable) {
                return BackendOutcome.Refused("AUTOMATION_NODE_NOT_CLICKABLE", "节点 clickable=false")
            }
            val performed = runCatching { info.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            if (!performed) {
                return BackendOutcome.Refused(
                    "AUTOMATION_NODE_ACTION_REFUSED",
                    "ACTION_CLICK 返回 false（节点已失效，或应用不在这个节点上处理点击）",
                )
            }
            return BackendOutcome.Done
        }

        override fun clickClickableAncestor(node: Any): BackendOutcome {
            val start = node as? AccessibilityNodeInfo
                ?: return BackendOutcome.Refused("AUTOMATION_NODE_INVALID", "节点对象类型不对")
            var parent = runCatching { start.parent }.getOrNull()
            var depth = 0
            while (parent != null && depth < MAX_ANCESTOR_DEPTH) {
                val current = parent
                if (current.isClickable) {
                    val performed = runCatching { current.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    if (performed) return BackendOutcome.Done
                }
                parent = runCatching { current.parent }.getOrNull()
                depth++
            }
            return BackendOutcome.Refused(
                "AUTOMATION_ANCESTOR_MISSING",
                "向上 $MAX_ANCESTOR_DEPTH 层没有可点击的祖先节点，或可点击的祖先都拒绝了 ACTION_CLICK",
            )
        }

        override fun clickCenter(bounds: AutomationBounds): BackendOutcome {
            if (bounds.width <= 0 || bounds.height <= 0) {
                return BackendOutcome.Refused("AUTOMATION_BOUNDS_EMPTY", "命中节点没有可见区域（宽高为 0），无法派发点击")
            }
            val path = Path().apply {
                moveTo(bounds.centerX.toFloat(), bounds.centerY.toFloat())
            }
            return dispatch(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS))
                    .build(),
            )
        }

        override fun longClickNode(node: Any): BackendOutcome {
            val info = node as? AccessibilityNodeInfo
                ?: return BackendOutcome.Refused("AUTOMATION_NODE_INVALID", "节点对象类型不对")
            val rect = Rect().also(info::getBoundsInScreen)
            if (rect.isEmpty) {
                return BackendOutcome.Refused("AUTOMATION_BOUNDS_EMPTY", "命中节点没有可见区域，无法派发长按")
            }
            // 优先节点语义动作；平台拒绝时才回退到坐标手势。
            if (runCatching { info.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }.getOrDefault(false)) {
                return BackendOutcome.Done
            }
            val path = Path().apply {
                moveTo(rect.exactCenterX(), rect.exactCenterY())
            }
            return dispatch(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, LONG_PRESS_DURATION_MS))
                    .build(),
            )
        }

        override fun pressBack(): BackendOutcome {
            val performed = runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)
            if (!performed) {
                return BackendOutcome.Refused("AUTOMATION_GLOBAL_ACTION_REFUSED", "GLOBAL_ACTION_BACK 返回 false")
            }
            return BackendOutcome.Done
        }

        override fun swipe(direction: String, durationMs: Int): BackendOutcome {
            val screen = rootInActiveWindow?.let { Rect().also(it::getBoundsInScreen) } ?: Rect()
            val metrics = resources.displayMetrics
            val width = if (screen.width() > 0) screen.width() else metrics.widthPixels
            val height = if (screen.height() > 0) screen.height() else metrics.heightPixels
            if (width <= 0 || height <= 0) {
                return BackendOutcome.Refused("AUTOMATION_BOUNDS_EMPTY", "当前窗口没有可用的屏幕区域，无法滑动")
            }
            val left = screen.left
            val top = screen.top
            val insetX = (width * SWIPE_INSET_RATIO).toInt().coerceAtLeast(1)
            val insetY = (height * SWIPE_INSET_RATIO).toInt().coerceAtLeast(1)
            val centerX = left + width / 2f
            val centerY = top + height / 2f
            val path = Path()
            // direction 是**手指移动方向**：`up` = 手指从下往上滑（内容向上滚动）。
            when (direction) {
                "up" -> {
                    path.moveTo(centerX, (top + height - insetY).toFloat())
                    path.lineTo(centerX, (top + insetY).toFloat())
                }
                "down" -> {
                    path.moveTo(centerX, (top + insetY).toFloat())
                    path.lineTo(centerX, (top + height - insetY).toFloat())
                }
                "left" -> {
                    path.moveTo((left + width - insetX).toFloat(), centerY)
                    path.lineTo((left + insetX).toFloat(), centerY)
                }
                "right" -> {
                    path.moveTo((left + insetX).toFloat(), centerY)
                    path.lineTo((left + width - insetX).toFloat(), centerY)
                }
                else -> return BackendOutcome.Refused("AUTOMATION_SWIPE_DIRECTION_INVALID", "不支持的滑动方向：$direction")
            }
            val duration = durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
            return dispatch(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, duration.toLong()))
                    .build(),
            )
        }

        override fun sendKey(keyCode: Int): BackendOutcome {
            val name = AutomationKeyRouting.globalActionName(keyCode)
                ?: return BackendOutcome.Refused("AUTOMATION_KEY_UNROUTABLE", "按键码 $keyCode 没有对应的无障碍全局动作")
            val dpadReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val action = when (name) {
                AutomationKeyRouting.BACK -> GLOBAL_ACTION_BACK
                AutomationKeyRouting.DPAD_UP -> if (dpadReady) GLOBAL_ACTION_DPAD_UP else -1
                AutomationKeyRouting.DPAD_DOWN -> if (dpadReady) GLOBAL_ACTION_DPAD_DOWN else -1
                AutomationKeyRouting.DPAD_LEFT -> if (dpadReady) GLOBAL_ACTION_DPAD_LEFT else -1
                AutomationKeyRouting.DPAD_RIGHT -> if (dpadReady) GLOBAL_ACTION_DPAD_RIGHT else -1
                AutomationKeyRouting.DPAD_CENTER -> if (dpadReady) GLOBAL_ACTION_DPAD_CENTER else -1
                else -> -1
            }
            if (action < 0) {
                return BackendOutcome.Refused(
                    "AUTOMATION_KEY_UNAVAILABLE",
                    "按键 $name 需要 Android 13 及以上（当前 API ${Build.VERSION.SDK_INT}）",
                )
            }
            val performed = runCatching { performGlobalAction(action) }.getOrDefault(false)
            if (!performed) {
                return BackendOutcome.Refused("AUTOMATION_KEY_REFUSED", "按键 $name 的全局动作返回 false")
            }
            return BackendOutcome.Done
        }

        override fun launch(component: String?, uri: String?): BackendOutcome {
            val service = this@DeepSeekAccessibilityService
            val intent = try {
                when {
                    // 两个都给时 uri 优先：它比「包名/类名」更明确（能直接落到某个页面或商店详情页）。
                    !uri.isNullOrEmpty() -> Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                    !component.isNullOrEmpty() -> {
                        val target = ComponentName.unflattenFromString(component)
                            ?: return BackendOutcome.Refused("AUTOMATION_LAUNCH_TARGET_INVALID", "component 不合法")
                        val className = target.className
                        val expanded = if (className.startsWith(".")) {
                            ComponentName(target.packageName, target.packageName + className)
                        } else {
                            target
                        }
                        Intent().setComponent(expanded)
                    }
                    else -> return BackendOutcome.Refused("AUTOMATION_LAUNCH_TARGET_MISSING", "launch 动作缺少 component 与 uri")
                }
            } catch (error: Throwable) {
                return BackendOutcome.Refused("AUTOMATION_LAUNCH_TARGET_INVALID", "启动目标不合法：${error.javaClass.simpleName}")
            }
            // 安全校验实际接收应用，并绑定组件，防止默认处理程序变化后绕过白名单。
            val resolved = intent.resolveActivity(service.packageManager)
                ?: return BackendOutcome.Refused("AUTOMATION_LAUNCH_TARGET_INVALID", "无法解析启动目标")
            if (!AccessibilityAutomationStore.packageAllowed(service, resolved.packageName)) {
                return BackendOutcome.Refused(AutomationGateCodes.PACKAGE_NOT_ALLOWED, "启动目标不在自动化白名单内")
            }
            intent.component = resolved
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                service.startActivity(intent)
                BackendOutcome.Done
            } catch (error: Throwable) {
                BackendOutcome.Refused("AUTOMATION_LAUNCH_FAILED", "启动失败：${error.javaClass.simpleName}")
            }
        }

        /** 手势派发：`dispatchGesture` 返回 false 就说明这条路走不通（最常见的原因是服务没有声明手势能力）。 */
        private fun dispatch(gesture: GestureDescription): BackendOutcome {
            val token = automationRuleGesture.begin()
                ?: return BackendOutcome.Refused("AUTOMATION_GESTURE_BUSY", "上一条规则手势尚未结束")
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { automationRuleGesture.finish(token) }
                override fun onCancelled(gestureDescription: GestureDescription?) { automationRuleGesture.finish(token) }
            }
            val dispatched = runCatching { dispatchGesture(gesture, callback, mainHandler) }.getOrDefault(false)
            if (!dispatched) {
                automationRuleGesture.finish(token)
                return BackendOutcome.Refused(
                    "AUTOMATION_GESTURE_UNAVAILABLE",
                    "dispatchGesture 返回 false（服务当前声明里没有 canPerformGestures 能力，或系统拒绝了这次手势）",
                )
            }
            return BackendOutcome.Done
        }

        /** 执行时的节点快照：文本传**原始值**，归一化只在执行器的身份计算里做一次。 */
        private fun snapshotOf(node: AccessibilityNodeInfo): AutomationNodeSnapshot {
            val rect = Rect().also(node::getBoundsInScreen)
            return AutomationNodeSnapshot(
                className = node.className?.toString(),
                text = node.text?.toString(),
                viewId = node.viewIdResourceName,
                clickable = node.isClickable,
                bounds = AutomationBounds(rect.left, rect.top, rect.right, rect.bottom),
            )
        }
    }

    private fun failure(code: String, text: String): DeviceCommandResult = DeviceCommandResult(false, 1, text, false, code)

    data class DragPickTarget(
        val packageName: String,
        val targetKind: String, // "image" | "link" | "text"
        val mergedContext: String,
        val bestHitText: String,
        val extractedUrl: String? = null,
        val linkTitle: String? = null,
        val imageBounds: android.graphics.Rect? = null,
    )

    companion object {
        internal const val ACTION_INTERVAL_MS = 350L
        /** 动作触发的事件在此时间内视为目标应用的正常回执，不判作外部抢占。 */
        private const val TASK_ACTION_EVENT_GRACE_MS = 5_000L
        private const val MAX_TREE_NODES = 120
        private const val MAX_TREE_DEPTH = 24
        private const val MAX_SENSITIVE_SCAN_NODES = 320
        private const val MAX_READ_SCAN_NODES = 2048
        private const val READ_SCAN_TIMEOUT_MS = 1800L
        private const val MAX_TEXT_CHARS = 80
        private const val CONFIRMATION_TIMEOUT_MS = 30L
        private val CONFIRMATION_CANCEL_CODES = setOf(
            "ACCESSIBILITY_CONFIRM_REJECTED",
            "ACCESSIBILITY_CONFIRM_CANCELLED",
            "ACCESSIBILITY_CONFIRM_TIMEOUT",
            "ACCESSIBILITY_ACTION_CANCELLED",
            "ACCESSIBILITY_ACTION_TIMEOUT",
        )
        private val serviceRef = AtomicReference<DeepSeekAccessibilityService?>(null)

        /** 兼容旧调用：返回 (packageName, mergedContext)。 */
        fun extractContextAt(screenX: Int, screenY: Int): Pair<String, String>? =
            extractDragTargetAt(screenX, screenY)?.let { it.packageName to it.mergedContext }

        /**
         * 拖宠即问增强拾取（Drag-to-Ask v2）：
         * 1. 拖到图片上：精确定位 ImageView / PhotoView / DraweeView 等媒体节点的完整屏幕边界 [imageBounds]，供后续边到边提取整张完整图片；
         * 2. 拖到链接/链接卡片/浏览器网页上：深度提取节点、卡片父容器、浏览器地址栏与剪贴板中的完整链接与标题；
         * 3. 拖到普通文字上：提取指中段落与周边上下文。
         */
        fun extractDragTargetAt(screenX: Int, screenY: Int): DragPickTarget? = runCatching {
            val svc = serviceRef.get() ?: return null
            val dm = svc.resources.displayMetrics
            val screenArea = dm.widthPixels.toLong() * dm.heightPixels.toLong()
            fun isIgnoredPkg(pkg: String): Boolean =
                pkg.isBlank() || pkg == svc.packageName || pkg.contains("launcher", true) ||
                    pkg.contains("inputmethod", true) || pkg == "com.android.systemui"

            val appRoot: AccessibilityNodeInfo? = runCatching {
                svc.windows.orEmpty()
                    .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                    .sortedByDescending { it.layer }
                    .firstNotNullOfOrNull { w ->
                        val r = w.root ?: return@firstNotNullOfOrNull null
                        val p = r.packageName?.toString().orEmpty()
                        if (isIgnoredPkg(p)) null else r
                    }
            }.getOrNull() ?: svc.rootInActiveWindow?.takeIf { !isIgnoredPkg(it.packageName?.toString().orEmpty()) }

            val root = appRoot ?: return null
            val pkg = root.packageName?.toString().orEmpty()
            var bestHit = ""
            var bestNode: AccessibilityNodeInfo? = null
            var bestArea = Long.MAX_VALUE
            var bestImageBounds: android.graphics.Rect? = null
            var bestImageArea = Long.MAX_VALUE
            val nearby = LinkedHashSet<String>()
            val onScreenUrls = LinkedHashSet<String>()
            val clipboardUrls = LinkedHashSet<String>()

            val fullUrlRegex = Regex("""https?://[^\s一-龥"'<>]+""", RegexOption.IGNORE_CASE)
            val bareDomainRegex = Regex(
                """(?i)\b((?:www\.|mp\.weixin\.qq\.com|xhslink\.com|www\.xiaohongshu\.com|xiaohongshu\.com|b23\.tv|www\.bilibili\.com|bilibili\.com|v\.douyin\.com|www\.douyin\.com|zhuanlan\.zhihu\.com|www\.zhihu\.com|m\.weibo\.cn|weibo\.com|github\.com|m\.tb\.cn|item\.jd\.com)/[^\s一-龥"'<>]+)""",
            )
            val bvRegex = Regex("""\b(BV1[0-9A-Za-z]{9})\b""")
            val rect = android.graphics.Rect()
            var visited = 0

            fun normalizeAndCollectUrls(text: String, target: MutableSet<String>) {
                if (text.isBlank()) return
                fullUrlRegex.findAll(text).forEach { m ->
                    if (target.size < 4) target.add(m.value.trimEnd('.', ',', ')', ']', ';').take(320))
                }
                bareDomainRegex.findAll(text).forEach { m ->
                    val raw = m.groupValues[1].trimEnd('.', ',', ')', ']', ';')
                    if (raw.isNotEmpty() && target.none { it.contains(raw, ignoreCase = true) } && target.size < 4) {
                        target.add("https://$raw".take(320))
                    }
                }
                bvRegex.findAll(text).forEach { m ->
                    val bv = m.groupValues[1]
                    val url = "https://www.bilibili.com/video/$bv"
                    if (target.none { it.contains(bv) } && target.size < 4) target.add(url)
                }
            }

            fun isImageLikeClass(cls: String): Boolean {
                val c = cls.lowercase()
                return c.contains("imageview") || c.contains("photoview") || c.contains("draweeview") ||
                    c.contains("subsamplingscaleimageview") || c.contains("picture") || c.contains("media") ||
                    c.contains("textureview") || c.contains("surfaceview") || c.contains("playerview") ||
                    c.contains("videoview") || c.endsWith(".image")
            }

            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 38 || visited > 750) return
                visited++
                val cls = node.className?.toString().orEmpty()
                val resId = node.viewIdResourceName?.lowercase().orEmpty()
                val txt = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) node.hintText?.toString()?.trim().orEmpty() else ""
                val tooltip = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) node.tooltipText?.toString()?.trim().orEmpty() else ""

                // 检测浏览器/内置 WebView 地址栏 URL
                if (resId.contains("url_bar") || resId.contains("location_bar") || resId.contains("address") || resId.contains("search_box_text")) {
                    normalizeAndCollectUrls(txt, onScreenUrls)
                }

                val label = when {
                    txt.length >= 2 && desc.length >= 2 && txt != desc -> "$txt（$desc）"
                    txt.length >= 2 -> txt
                    desc.length >= 2 -> desc
                    tooltip.length >= 2 -> tooltip
                    else -> ""
                }
                if (label.isNotEmpty()) normalizeAndCollectUrls(label, onScreenUrls)
                if (hint.isNotEmpty()) normalizeAndCollectUrls(hint, onScreenUrls)

                node.getBoundsInScreen(rect)
                if (!rect.isEmpty && rect.contains(screenX, screenY)) {
                    val w = rect.width()
                    val h = rect.height()
                    val area = w.toLong() * h.toLong()
                    // 精确捕捉落点命中的完整图片/媒体节点边界（支持全屏看图器、WebView/自定义图容器与 resId 识别）
                    val explicitImageClass = isImageLikeClass(cls)
                    val imageResIdHint = txt.isEmpty() && (
                        resId.contains("image") || resId.contains("img") || resId.contains("photo") ||
                            resId.contains("pic") || resId.contains("cover") || resId.contains("poster") ||
                            resId.contains("gallery") || resId.contains("media") || resId.contains("video")
                        )
                    val imageDescHint = txt.isEmpty() && (
                        desc.contains("图片") || desc.contains("照片") || desc.contains("视频") ||
                            desc.contains("photo", true) || desc.contains("image", true) || desc.contains("picture", true)
                        )
                    val looksLikePhoto = explicitImageClass || imageResIdHint || imageDescHint
                    val maxAllowedArea = if (explicitImageClass || imageDescHint) screenArea else (screenArea * 0.94).toLong()
                    val plausibleMediaRect = w >= 100 && h >= 100 && area <= maxAllowedArea
                    if (plausibleMediaRect && looksLikePhoto && area in 1L..bestImageArea) {
                        bestImageArea = area
                        bestImageBounds = android.graphics.Rect(rect)
                    }
                    if (label.isNotEmpty() && area in 1L..bestArea) {
                        bestArea = area
                        bestHit = label.take(360)
                        bestNode = node
                    }
                } else if (!rect.isEmpty && label.isNotEmpty() && nearby.size < 14) {
                    val dx = (rect.centerX() - screenX).toLong()
                    val dy = (rect.centerY() - screenY).toLong()
                    if (dx * dx + dy * dy <= 420L * 420L) {
                        nearby.add(label.take(180))
                    }
                }

                for (i in 0 until node.childCount) {
                    walk(node.getChild(i), depth + 1)
                }
            }
            walk(root, 0)

            // 向上追溯 3~4 层卡片容器，收齐微信链接卡片/小红书笔记卡片的标题、摘要与链接
            val cardTexts = LinkedHashSet<String>()
            var ancestor = bestNode?.parent
            var up = 0
            while (ancestor != null && up < 4) {
                val pRect = android.graphics.Rect()
                ancestor.getBoundsInScreen(pRect)
                if (pRect.height() in 60..980 && pRect.width() >= 180) {
                    fun collectCard(n: AccessibilityNodeInfo?, d: Int) {
                        if (n == null || d > 6 || cardTexts.size >= 10) return
                        val t1 = n.text?.toString()?.trim().orEmpty()
                        val d1 = n.contentDescription?.toString()?.trim().orEmpty()
                        val s1 = t1.ifBlank { d1 }
                        if (s1.length >= 2) {
                            normalizeAndCollectUrls(s1, onScreenUrls)
                            cardTexts.add(s1.take(220))
                        }
                        for (ci in 0 until n.childCount) collectCard(n.getChild(ci), d + 1)
                    }
                    collectCard(ancestor, 0)
                    if (cardTexts.size >= 2) break
                }
                ancestor = ancestor.parent
                up++
            }

            // 仅在屏幕上未直接提取到 URL 时，检查剪贴板近期链接作为辅助来源
            runCatching {
                val cm = svc.getSystemService(android.content.ClipboardManager::class.java)
                val clipTxt = cm?.primaryClip?.getItemAt(0)?.coerceToText(svc)?.toString().orEmpty()
                if (clipTxt.isNotBlank()) normalizeAndCollectUrls(clipTxt, clipboardUrls)
            }

            val primaryUrl = onScreenUrls.firstOrNull() ?: clipboardUrls.firstOrNull()
            val allUrls = LinkedHashSet<String>().apply {
                addAll(onScreenUrls)
                if (isEmpty()) addAll(clipboardUrls)
            }
            val linkCardCue = cardTexts.size >= 2 && (
                bestHit.contains("链接") || bestHit.contains("公众号") || bestHit.contains("小程序") ||
                    cardTexts.any { it.contains("小红书") || it.contains("微信公众号") || it.contains("哔哩哔哩") || it.contains("知乎") || it.contains("阅读") }
                )

            val hitLooksLikeDirectLink = bestHit.contains("http", ignoreCase = true) ||
                bestHit.contains("链接") || bestHit.contains("公众号") || bestHit.contains("小程序")
            val targetKind = when {
                bestImageBounds != null && !hitLooksLikeDirectLink -> "image"
                onScreenUrls.isNotEmpty() || linkCardCue -> "link"
                bestImageBounds != null -> "image"
                primaryUrl != null && bestHit.isEmpty() -> "link"
                else -> "text"
            }

            val linkTitle = if (targetKind == "link") {
                cardTexts.firstOrNull { !it.startsWith("http", ignoreCase = true) && it.length in 3..80 }
                    ?: bestHit.takeIf { !it.startsWith("http", ignoreCase = true) }?.take(60)
            } else null

            val merged = buildString {
                if (cardTexts.size >= 2) {
                    append("【卡片完整内容】").append(cardTexts.joinToString(" | ").take(520))
                } else if (bestHit.isNotEmpty()) {
                    append("【指中内容】").append(bestHit)
                }
                if (allUrls.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("【识别链接】").append(allUrls.joinToString(" "))
                }
                val extras = nearby.filter { it != bestHit }.take(8)
                if (extras.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("【周边上下文】").append(extras.joinToString(" | "))
                }
            }.trim().take(900)

            if (merged.isEmpty() && bestImageBounds == null && primaryUrl == null) {
                null
            } else {
                DragPickTarget(
                    packageName = pkg,
                    targetKind = targetKind,
                    mergedContext = merged,
                    bestHitText = bestHit.ifBlank { linkTitle.orEmpty() },
                    extractedUrl = primaryUrl,
                    linkTitle = linkTitle,
                    imageBounds = bestImageBounds,
                )
            }
        }.getOrNull()

        /**
         * 拖宠即问视觉捕获（v2 完整图片边到边提取）：
         * - 若无障碍已精确定位图片节点边界 [exactBounds]，则直接按该节点真实坐标边到边裁剪**完整原图区域**（最高保留 1600px 长边，不再只截一小块）；
         * - 否则截取宽幅完整视口画面（最高保留 1280px 长边）。
         */
        fun captureVisualAt(
            screenX: Int,
            screenY: Int,
            exactBounds: android.graphics.Rect? = null,
            retryAttempt: Int = 0,
            onResult: (android.graphics.Bitmap?) -> Unit,
        ) {
            val svc = serviceRef.get()
            if (svc == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
                onResult(null)
                return
            }
            runCatching {
                svc.takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    svc.mainExecutor,
                    object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                            val bmp = runCatching {
                                val hb = screenshot.hardwareBuffer
                                val cs = screenshot.colorSpace
                                val hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, cs)
                                val soft = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                hw?.recycle()
                                hb.close()
                                if (soft == null) return@runCatching null
                                val fullW = soft.width
                                val fullH = soft.height

                                val cropped = if (exactBounds != null && !exactBounds.isEmpty) {
                                    val left = exactBounds.left.coerceIn(0, (fullW - 2).coerceAtLeast(0))
                                    val top = exactBounds.top.coerceIn(0, (fullH - 2).coerceAtLeast(0))
                                    val right = exactBounds.right.coerceIn(left + 1, fullW)
                                    val bottom = exactBounds.bottom.coerceIn(top + 1, fullH)
                                    val cw = right - left
                                    val ch = bottom - top
                                    if (cw >= 80 && ch >= 80) {
                                        android.graphics.Bitmap.createBitmap(soft, left, top, cw, ch)
                                    } else {
                                        soft
                                    }
                                } else {
                                    val cropH = minOf(fullH, (fullW * 1.35f).toInt().coerceAtLeast(480))
                                    val top = (screenY - cropH / 2).coerceIn(0, (fullH - cropH).coerceAtLeast(0))
                                    android.graphics.Bitmap.createBitmap(soft, 0, top, fullW, cropH)
                                }
                                if (cropped !== soft) soft.recycle()

                                val maxDim = if (exactBounds != null) 1600 else 1280
                                val longest = maxOf(cropped.width, cropped.height)
                                if (longest > maxDim) {
                                    val ratio = maxDim.toFloat() / longest.toFloat()
                                    val sw = (cropped.width * ratio).toInt().coerceAtLeast(1)
                                    val sh = (cropped.height * ratio).toInt().coerceAtLeast(1)
                                    val scaled = android.graphics.Bitmap.createScaledBitmap(cropped, sw, sh, true)
                                    if (scaled !== cropped) cropped.recycle()
                                    scaled
                                } else {
                                    cropped
                                }
                            }.getOrNull()
                            onResult(bmp)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (retryAttempt == 0) {
                                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                    { captureVisualAt(screenX, screenY, exactBounds, retryAttempt = 1, onResult = onResult) },
                                    420L,
                                )
                            } else {
                                onResult(null)
                            }
                        }
                    },
                )
            }.onFailure { onResult(null) }
        }

        fun replayMacroStep(resourceId: String, text: String, contentDesc: String, rx: Float, ry: Float): Boolean {
            val svc = serviceRef.get() ?: return false
            val root = svc.rootInActiveWindow
            if (root != null) {
                fun clickNode(node: AccessibilityNodeInfo?): Boolean {
                    var cur = node
                    var depth = 0
                    while (cur != null && depth < 6) {
                        if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        cur = cur.parent
                        depth++
                    }
                    return false
                }
                if (resourceId.isNotBlank()) {
                    val hits = runCatching { root.findAccessibilityNodeInfosByViewId(resourceId) }.getOrNull().orEmpty()
                    if (hits.any { clickNode(it) }) return true
                }
                val label = text.ifBlank { contentDesc }
                if (label.isNotBlank()) {
                    val hits = runCatching { root.findAccessibilityNodeInfosByText(label) }.getOrNull().orEmpty()
                    if (hits.any { clickNode(it) }) return true
                }
            }
            // 第 3 层兜底：按归一化比例做短按手势
            val dm = svc.resources.displayMetrics
            val x = (rx * dm.widthPixels).coerceIn(4f, (dm.widthPixels - 4).coerceAtLeast(4).toFloat())
            val y = (ry * dm.heightPixels).coerceIn(4f, (dm.heightPixels - 4).coerceAtLeast(4).toFloat())
            val path = android.graphics.Path().apply { moveTo(x, y) }
            val gesture = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 60L))
                .build()
            return runCatching { svc.dispatchGesture(gesture, null, null) }.getOrDefault(false)
        }

        /** 事件评估里界面树拷贝的节点上限（比只读快照的 MAX_TREE_NODES 大一些，但仍是硬上限）。 */
        private const val MAX_AUTOMATION_NODES = 400

        /** 事件评估里界面树拷贝的深度上限。 */
        private const val MAX_AUTOMATION_DEPTH = 24

        /** `clickCenter` 降级链向上找可点击祖先的最大层数。 */
        private const val MAX_ANCESTOR_DEPTH = 8

        /** 一次点击手势的按压时长（毫秒）。 */
        private const val TAP_DURATION_MS = 50L

        /** 长按手势的按压时长（毫秒）：低于系统长按阈值（约 500 毫秒）不会被识别成长按。 */
        private const val LONG_PRESS_DURATION_MS = 600L

        /** 滑动手势时长下限（毫秒）：与规则模型里 swipe 允许的 100..2000 对齐。 */
        private const val MIN_SWIPE_DURATION_MS = 100

        /** 滑动手势时长上限（毫秒）：与规则模型里 swipe 允许的 100..2000 对齐。 */
        private const val MAX_SWIPE_DURATION_MS = 2_000

        /** 滑动起止点距屏幕边缘的比例：避免从边缘起手被系统手势区吃掉。 */
        private const val SWIPE_INSET_RATIO = 0.1f

        fun current(): DeepSeekAccessibilityService? = serviceRef.get()
    }

    private enum class ConfirmationOutcome { APPROVED, REJECTED, TIMEOUT, CANCELLED }

    private class PendingConfirmation(
        val request: AccessibilityAutomationPolicy.ActionRequest,
        val label: String,
    ) {
        val latch = OpenCountDownLatch()
        val approved = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        var windowManager: WindowManager? = null
        var panel: View? = null
    }

    /** CountDownLatch 没有公开判断是否已完成，这个包装避免重复点击改变审批结果。 */
    private class OpenCountDownLatch {
        private val delegate = CountDownLatch(1)
        private val open = AtomicBoolean(true)
        fun await(timeout: Long, unit: TimeUnit): Boolean = delegate.await(timeout, unit)
        fun countDownIfOpen(): Boolean = open.compareAndSet(true, false).also { if (it) delegate.countDown() }
    }
}
