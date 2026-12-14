package io.deepseekharness.mobile

import io.deepseekharness.mobile.overlay.PetAction
import io.deepseekharness.mobile.overlay.PetActing
import io.deepseekharness.mobile.companion.ContextFollowupEvents
import io.deepseekharness.mobile.companion.PetContextFollowup
import io.deepseekharness.mobile.companion.PetInitiative
import io.deepseekharness.mobile.companion.CompanionProactiveChatPolicy
import io.deepseekharness.mobile.companion.CompanionMemoryStore
import io.deepseekharness.mobile.companion.CompanionBubbleChatPolicy
import io.deepseekharness.mobile.companion.configuredUnderstandingModel
import io.deepseekharness.mobile.companion.WorkerDashboardStore
import io.deepseekharness.mobile.companion.WhaleDirectCaptureActivity
import io.deepseekharness.mobile.companion.WhaleMemoryShareActivity
import io.deepseekharness.mobile.companion.WhaleScreenConsentActivity
import io.deepseekharness.mobile.companion.PetActionMenu
import android.annotation.SuppressLint
import android.Manifest
import android.net.Uri
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.deepseekharness.mobile.accessibility.DeepSeekAccessibilityService
import io.deepseekharness.mobile.overlay.OverlayBallPolicy
import io.deepseekharness.mobile.overlay.OverlayBallPreferences
import io.deepseekharness.mobile.overlay.OverlayBallSecondaryPolicy
import io.deepseekharness.mobile.overlay.OverlayConversationSizePolicy
import io.deepseekharness.mobile.runtime.diagnostics.DiagnosticEvent
import io.deepseekharness.mobile.runtime.diagnostics.DiagnosticLevel
import io.deepseekharness.mobile.runtime.diagnostics.DiagnosticLog
import io.deepseekharness.mobile.runtime.RuntimeStore
import io.deepseekharness.mobile.runtime.RuntimeHost
import io.deepseekharness.mobile.runtime.HarnessAccess
import io.deepseekharness.mobile.virtualscreen.VirtualScreenService
import io.deepseekharness.mobile.companion.CompanionStore
import java.util.UUID

/**
 * 悬浮球前台服务。
 *
 * 职责边界：
 *  - 显示可拖动的球；短按直接展开同源 Harness 悬浮对话，
 *    长按展开二级球（对话 / 副屏 / 回到应用 / 隐藏球 / 关闭无障碍）；
 *  - 不执行 Shell 命令，也不连接 Shizuku；小窗仅在已授权会话存活时使用内存中的一次性凭据；
 *  - 通知内容固定，不含 URL、端口、密码、终端输出或其他用户数据；
 *  - 明确不承诺常驻：Android 与厂商系统的内存回收、强制停止、电池与后台策略
 *    仍然可以随时结束本进程，球会随进程一起消失。
 *
 * 与 [HarnessKeepAliveService] 分开：两者启动条件互不相干，合并会让用户无法只选其一。
 */
class OverlayBallService : Service() {
    /** 服务侧自有实例：不依赖插件是否存活，服务启停本身也要进诊断时间线。 */
    private val diagnostics by lazy { DiagnosticLog(this) }
    private val preferences by lazy { OverlayBallPreferences.from(this) }

    private lateinit var windowManager: WindowManager
    private var ballView: View? = null
    private var companionFrame: Runnable? = null
    private var companionFrameCount = 0L
    private var lastCompanionFrameAt = 0L
    private var petDrawable: io.deepseekharness.mobile.overlay.CompanionPetDrawable? = null
    private val petActing = PetActing()
    private val petPlayback = io.deepseekharness.mobile.overlay.PetPlayback(
        io.deepseekharness.mobile.overlay.PetCels.clips, io.deepseekharness.mobile.overlay.PetCels.exits)
    private val controlListener: (DeviceControlState.Snapshot) -> Unit = {
        hintHandler.post { if (!avatarDestroyed) refreshControlPose() }
    }
    private val tokenListener: (io.deepseekharness.mobile.companion.WhaleTokenMeter.Snapshot) -> Unit = { snap ->
        hintHandler.post { if (!avatarDestroyed) updateTokenBar(snap) }
    }
    private fun updateTokenBar(snap: io.deepseekharness.mobile.companion.WhaleTokenMeter.Snapshot) {
        val root = ballView ?: return
        val pill = root.findViewById<android.view.View>(R.id.companion_token_pill) ?: return
        val label = root.findViewById<TextView>(R.id.companion_token_label) ?: return
        val track = root.findViewById<android.view.View>(R.id.companion_token_track) ?: return
        val fill = root.findViewById<android.view.View>(R.id.companion_token_fill) ?: return
        val glint = root.findViewById<android.view.View>(R.id.companion_token_glint)
        val dp = resources.displayMetrics.density
        val (borderColor, fillStart, fillEnd, trackBg) = when {
            snap.progress >= 0.85f -> intArrayOf(
                android.graphics.Color.rgb(255, 168, 194),
                android.graphics.Color.rgb(255, 148, 180),
                android.graphics.Color.rgb(255, 110, 146),
                android.graphics.Color.argb(66, 255, 142, 174),
            )
            snap.progress >= 0.60f -> intArrayOf(
                android.graphics.Color.rgb(255, 206, 142),
                android.graphics.Color.rgb(255, 184, 108),
                android.graphics.Color.rgb(255, 218, 122),
                android.graphics.Color.argb(62, 255, 182, 104),
            )
            else -> intArrayOf(
                android.graphics.Color.rgb(142, 214, 252),
                android.graphics.Color.rgb(104, 196, 255),
                android.graphics.Color.rgb(112, 234, 206),
                android.graphics.Color.argb(58, 104, 196, 248),
            )
        }
        // 奶霜蓝白渐变小胶囊，配柔粉/海蓝描边与立体轻阴影
        pill.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                android.graphics.Color.argb(246, 255, 253, 250),
                android.graphics.Color.argb(242, 238, 249, 255),
            ),
        ).apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setStroke((1.5f * dp).toInt().coerceAtLeast(1), borderColor)
        }
        pill.elevation = 3f * dp
        track.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(trackBg)
            setStroke((0.6f * dp).toInt().coerceAtLeast(1), android.graphics.Color.argb(140, 255, 255, 255))
        }
        fill.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(fillStart, fillEnd),
        ).apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 999f
        }
        glint?.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(android.graphics.Color.argb(210, 255, 255, 255))
        }
        val nextLabel = io.deepseekharness.mobile.companion.WhaleTokenMeter.compactLabelWithMetrics(this, snap)
        val changed = label.text?.toString() != nextLabel
        label.text = nextLabel
        if (changed && companionMotionEnabled()) {
            pill.animate().cancel()
            pill.animate()
                .scaleX(1.08f).scaleY(1.08f)
                .setDuration(120L)
                .withEndAction {
                    pill.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.2f))
                        .start()
                }
                .start()
        }
        track.post {
            val totalW = track.width.takeIf { it > 0 } ?: (54 * dp).toInt()
            val minW = (8 * dp).toInt()
            val targetW = (totalW * snap.progress).toInt().coerceIn(minW, totalW)
            val lp = fill.layoutParams
            val startW = lp.width.takeIf { it > 0 } ?: minW
            if (startW != targetW) {
                if (companionMotionEnabled()) {
                    android.animation.ValueAnimator.ofInt(startW, targetW).apply {
                        duration = 320L
                        interpolator = android.view.animation.DecelerateInterpolator()
                        addUpdateListener { anim ->
                            val w = anim.animatedValue as Int
                            fill.layoutParams = fill.layoutParams.apply { width = w }
                        }
                        start()
                    }
                } else {
                    lp.width = targetW
                    fill.layoutParams = lp
                }
            }
        }
    }

    /** 轻点鲸鱼娘时的果冻弹性按压反馈（仅在开启动效时播放）。 */
    private fun playPetJellyBounce(root: View) {
        if (!companionMotionEnabled()) return
        val avatar = root.findViewById<View>(R.id.companion_avatar) ?: return
        avatar.pivotX = avatar.width * 0.5f
        avatar.pivotY = avatar.height * 0.88f
        avatar.animate().cancel()
        avatar.animate()
            .scaleX(1.10f).scaleY(0.90f)
            .setDuration(85L)
            .withEndAction {
                avatar.animate()
                    .scaleX(1f).scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.8f))
                    .start()
            }
            .start()
    }
    private var companionTimersStarted = false
    private fun refreshControlPose() {
        val state=DeviceControlState.current
        petActing.control(state.phase,SystemClock.uptimeMillis())
        ballView?.contentDescription = if(state.phase=="idle") overlayString(R.string.overlay_ball_content_description)
            else io.deepseekharness.mobile.companion.PetControlLabels.description(overlayPalette(),state.phase)
        actionMenu?.refreshControl()
        ballView?.findViewById<TextView>(R.id.companion_control_pill)?.let { pill ->
            if (state.phase == "idle") {
                pill.visibility = View.GONE
            } else {
                val dp = resources.displayMetrics.density
                pill.visibility = View.VISIBLE
                pill.text = "🐳 ✨"
                pill.setTextColor(android.graphics.Color.rgb(30, 77, 123))
                pill.background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(android.graphics.Color.argb(242, 240, 249, 255), android.graphics.Color.argb(242, 255, 236, 245)),
                ).apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setStroke((1.2f * dp).toInt().coerceAtLeast(1), android.graphics.Color.argb(220, 148, 210, 252))
                }
            }
        }
        setHostAppForeground(AppForeground.isForeground())
        updateVisibleStaticPet()
        wakePetMotion()
        updateControlBounds()
        if(state.phase=="idle" && !RuntimeStore(applicationContext).overlayBallEnabled()) stopSelf()
    }
    private fun updateControlBounds() {
        io.deepseekharness.mobile.companion.PetControlProtection.update("pet",ballView?.takeIf { !hiddenForHostApp })
        io.deepseekharness.mobile.companion.PetControlProtection.update("menu",actionMenu)
    }
    private val taskAccepted: () -> Unit = {
        hintHandler.post { if (!avatarDestroyed) { petActing.react(PetAction.ACCEPT, SystemClock.uptimeMillis());wakePetMotion() } }
        Unit
    }
    private var petPowerSave=false
    private val motionSettingObserver=object:android.database.ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange:Boolean) { if(!avatarDestroyed) configureCompanionMotion() }
    }
    private val avatarExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "companion-avatar").apply { isDaemon = true } }
    @Volatile private var avatarDestroyed = false
    @Volatile private var avatarGeneration = 0L
    private var hintView: View? = null
    private var reminderHintVisible = false
    private data class QueuedReminderHint(val message: String, val onTap: (() -> Unit)?)
    private val reminderHints = io.deepseekharness.mobile.companion.CompanionHintQueue<QueuedReminderHint>()
    private val hintHandler = Handler(Looper.getMainLooper())
    private val calendarExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "calendar-hints").apply { isDaemon = true } }
    internal fun updatePetConversationState(state:String) {
        val now = SystemClock.uptimeMillis()
        when (state) {
            "thinking" -> petActing.chatThinking = true
            "idle" -> {
                petActing.chatThinking = false
                if (petActing.runningTasks == 0 && petActing.waitingTasks == 0) {
                    ballView?.findViewById<android.widget.TextView>(R.id.companion_worker_badge)?.apply {
                        text = ""
                        visibility = View.GONE
                    }
                }
            }
            "reply" -> { petActing.chatThinking = false; petActing.react(PetAction.REPLY, now) }
            "taskDone" -> petActing.react(PetAction.CELEBRATE, now)
            "taskWaiting" -> petActing.react(PetAction.ASK, now)
            "taskFailed" -> petActing.react(PetAction.SETBACK, now)
        }
        updateVisibleStaticPet()
        wakePetMotion()
    }
    private fun clearIdleCompanionBadge() {
        if (petActing.runningTasks == 0 && petActing.waitingTasks == 0) {
            ballView?.findViewById<android.widget.TextView>(R.id.companion_worker_badge)?.apply {
                text = ""
                visibility = View.GONE
            }
        }
    }
    private val bubbleChat by lazy { io.deepseekharness.mobile.companion.CompanionBubbleWindow(this, windowManager, ::updatePetConversationState,
        { sessionId -> openHarness(sessionId) }, { running, waiting, questions ->
        petActing.waitingTasks = questions
        petActing.runningTasks = running
        updateVisibleStaticPet()
        wakePetMotion()
        ballView?.findViewById<android.widget.TextView>(R.id.companion_worker_badge)?.apply {
            // 仅在存在「实时等待回复 (questions)」或「正在运行 (running)」的任务时才显示头顶数字，
            // 避免已结束/历史中断/挂起残留的 attention 计数一直挂在桌宠头上清不掉。
            val count = if (questions > 0) questions else running
            val dp = resources.displayMetrics.density
            val badgeSize = (20 * dp).toInt().coerceAtLeast(1)
            if (count > 0) {
                layoutParams = layoutParams.apply { width = badgeSize; height = badgeSize }
                visibility = View.VISIBLE
                text = if (count > 99) "99+" else count.toString()
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (questions > 0) android.graphics.Color.rgb(218, 92, 96) else android.graphics.Color.rgb(54, 137, 190))
                }
            } else {
                text = ""
                visibility = View.GONE
            }
            if (DeviceControlState.current.phase == "idle") {
                ballView?.contentDescription = AppLanguage.localizedContext(context).getString(R.string.pet_menu_counts, running, questions)
            }
        }
    }, onBackgroundReport = ::showTaskReceipt) { intArrayOf(layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height) } }

    private fun showTaskReceipt(state: String) {
        val text = when (state) {
            "briefing" -> "有件事想跟你说"
            else -> return
        }
        showCompanionHint(text) { if (!bubbleChat.visible) bubbleChat.show() }
    }

    private val initiativeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var nextTopicScanAt = 0L
    private var proactiveMemoryRunning = false
    private var calendarQueryRunning = false
    private var usageQueryRunning = false
    private var usageMemoryRunning = false
    @Volatile private var calendarServiceDestroyed = false
    private val calendarTick = object : Runnable {
        override fun run() {
            checkCalendarHint()
            checkUsageSuggestion()
            checkUsageMemory()
            checkDailyBriefHint()
            checkProactiveMemoryChat()
            hintHandler.postDelayed(this, 5L * 60 * 1000)
        }
    }
    private var lastHintAt = 0L
    private var lastRestAt = SystemClock.elapsedRealtime()
    private val reminderTick = object : Runnable {
        override fun run() {
            if (CompanionStore(this@OverlayBallService).let { it.reminders && !it.inQuietHours() }) {
                if (SystemClock.elapsedRealtime() - lastRestAt >= 90L * 60 * 1000) {
                    showCompanionHint("休息一下，喝口水吧。")
                    lastRestAt = SystemClock.elapsedRealtime()
                }
                notifyLowBattery()
            }
            hintHandler.postDelayed(this, 15L * 60 * 1000)
        }
    }

    /**
     * 球视图当前是否挂在 WindowManager 上。
     *
     * 不能只看 [ballView] 是否为空：权限被系统撤销时窗口会从 WindowManager 上移除，
     * 而视图引用仍然非空。此时若按下「引用非空」早退，之后每次同步都会误判成球已经在显示，
     * 球再也挂不回来。状态由视图的附着回调维护，并在挂载成功时置位、摘除时清零。
     */
    private var ballAttached = false
    private var askPromptDialog: android.app.AlertDialog? = null
    private var hiddenForHostApp = false

    /**
     * 屏幕可见性变化（亮屏 / 息屏 / 解锁）时重算一次动画门控。
     *
     * 动画只在「球真的可见」时跑（见 [companionMotionAllowed]）：息屏、锁屏、或本应用自己的
     * 全屏界面盖住球时把它停掉，停止桌宠的逐帧绘制；亮屏/解锁后由同一个回调恢复。
     * 注册用 [ContextCompat.RECEIVER_NOT_EXPORTED]（与 `VirtualScreenService` 的息屏接收器同一写法），
     * 只收系统受保护广播，不接受其他应用的投递。
     */
    private val screenVisibility = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) scheduleContext(1200)
            if (intent?.action == Intent.ACTION_USER_PRESENT) io.deepseekharness.mobile.companion.EntrustWork.signal(context ?: return)
            runCatching { applyCompanionMotionPreference() }
        }
    }
    private var screenVisibilityRegistered = false

    private var conversationView: View? = null
    private var conversationWebView: WebView? = null
    /** Detached transport page used only to turn a user-initiated OAuth popup into a browser intent. */
    private var authorizationPopup: WebView? = null
    private var conversationError: TextView? = null
    private var conversationParams: WindowManager.LayoutParams? = null
    private var conversationAccess: HarnessAccess? = null
    private var conversationOpening = false
    private var conversationRequest = 0L
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var fileChooserRequest: String? = null
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var actionMenu: PetActionMenu? = null


    /** 缩放手柄所在的独立 overlay 窗口；小窗关闭时一并摘除。 */
    private var conversationResizeHandle: View? = null

    /** 拖动开始时的尺寸基准：以「按下时的尺寸 + 位移」计算，保证拖动可逆。 */
    private var resizeStartWidth = 0
    private var resizeStartHeight = 0

    /** 按下时的绝对坐标：手柄窗口会随缩放移动，只能用 raw 坐标算位移。 */
    private var resizeTouchStartX = 0f
    private var resizeTouchStartY = 0f

    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchStartAt = 0L
    private var initialX = 0
    private var initialY = 0
    private var longPressFired = false
    private var pinching = false
    private var pinchStartSpan = 0f
    private var pinchStartDp = 88
    private var pinchCurrentDp = 88
    private var rightDropDock: View? = null

    override fun onCreate() {
        super.onCreate()
        io.deepseekharness.mobile.companion.WhaleAutoMemoryObserver.startScreenshotObserver(this)
        activeService = this
        WorkerDashboardStore.subscribeAccepted(taskAccepted)
        DeviceControlState.subscribe(controlListener)
        io.deepseekharness.mobile.companion.WhaleTokenMeter.subscribe(tokenListener)
        runCatching { ensureNotificationChannel() }
        windowManager = getSystemService(WindowManager::class.java)
        runCatching {
            liveIsland = io.deepseekharness.mobile.companion.WhaleLiveIslandOverlay(this, windowManager) {
                runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    )
                }
            }.also { it.start() }
        }
        // 亮屏 / 息屏 / 解锁都会改变「球是否可见」：收到后只重算动画门控，不重载头像、不动窗口。
        if (!screenVisibilityRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            runCatching {
                ContextCompat.registerReceiver(this, screenVisibility, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                screenVisibilityRegistered = true
            }
        }
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,motionSettingObserver)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须最先进入前台状态：Android 12+ 对 startForegroundService() 启动的服务有
        // 5 秒硬性要求，超时（或一次都没调用 startForeground 就 stopSelf）都会抛
        // ForegroundServiceDidNotStartInTimeException 并终结整个进程。
        // 注意：POST_NOTIFICATIONS 未授予不影响前台身份（Android 13+ 只是不显示通知），
        // 因此开关与权限检查都必须排在进入前台之后，否则就是「缺权限 → 不进前台 → 闪退」。
        if (!startForegroundCompat()) {
            // 进入前台失败时立即收尾：既没有通知也没有前台身份，继续运行只会留下
            // 一个无法自解释的进程。球不显示，应用其余部分照常工作。
            lastStartFailure = FAILURE_FOREGROUND_DECLINED
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        // START_STICKY 可能收到系统重启产生的空 Intent；每次启动都重新读取持久化开关，
        // 避免用户已关闭悬浮球后服务仍被系统拉起并重新显示。
        val enabled = runCatching { RuntimeStore(applicationContext).overlayBallEnabled() }
            .getOrDefault(false)
        val controlVisible=DeviceControlState.current.phase!="idle"
        if (!enabled && !controlVisible) {
            // 用户正常关闭：历史失败令牌不应残留，否则关闭后状态查询仍会带出上一次的错误。
            lastStartFailure = null
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        // 权限可能在服务运行期间被系统或用户在设置里撤销，每次启动都重新确认。
        // 读不到权限（binder 偶发失败）不算撤销：记一条**不同 reason** 的告警后照常尝试挂球，
        // 真加不上时由 attachBall 按「挂载失败」收尾，不把一次读失败说成「权限被撤销」。
        val permission = OverlayBallPolicy.overlayPermissionState(
            runCatching { Settings.canDrawOverlays(this) }.getOrNull(),
        )
        OverlayBallPolicy.permissionWarningReason(permission)?.let { reason ->
            diagnostics.record(
                DiagnosticLevel.WARN,
                DiagnosticEvent.KEEP_ALIVE,
                mapOf(
                    "reason" to reason,
                    "active" to if (OverlayBallPolicy.permissionRevoked(permission)) "false" else "true",
                ),
            )
        }
        if (!OverlayBallPolicy.shouldAttemptBall(enabled = enabled || controlVisible, state = permission)) {
            lastStartFailure = FAILURE_OVERLAY_DENIED
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!attachBall()) {
            // 失败原因已由 attachBall 记录并已调用 stopSelf；这里必须直接返回，
            // 否则下面那条「active=true」会把失败覆盖成成功，排障时看到自相矛盾的时间线。
            return START_NOT_STICKY
        }
        setHostAppForeground(AppForeground.isForeground())
        refreshControlPose()
        if(enabled && !companionTimersStarted) {
            companionTimersStarted=true
            hintHandler.postDelayed(calendarTick,5L*1000)
            hintHandler.postDelayed(reminderTick,15L*60*1000)
        }
        // 球已挂上窗口：清掉历史失败令牌，界面状态只反映「这一次」启动结果。
        lastStartFailure = null
        diagnostics.record(
            DiagnosticLevel.INFO,
            DiagnosticEvent.KEEP_ALIVE,
            mapOf("reason" to "overlay_ball", "active" to "true"),
        )
        // 允许系统在进程被回收后按用户开关重启服务；启动路径会重新校验悬浮窗权限，
        // 并对保存坐标执行 clamp，避免恢复到屏幕外。用户显式 stopService 后不会重启。
        return START_STICKY
    }

    /** 划掉最近任务时不主动停止：由系统与厂商后台策略决定后续行为。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // 有意留空。
    }

    /**
     * 屏幕旋转后把球拉回新的可视范围。
     *
     * 球的坐标是绝对像素值，旋转会让屏幕在某一维变小（横屏 x≈1700 转竖屏后超出新的
     * maxX）。而球是 FLAG_NOT_FOCUSABLE 的 overlay 窗口——它一旦落在屏幕外，用户既看
     * 不到也点不到，没法靠拖动自救。因此这里必须主动重夹一次并落盘。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshVisibleAppearance()
        // 服务能收到的最稳定的系统回调：顺带复查一次权限。撤销后就不要再动
        // 一个可能已经失效的窗口，由 onDestroy 统一摘除。
        if (stopIfOverlayPermissionRevoked()) return
        val view = ballView ?: return
        val metrics = resources.displayMetrics
        val (x, y) = OverlayBallPolicy.clampPosition(
            layoutParams.x,
            layoutParams.y,
            metrics.widthPixels,
            metrics.heightPixels,
            layoutParams.width,
        )
        layoutParams.x = x
        layoutParams.y = y
        runCatching { windowManager.updateViewLayout(view, layoutParams) }
        view.postOnAnimation { updateControlBounds() }
        preferences.writePosition(x, y)
        // Rotation changes the available space on each side of the pet.
        layoutPetMenu()
        conversationParams?.let { params ->
            val (width, height) = conversationSize(metrics.widthPixels, metrics.heightPixels)
            params.width = width
            params.height = height
            val (panelX, panelY) = OverlayBallPolicy.menuPosition(
                x, y, layoutParams.width, width, height, metrics.widthPixels, metrics.heightPixels,
            )
            params.x = panelX
            params.y = panelY
            conversationView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
            // 小窗尺寸变了，手柄必须跟着挪，否则它会悬在小窗外面（那里已经没有可拖的边角）。
            updateResizeHandlePosition()
        }
    }

    private var radialWheelView: View? = null
    private var liveIsland: io.deepseekharness.mobile.companion.WhaleLiveIslandOverlay? = null
    private var snapAnimator: android.animation.ValueAnimator? = null
    private var dragVelocityTracker: android.view.VelocityTracker? = null

    private fun cancelSnapSpring() {
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun animateSnapToEdgeWithSpring(host: View?, targetX: Int, targetY: Int) {
        cancelSnapSpring()
        if (host == null || !host.isAttachedToWindow) {
            layoutParams.x = targetX
            layoutParams.y = targetY
            return
        }
        val startX = layoutParams.x
        val startY = layoutParams.y
        if (startX == targetX && startY == targetY) return
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = android.view.animation.OvershootInterpolator(1.05f)
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                if (ballView !== host || !host.isAttachedToWindow) {
                    va.cancel()
                    return@addUpdateListener
                }
                layoutParams.x = (startX + (targetX - startX) * f).toInt()
                layoutParams.y = (startY + (targetY - startY) * f).toInt()
                runCatching { windowManager.updateViewLayout(host, layoutParams) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (ballView === host && host.isAttachedToWindow) {
                        layoutParams.x = targetX
                        layoutParams.y = targetY
                        runCatching { windowManager.updateViewLayout(host, layoutParams) }
                        // 贴边轻挤压回弹（微果冻质感）
                        host.animate().scaleX(0.93f).scaleY(1.07f).setDuration(70L).withEndAction {
                            host.animate().scaleX(1f).scaleY(1f).setDuration(140L)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.8f)).start()
                        }.start()
                        updateControlBounds()
                        if (bubbleChat.visible) bubbleChat.followPet()
                        preferences.writePosition(layoutParams.x, layoutParams.y)
                        layoutPetMenu()
                    }
                }
            })
        }
        snapAnimator = anim
        anim.start()
    }

    private fun dismissRadialWheel() {
        radialWheelView?.let { v ->
            runCatching { windowManager.removeViewImmediate(v) }
        }
        radialWheelView = null
    }

    override fun onDestroy() {
        runCatching { askPromptDialog?.dismiss() }
        askPromptDialog = null
        cancelSnapSpring()
        dragVelocityTracker?.recycle()
        dragVelocityTracker = null
        dismissRadialWheel()
        hideRightEdgeDropDock()
        io.deepseekharness.mobile.companion.WhaleAutoMemoryObserver.stopScreenshotObserver(this)
        WorkerDashboardStore.unsubscribeAccepted(taskAccepted)
        DeviceControlState.unsubscribe(controlListener)
        io.deepseekharness.mobile.companion.WhaleTokenMeter.unsubscribe(tokenListener)
        liveIsland?.stop()
        liveIsland = null
        calendarServiceDestroyed = true
        reminderHints.clear()
        avatarDestroyed = true
        contentResolver.unregisterContentObserver(motionSettingObserver)
        if (screenVisibilityRegistered) {
            runCatching { unregisterReceiver(screenVisibility) }
            screenVisibilityRegistered = false
        }
        avatarExecutor.shutdownNow()
        calendarExecutor.shutdownNow()
        initiativeExecutor.shutdownNow()
        hintHandler.removeCallbacksAndMessages(null)
        bubbleChat.destroy()
        removeCompanionHint()
        detachConversation()
        detachBall()
        stopForegroundCompat()
        // 服务结束（含进入前台失败、权限被撤销、用户点「隐藏悬浮球」等自停路径）后必须
        // 清掉运行标记：它对外表示「当前是否在运行」，只有 onDestroy 是所有结束路径的
        // 唯一汇合点；不在这里清，界面会把已经结束的服务一直显示成运行中。
        isRunning = false
        if (activeService === this) activeService = null
        diagnostics.record(
            DiagnosticLevel.INFO,
            DiagnosticEvent.KEEP_ALIVE,
            mapOf("reason" to "overlay_ball_destroyed", "active" to "false"),
        )
        super.onDestroy()
    }

    /** 仅以启动方式运行，不提供绑定接口。 */
    override fun onBind(intent: Intent?): IBinder? = null

    private fun removeCompanionHint() {
        hintView?.let { view -> view.animate().cancel(); runCatching { windowManager.removeView(view) } }
        hintView = null
        reminderHintVisible = false
        if (!calendarServiceDestroyed && reminderHints.isNotEmpty()) hintHandler.post {
            if (!calendarServiceDestroyed && ballAttached && hintView == null) {
                reminderHints.take(SystemClock.elapsedRealtime())?.let { pending ->
                    if (!showCompanionHint(pending.message, reminder = true, onTap = pending.onTap) && hintView == null) reminderHints.clear()
                }
            }
        }
    }

    private fun notifyLowBattery() {
        val battery = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        val status = battery.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
        if (level < 0 || scale <= 0 || level * 100 / scale > 15 ||
            status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("companion_private_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("battery_notified_at", 0) < 12L * 60 * 60 * 1000) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel("companion_reminders", "鲸鱼娘提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, 0, Intent(this, io.deepseekharness.mobile.companion.CompanionActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "companion_reminders").setSmallIcon(R.drawable.ic_overlay_ball)
            .setContentTitle("鲸鱼娘提醒").setContentText("电量较低，记得充电。")
            .setContentIntent(open).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
        runCatching { manager.notify(0x44534803, notification) }.onSuccess { prefs.edit().putLong("battery_notified_at", now).apply() }
    }

    private fun checkUsageMemory() {
        val store = CompanionStore(this)
        if (!store.automaticUsageMemory || usageMemoryRunning || calendarServiceDestroyed) return
        val prefs = getSharedPreferences("companion_usage_memory_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong("checked", 0L)
        if (last > 0 && now >= last && now - last < 6L * 60 * 60 * 1000) return
        usageMemoryRunning = true
        val app = applicationContext
        calendarExecutor.execute {
            try {
                val snapshot = io.deepseekharness.mobile.companion.CompanionUsage.loadSummary(app, now)
                val current = CompanionStore(app)
                val memory = io.deepseekharness.mobile.companion.CompanionMemoryStore(app)
                if (!calendarServiceDestroyed && current.automaticUsageMemory && memory.enabled && snapshot.state == io.deepseekharness.mobile.companion.CompanionUsage.State.OK) {
                    val text = io.deepseekharness.mobile.companion.CompanionUsageMemory.summary(snapshot, app.packageName, current.excludedPackages(), if (current.notificationCapture && current.automaticNotificationMemory) current.read(now) else org.json.JSONArray())
                    if (text != null) memory.updateUsageSummary(text, now)
                    prefs.edit().putLong("checked", now).apply()
                }
            } catch (_: Exception) { /* Keep previous memory and retry later. */ }
            finally { hintHandler.post { usageMemoryRunning = false } }
        }
    }

    private fun checkUsageSuggestion() {
        val store = CompanionStore(this)
        if (usageQueryRunning || !store.usageSuggestions || store.inQuietHours() || !ballAttached || ballView == null ||
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false ||
            getSystemService(android.os.PowerManager::class.java)?.isInteractive != true) return
        val prefs = getSharedPreferences("companion_usage_hint_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!io.deepseekharness.mobile.companion.CompanionUsageHintPolicy.due(now, prefs.getLong("checked", 0), prefs.getLong("prompted", 0))) return
        usageQueryRunning = true
        val app = applicationContext
        val shortcuts = runCatching { store.shortcuts() }.getOrNull() ?: run { usageQueryRunning = false; return }
        calendarExecutor.execute {
            val snapshot = io.deepseekharness.mobile.companion.CompanionUsage.load(app, shortcuts, now)
            if (calendarServiceDestroyed) return@execute
            hintHandler.post {
                usageQueryRunning = false
                if (calendarServiceDestroyed || !CompanionStore(this).usageSuggestions || snapshot.state != io.deepseekharness.mobile.companion.CompanionUsage.State.OK) return@post
                val current = CompanionStore(this)
                if (current.inQuietHours()) return@post
                val currentShortcuts = runCatching { current.shortcuts() }.getOrNull() ?: return@post
                if (currentShortcuts.size >= io.deepseekharness.mobile.companion.CompanionShortcutPolicy.MAX_SHORTCUTS || snapshot.candidates.none { it.packageName !in currentShortcuts }) {
                    prefs.edit().putLong("checked", now).apply()
                } else if (showCompanionHint("有常用应用建议，点击查看。") {
                        runCatching { startActivity(Intent(this, io.deepseekharness.mobile.companion.CompanionActivity::class.java).putExtra("open_usage_suggestions", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) {
                    prefs.edit().putLong("checked", now).putLong("prompted", now).apply()
                }
            }
        }
    }

    private fun checkDailyBriefHint() {
        val store = CompanionStore(this)
        val now = java.util.Calendar.getInstance()
        val ready = ballAttached && ballView != null &&
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false &&
            getSystemService(android.os.PowerManager::class.java)?.isInteractive == true
        if (!io.deepseekharness.mobile.companion.CompanionDailyBriefPolicy.due(
                store.dailyBriefEnabled, store.inQuietHours(now), ready, now, store.dailyBriefMinute, store.dailyBriefLastDay)) return
        if (showCompanionHint("今天的简报可以查看了。") {
                runCatching { startActivity(Intent(this, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                    .putExtra("open_calendar_brief", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) store.dailyBriefLastDay = io.deepseekharness.mobile.companion.CompanionDailyBriefPolicy.dayKey(now)
    }

    private fun initiativeScreenReady(): Boolean =
        !calendarServiceDestroyed && ballAttached && bubbleChat.canReceiveInitiative && conversationView == null &&
            !conversationOpening && !CompanionStore(this).inQuietHours() && hintView == null &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun memoryChatTopic(settings: CompanionStore, modeled: Boolean, previous: String?, met: Boolean): PetInitiative.Topic? {
        val store = CompanionMemoryStore(this)
        val readMemory = store.enabled && (!modeled || settings.bubbleMemoryAccess)
        val database = readMemory && store.usesDatabase()
        val rows = when {
            !readMemory -> org.json.JSONArray()
            database -> store.pageForUser(null, null).rows
            else -> store.listForUser()
        }
        val indices = if (database) 0 until rows.length() else rows.length() - 1 downTo 0
        return indices.asSequence().mapNotNull(rows::optJSONObject)
            .filter { modeled || CompanionBubbleChatPolicy.proactiveMemory(org.json.JSONArray().put(it)) != null }
            .mapNotNull(PetInitiative::topic)
            .firstOrNull { CompanionBubbleChatPolicy.memoryDigest(it.text) != previous }
            ?: if (modeled && !met && rows.length() == 0) PetInitiative.firstMeeting else null
    }

    private var nextContextTick = Long.MAX_VALUE
    private val contextWake = Runnable { nextContextTick = Long.MAX_VALUE; checkContextFollowup() }
    private var contextRunning = false
    private var contextRetryAfter = 0L
    private var contextFailureDelay = 30_000L

    private fun scheduleContext(delay: Long) {
        if (calendarServiceDestroyed) return
        val at = SystemClock.uptimeMillis() + delay.coerceAtLeast(500L)
        if (nextContextTick <= at) return
        nextContextTick = at
        hintHandler.removeCallbacks(contextWake)
        hintHandler.postAtTime(contextWake, at)
    }

    private fun checkContextFollowup() {
        if (contextRunning || calendarServiceDestroyed || !PetContextFollowup.enabled(this)) return
        val batch = ContextFollowupEvents.batch(this).entries.take(8).associate { it.toPair() }
        val staged = ContextFollowupEvents.staged(this)
        val pending = staged.firstOrNull()
        if (batch.isEmpty() && pending == null) return
        if (!initiativeScreenReady()) {
            // Unlock wakes us directly. A draft, open chat or quiet hours can also end without a new turn.
            if (getSystemService(PowerManager::class.java)?.isInteractive == true &&
                !CompanionStore(this).inQuietHours()) scheduleContext(15_000)
            return
        }
        val wait = contextRetryAfter - SystemClock.elapsedRealtime()
        if (wait > 0) { scheduleContext(wait); return }
        val untilDisplay = if (lastHintAt == 0L) 0 else lastHintAt +
            io.deepseekharness.mobile.companion.CompanionHintPolicy.ROUTINE_INTERVAL_MS - SystemClock.elapsedRealtime()
        if (pending != null && untilDisplay > 0 && (batch.isEmpty() || staged.size >= 16)) {
            scheduleContext(untilDisplay + 200)
            return
        }
        contextRunning = true
        initiativeExecutor.execute {
            val result = runCatching {
                if (pending != null && !PetContextFollowup.current(this, pending.getJSONObject("context"))) {
                    ContextFollowupEvents.discard(this, pending)
                    null
                } else if (pending != null && untilDisplay <= 0) pending
                else {
                    val evidence = PetContextFollowup.find(this, batch.keys)
                    if (evidence == null) { ContextFollowupEvents.finish(this, batch); null }
                    else ContextFollowupEvents.decide(this, evidence, configuredUnderstandingModel(this)) {
                        !calendarServiceDestroyed && getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
                            getSystemService(PowerManager::class.java)?.isInteractive == true
                    }
                }
            }
            hintHandler.post {
                contextRunning = false
                if (calendarServiceDestroyed || !PetContextFollowup.enabled(this)) return@post
                if (result.isFailure) {
                    PetInitiative.status(this, "上下文跟进暂时失败，稍后重试")
                    contextRetryAfter = SystemClock.elapsedRealtime() + contextFailureDelay
                    contextFailureDelay = minOf(contextFailureDelay * 2, 5 * 60_000L)
                    scheduleContext(contextRetryAfter - SystemClock.elapsedRealtime())
                    return@post
                }
                contextFailureDelay = 30_000L
                val proposal = result.getOrNull()
                var delay = 2500L
                if (proposal != null && initiativeScreenReady() &&
                    ContextFollowupEvents.proposed(this)?.optString("signature") == proposal.optString("signature")) {
                    val remaining = if (lastHintAt == 0L) 0 else lastHintAt +
                        io.deepseekharness.mobile.companion.CompanionHintPolicy.ROUTINE_INTERVAL_MS - SystemClock.elapsedRealtime()
                    if (remaining > 0 && ContextFollowupEvents.batch(this).isEmpty()) delay = remaining + 200
                    else if (remaining > 0) delay = 2500
                    else if (showCompanionHint(proposal.getString("text")) {
                        if (PetContextFollowup.enabled(this) && initiativeScreenReady()) bubbleChat.show()
                    }) ContextFollowupEvents.shown(this, proposal)
                }
                scheduleContext(delay)
            }
        }
    }

    private fun checkProactiveMemoryChat() {
        val settings = CompanionStore(this)
        if (settings.contextFollowup) { checkContextFollowup(); return }
        val modeled = settings.modelInitiative
        if ((!modeled && !settings.proactiveMemoryChat) || proactiveMemoryRunning || !initiativeScreenReady()) return
        if (SystemClock.elapsedRealtime() < nextTopicScanAt) return
        val prefs = getSharedPreferences("companion_proactive_chat_v1", Context.MODE_PRIVATE)
        val now = java.util.Calendar.getInstance()
        val frequency = settings.proactiveMemoryFrequency
        val key = CompanionProactiveChatPolicy.key(frequency, now)
        val lastKey = prefs.getString("key", null) ?: CompanionProactiveChatPolicy.migrateLegacyDailyKey(prefs.getString("day", null), now)
        if (lastKey == key || (modeled && prefs.getString("attempt_" + frequency, null) == key)) return
        val previous = prefs.getString(if (modeled) "last_considered" else "last", null)
        proactiveMemoryRunning = true
        initiativeExecutor.execute {
            var candidate: PetInitiative.Topic? = null
            val opening = runCatching {
                val topic = memoryChatTopic(settings, modeled, previous, prefs.getBoolean("met", false)) ?: return@runCatching null
                candidate = topic
                if (!modeled) return@runCatching "你之前提到：${topic.text}。最近还想聊聊吗？"
                PetInitiative.think(this, topic, frequency, now, { configuredUnderstandingModel(this) }) {
                    !calendarServiceDestroyed && getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
                        getSystemService(PowerManager::class.java)?.isInteractive == true
                }
            }.getOrNull()
            hintHandler.post {
                proactiveMemoryRunning = false
                val topic = candidate ?: run {
                    nextTopicScanAt = SystemClock.elapsedRealtime() + 30 * 60_000L
                    return@post
                }
                if (opening == null || !initiativeScreenReady() || settings.contextFollowup ||
                    settings.proactiveMemoryFrequency != frequency) return@post
                val permission = if (modeled) settings.modelInitiative && (topic == PetInitiative.firstMeeting ||
                    (settings.bubbleMemoryAccess && CompanionMemoryStore(this).enabled))
                    else !settings.modelInitiative && settings.proactiveMemoryChat && CompanionMemoryStore(this).enabled
                if (!permission) return@post
                if (showCompanionHint(opening) {
                    if (!modeled) { if (settings.proactiveMemoryChat) bubbleChat.show(opening) }
                    else if (settings.modelInitiative && initiativeScreenReady()) bubbleChat.show()
                }) {
                    if (modeled) PetInitiative.rememberOpening(this, topic, opening)
                    prefs.edit().putString("key", key).putString("last", CompanionBubbleChatPolicy.memoryDigest(topic.text)).apply()
                }
            }
        }
    }

    private fun checkCalendarHint() {
        val store = CompanionStore(this)
        if (calendarQueryRunning || !store.calendarHints || store.inQuietHours() || !ballAttached || ballView == null ||
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false ||
            getSystemService(android.os.PowerManager::class.java)?.isInteractive != true) return
        calendarQueryRunning = true
        val app = applicationContext
        calendarExecutor.execute {
            val events = io.deepseekharness.mobile.companion.CompanionCalendar.upcoming(app, System.currentTimeMillis())
            if (calendarServiceDestroyed) return@execute
            hintHandler.post {
                calendarQueryRunning = false
                if (calendarServiceDestroyed || events == null || !CompanionStore(this).calendarHints) return@post
                val prefs = getSharedPreferences("companion_calendar_hints_v1", Context.MODE_PRIVATE)
                val shown = runCatching { io.deepseekharness.mobile.companion.CompanionCalendarHintPolicy.parse(prefs.getString("shown", "[]") ?: "[]") }.getOrNull() ?: return@post
                val keys = io.deepseekharness.mobile.companion.CompanionCalendarHintPolicy.fresh(events, shown.toSet(), System.currentTimeMillis())
                if (keys.isEmpty()) return@post
                val text = if (keys.size == 1) "15 分钟内有日程，点击查看。" else "15 分钟内有 ${keys.size} 项日程，点击查看。"
                if (showCompanionHint(text) {
                        runCatching { startActivity(Intent(this, io.deepseekharness.mobile.companion.CompanionActivity::class.java).putExtra("open_calendar_brief", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) {
                    prefs.edit().putString("shown", org.json.JSONArray(io.deepseekharness.mobile.companion.CompanionCalendarHintPolicy.remember(shown, keys)).toString()).apply()
                }
            }
        }
    }

    private fun showCompanionHint(
        @Suppress("UNUSED_PARAMETER") message: String,
        @Suppress("UNUSED_PARAMETER") reminder: Boolean = false,
        @Suppress("UNUSED_PARAMETER") notificationStyle: Boolean = false,
        @Suppress("UNUSED_PARAMETER") onTap: (() -> Unit)? = null,
    ): Boolean {
        // 纯图形化提醒：不弹文字气泡，仅触发桌宠轻动效与右上角微型圆点徽标。
        removeCompanionHint()
        if (!ballAttached || ballView == null || CompanionStore(this).inQuietHours()) return false
        val eventVal = if (reminder) 85 else 55
        if (!io.deepseekharness.mobile.companion.WhaleProactiveEngine.shouldIntervene(
                eventValue = eventVal,
                isUserBusy = petActing.chatThinking || petActing.runningTasks > 0,
                minutesSinceLastPrompt = 90L,
                dismissedStreak = 0,
                isQuietHours = false,
                unansweredStreak = io.deepseekharness.mobile.companion.WhaleProactiveEngine.unansweredStreak(this),
            )
        ) {
            return false
        }
        io.deepseekharness.mobile.companion.WhaleProactiveEngine.recordProactiveDelivery(this)
        petActing.react(PetAction.NOTICE, SystemClock.uptimeMillis())
        wakePetMotion()
        ballView?.findViewById<android.widget.TextView>(R.id.companion_worker_badge)?.apply {
            if (visibility != View.VISIBLE || text.isNullOrEmpty()) {
                val dp = resources.displayMetrics.density
                val dotSize = (11 * dp).toInt().coerceAtLeast(1)
                layoutParams = layoutParams.apply { width = dotSize; height = dotSize }
                text = ""
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(android.graphics.Color.rgb(255, 107, 139))
                    setStroke((1.5f * dp).toInt().coerceAtLeast(1), android.graphics.Color.WHITE)
                }
                visibility = View.VISIBLE
            }
        }
        return true
    }

    internal fun showAskPrompt(
        title: String,
        question: String,
        options: List<String> = emptyList(),
        workerId: String? = null,
        sessionId: String? = null,
    ) {
        if (!ballAttached || ballView == null || CompanionStore(this).inQuietHours()) return
        if (!Settings.canDrawOverlays(this)) return
        petActing.react(PetAction.NOTICE, SystemClock.uptimeMillis())
        wakePetMotion()
        runCatching { askPromptDialog?.dismiss() }
        askPromptDialog = null

        val dp = resources.displayMetrics.density
        val style = getSharedPreferences("whale-interface", 0).getString("style", "cute") ?: "cute"
        val dark = AppThemePreference.isDark(AppThemePreference.current(this), AppThemePreference.systemNight(this))

        // 4-World Native Floating Card Palette (simple = Editorial, cute = Pokémon Rotom Pokédex, phantom = Persona 5, pixel = Final Fantasy)
        val cardBg: Int
        val cardStroke: Int
        val cardStrokePx: Int
        val cardRadiusDp: Float
        val titleColor: Int
        val bodyColor: Int
        val optBg: Int
        val optStroke: Int
        val optText: Int
        val optRadiusDp: Float
        val inputBg: Int
        val sendBg: Int
        val sendText: Int
        val mutedText: Int

        when (style) {
            "simple" -> {
                cardBg = if (dark) 0xF51C1C1E.toInt() else 0xF8FFFFFF.toInt()
                cardStroke = if (dark) 0x7A545458.toInt() else 0x383C3C43.toInt()
                cardStrokePx = (0.75f * dp).toInt().coerceAtLeast(1)
                cardRadiusDp = 14f
                titleColor = if (dark) 0xFFFFFFFF.toInt() else 0xFF1C1C1E.toInt()
                bodyColor = if (dark) 0xFFEBEBF5.toInt() else 0xFF3A3A3C.toInt()
                optBg = if (dark) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt()
                optStroke = if (dark) 0x66545458.toInt() else 0x2E3C3C43.toInt()
                optText = if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
                optRadiusDp = 10f
                inputBg = if (dark) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt()
                sendBg = if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
                sendText = 0xFFFFFFFF.toInt()
                mutedText = 0xFF8E8E93.toInt()
            }
            "pixel" -> {
                cardBg = if (dark) 0xFA0E1A4A.toInt() else 0xFCFBF7EC.toInt()
                cardStroke = if (dark) 0xFFE6DEC8.toInt() else 0xFF1E2752.toInt()
                cardStrokePx = (2f * dp).toInt().coerceAtLeast(2)
                cardRadiusDp = 0f
                titleColor = if (dark) 0xFFF5F0E3.toInt() else 0xFF171C36.toInt()
                bodyColor = if (dark) 0xFFD4DCF2.toInt() else 0xFF3E4566.toInt()
                optBg = if (dark) 0xFF162768.toInt() else 0xFFEBE1CB.toInt()
                optStroke = 0xFFD8B467.toInt()
                optText = if (dark) 0xFFF5E2A6.toInt() else 0xFF171C36.toInt()
                optRadiusDp = 0f
                inputBg = if (dark) 0xFF0A1234.toInt() else 0xFFF5EEDC.toInt()
                sendBg = 0xFFD8B467.toInt()
                sendText = 0xFF090C1F.toInt()
                mutedText = if (dark) 0xFFA6B2D8.toInt() else 0xFF525978.toInt()
            }
            "phantom" -> {
                cardBg = if (dark) 0xFA17171F.toInt() else 0xFCFFFFFF.toInt()
                cardStroke = if (dark) 0xFFFAFAFA.toInt() else 0xFF0D0D11.toInt()
                cardStrokePx = (2.5f * dp).toInt().coerceAtLeast(3)
                cardRadiusDp = 0f
                titleColor = if (dark) 0xFFFAFAFA.toInt() else 0xFF0F0F14.toInt()
                bodyColor = if (dark) 0xFFE4E4EC.toInt() else 0xFF24242C.toInt()
                optBg = if (dark) 0xFF22222E.toInt() else 0xFFF5F2EB.toInt()
                optStroke = 0xFFE60012.toInt()
                optText = if (dark) 0xFFFFE600.toInt() else 0xFFE60012.toInt()
                optRadiusDp = 0f
                inputBg = if (dark) 0xFF0D0D11.toInt() else 0xFFEBE6DC.toInt()
                sendBg = 0xFFE60012.toInt()
                sendText = 0xFFFFFFFF.toInt()
                mutedText = if (dark) 0xFFB4B4C4.toInt() else 0xFF52525C.toInt()
            }
            else -> { // cute — Pokémon Rotom Phone Water-Type Pokédex
                cardBg = if (dark) 0xFA13233E.toInt() else 0xFCFFFFFF.toInt()
                cardStroke = if (dark) 0xFF2C4E7E.toInt() else 0xFFB5D6F4.toInt()
                cardStrokePx = (2f * dp).toInt().coerceAtLeast(2)
                cardRadiusDp = 20f
                titleColor = if (dark) 0xFFF0F7FF.toInt() else 0xFF11223B.toInt()
                bodyColor = if (dark) 0xFFCCE2FB.toInt() else 0xFF234066.toInt()
                optBg = if (dark) 0xFF182D4F.toInt() else 0xFFF4FAFF.toInt()
                optStroke = if (dark) 0xFF38B6FF.toInt() else 0xFFB5D6F4.toInt()
                optText = if (dark) 0xFF38B6FF.toInt() else 0xFF1C8EF9.toInt()
                optRadiusDp = 999f
                inputBg = if (dark) 0xFF0D1A30.toInt() else 0xFFE3F0FC.toInt()
                sendBg = if (dark) 0xFFFF5765.toInt() else 0xFFEE4B59.toInt()
                sendText = 0xFFFFFFFF.toInt()
                mutedText = if (dark) 0xFF8FB2DA.toInt() else 0xFF4E6B8F.toInt()
            }
        }

        fun roundBg(fill: Int, stroke: Int, strokeW: Int, radiusDp: Float): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = radiusDp * dp
                setColor(fill)
                if (strokeW > 0) setStroke(strokeW, stroke)
            }

        val pad = (18 * dp).toInt()
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, (16 * dp).toInt(), pad, (14 * dp).toInt())
            background = roundBg(cardBg, cardStroke, cardStrokePx, cardRadiusDp)
            elevation = 14f * dp
        }

        val titleView = android.widget.TextView(this).apply {
            text = title.ifBlank { "鲸鱼娘需要你确认" }
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(titleColor)
            setPadding(0, 0, 0, (6 * dp).toInt())
        }
        card.addView(titleView)

        val bodyView = android.widget.TextView(this).apply {
            text = question.trim()
            textSize = 14f
            setLineSpacing(3f * dp, 1f)
            setTextColor(bodyColor)
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        card.addView(bodyView)

        fun dispatchAnswer(answerText: String) {
            val clean = answerText.trim()
            if (clean.isEmpty()) return
            runCatching { askPromptDialog?.dismiss() }
            askPromptDialog = null
            toastCurrentThread("已收到回复，鲸鱼娘继续推进中…")
            val appCtx = applicationContext
            Thread({
                runCatching {
                    if (!workerId.isNullOrBlank()) {
                        io.deepseekharness.mobile.companion.WorkerRuntimeWake.followupOrResume(appCtx, workerId, clean)
                    } else {
                        val engine = io.deepseekharness.mobile.companion.WhaleNativeAgentEngine(appCtx)
                        val res = engine.send(
                            userMessage = clean,
                            history = listOf("assistant" to question),
                            sessionId = io.deepseekharness.mobile.companion.WhalePromptLayout.overlaySessionId(sessionId),
                        )
                        if (res.reply.isNotBlank()) {
                            io.deepseekharness.mobile.companion.WhaleSharedChatStore.appendTurn(appCtx, clean, res.reply, "pet")
                        }
                    }
                }
            }, "whale-pet-ask-reply").start()
        }

        options.filter { it.isNotBlank() }.take(4).forEach { opt ->
            val btn = android.widget.TextView(this).apply {
                text = opt
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(optText)
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                background = roundBg(optBg, optStroke, if (style == "phantom" || style == "pixel") (2f * dp).toInt() else (1f * dp).toInt(), optRadiusDp)
                setOnClickListener { dispatchAnswer(opt) }
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (8 * dp).toInt() }
            card.addView(btn, lp)
        }

        val inputBox = android.widget.EditText(this).apply {
            hint = "或直接输入你的回答…"
            setHintTextColor(mutedText)
            setTextColor(titleColor)
            textSize = 14f
            maxLines = 4
            minHeight = (42 * dp).toInt()
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            background = roundBg(inputBg, optStroke, (1f * dp).toInt(), if (style == "cute") 18f else 12f)
        }
        val inputLp = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = (2 * dp).toInt()
            bottomMargin = (12 * dp).toInt()
        }
        card.addView(inputBox, inputLp)

        val actionRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val laterBtn = android.widget.TextView(this).apply {
            text = "稍后"
            textSize = 13.5f
            setTextColor(mutedText)
            setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
            setOnClickListener {
                runCatching { askPromptDialog?.dismiss() }
                askPromptDialog = null
            }
        }
        val sendBtn = android.widget.TextView(this).apply {
            text = "发送回答"
            textSize = 13.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(sendText)
            setPadding((16 * dp).toInt(), (9 * dp).toInt(), (16 * dp).toInt(), (9 * dp).toInt())
            background = roundBg(sendBg, if (style == "phantom" || style == "pixel") cardStroke else 0, if (style == "phantom" || style == "pixel") (2f * dp).toInt() else 0, if (style == "cute") 999f else if (style == "pixel" || style == "phantom") 0f else 11f)
            setOnClickListener {
                val txt = inputBox.text?.toString().orEmpty().trim()
                if (txt.isEmpty()) {
                    toastCurrentThread("请点选一个选项或输入回答")
                } else {
                    dispatchAnswer(txt)
                }
            }
        }
        actionRow.addView(laterBtn)
        actionRow.addView(sendBtn, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = (8 * dp).toInt() })
        card.addView(actionRow)

        val scroll = android.widget.ScrollView(this).apply {
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            addView(card)
        }
        val themedCtx = android.view.ContextThemeWrapper(
            this,
            if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert,
        )
        val dialog = android.app.AlertDialog.Builder(themedCtx)
            .setView(scroll)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.setOnDismissListener { if (askPromptDialog === dialog) askPromptDialog = null }
        runCatching {
            dialog.show()
            askPromptDialog = dialog
        }
    }

    /**
     * 运行期权限复查：悬浮窗权限已撤销时立即收尾，返回 true 表示调用方必须马上返回、
     * 不要再碰任何窗口。
     *
     * 设计承诺「权限被系统收回时立即 stopSelf()」，但系统不会为这个权限变化回调服务，
     * 也不该为此做常驻轮询。这里只在现有的两个时机顺带复查：用户仍然点得到球（触摸）时，
     * 以及系统配置变化（旋转）时；其余情况由插件在每次回到前台时的对齐负责收尾。
     * 记录字段与 onStartCommand 的驳回路径保持一致，便于按同一组条件排查。
     */
    private fun stopIfOverlayPermissionRevoked(): Boolean {
        /*
         * 「读不到权限」不等于「权限被撤销」。判定与文案都在 OverlayBallPolicy 里（可单测），
         * 这里只负责把结论落成诊断与收尾：读到 true 继续；读到 false 才按撤销停服务；
         * 读不到记一条**不同 reason** 的告警并继续，等下一次触摸或配置变化再判
         * （本函数的两个调用时机都够频繁）。
         */
        val permission = OverlayBallPolicy.overlayPermissionState(
            runCatching { Settings.canDrawOverlays(this) }.getOrNull(),
        )
        OverlayBallPolicy.permissionWarningReason(permission)?.let { reason ->
            diagnostics.record(
                DiagnosticLevel.WARN,
                DiagnosticEvent.KEEP_ALIVE,
                mapOf(
                    "reason" to reason,
                    "active" to if (OverlayBallPolicy.permissionRevoked(permission)) "false" else "true",
                ),
            )
        }
        if (!OverlayBallPolicy.permissionRevoked(permission)) return false
        stopForegroundCompat()
        stopSelf()
        return true
    }

    // ── 球体 ────────────────────────────────────────────────────────────────

    /** 尝试把球挂到窗口上；返回 false 表示已经记录原因并请求停止服务。 */
    @SuppressLint("ClickableViewAccessibility") // handleTouch 会在短按分支调用 view.performClick()。
    private fun attachBall(): Boolean {
        // 早退条件必须是「球确实还挂在窗口上」，不能只判引用非空：权限被系统撤销时窗口可能
        // 已被移除而 ballView 仍非空，无条件早退会让之后每次同步都直接返回 true，球再也回不来。
        if (OverlayBallPolicy.canReuseBallView(
                viewPresent = ballView != null,
                viewAttached = ballAttached,
            )
        ) {
            return true
        }
        // 陈旧视图（窗口已被系统移除，或上一次挂载失败）：先安全摘除再重建，
        // 避免窗口泄漏与重复添加。已经不在 WindowManager 上时 removeView 会抛异常，吞掉即可。
        detachBall()
        val metrics = resources.displayMetrics
        val size = (preferences.readSizeDp() * metrics.density).toInt().coerceAtLeast(1)

        // 充气必须显式带 AppCompat 主题：厂商「强制深色 / 强制主题」会把服务当前主题
        // 换成平台主题，此时布局里的 AppCompat 属性解析不到，inflate 抛
        // UnsupportedOperationException，异常从这里逃出去会终结整个进程 ——
        // 真机表现为「一打开悬浮球开关，App 启动就闪退」。
        val themed = ContextThemeWrapper(overlayPalette(), R.style.AppTheme)
        val view = runCatching { LayoutInflater.from(themed).inflate(R.layout.view_overlay_ball, null) }
            .getOrElse { error ->
                lastStartFailure = FAILURE_INFLATE_FAILED
                diagnostics.record(
                    DiagnosticLevel.WARN,
                    DiagnosticEvent.KEEP_ALIVE,
                    mapOf("reason" to "overlay_inflate_failed", "active" to "false"),
                )
                android.util.Log.w(
                    "dsh-runtime",
                    "overlay ball inflate failed: ${error.javaClass.simpleName}",
                )
                stopForegroundCompat()
                stopSelf()
                return false
            }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 不可获焦：球不能抢输入法与按键，否则会打断用户正在用的应用。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val stored = preferences.readPosition()
        val (x, y) = if (stored != null) {
            OverlayBallPolicy.clampPosition(
                stored.first, stored.second,
                metrics.widthPixels, metrics.heightPixels, size,
            )
        } else {
            // 没存过位置：贴右边缘、垂直居中。
            OverlayBallPolicy.defaultPosition(
                metrics.widthPixels,
                metrics.heightPixels,
                size,
                (DEFAULT_MARGIN_DP * metrics.density).toInt(),
            )
        }
        params.x = x
        params.y = y

        // 单击打开原生气泡对话；长按保留 Harness 和副屏等快捷操作。
        view.setOnClickListener {
            if (!stopIfOverlayPermissionRevoked()) {
                if(DeviceControlState.current.phase!="idle") togglePetMenu()
                else { playPetJellyBounce(view); petActing.react(PetAction.TOUCH, SystemClock.uptimeMillis());wakePetMotion(); dismissPetMenu(); val opening = !bubbleChat.visible; bubbleChat.toggle(); if (opening) clearIdleCompanionBadge() }
            }
        }
        view.setOnLongClickListener {
            if (!stopIfOverlayPermissionRevoked()) togglePetMenu()
            true
        }
        val target = view.findViewById<android.widget.TextView>(R.id.companion_drop_hint)
        view.setOnDragListener { _, event ->
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    val accepted = io.deepseekharness.mobile.companion.WhaleDirectCaptureActivity.accepts(event.clipDescription)
                    if (accepted) {
                        target.text = "拖来收藏"
                        target.visibility = View.VISIBLE
                        showRightEdgeDropDock()
                    }
                    accepted
                }
                android.view.DragEvent.ACTION_DRAG_ENTERED -> { target.text = "松手存入"; true }
                android.view.DragEvent.ACTION_DRAG_EXITED -> { target.text = "拖来收藏"; true }
                android.view.DragEvent.ACTION_DROP -> {
                    hideRightEdgeDropDock()
                    io.deepseekharness.mobile.companion.WhaleDirectCaptureActivity.drop(this, event)
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    target.visibility = View.GONE
                    hideRightEdgeDropDock()
                    true
                }
                else -> true
            }
        }
        view.setOnTouchListener { touched, event -> handleTouch(touched, event, layoutParams.width) }
        (view as io.deepseekharness.mobile.overlay.PetOverlayView).onPresentationChanged = {
            if (ballView === view) reconcileCompanionPresentation()
        }
        view.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
            updateControlBounds()
            if (ballView === view) reconcileCompanionPresentation()
        }
        // 球是否还在窗口上由视图的附着回调维护：客户端侧的移除一定会回调，系统侧的移除
        // 视 ROM 实现而定，因此它只用于避免「已被摘掉的窗口挡住重挂」这一类误判，
        // 真正的清理由插件每次回前台的权限对齐（撤销 → 停服务 → 摘视图）兜底。
        // 只认当前这颗球的回调，避免重建期间旧视图的回调覆盖新状态。
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(attached: View) {
                if (attached === ballView) {
                    ballAttached = true
                    if (petDrawable == null && avatarGeneration == 0L) {
                        loadCompanionAvatar(attached, layoutParams.width.coerceAtLeast(1))
                    }
                    configureCompanionMotion()
                }
            }

            override fun onViewDetachedFromWindow(detached: View) {
                if (detached === ballView) { ballAttached = false;configureCompanionMotion();io.deepseekharness.mobile.companion.PetControlProtection.update("pet",null) }
            }
        })
        // 权限缺失时 addView 会直接抛异常（SecurityException / BadTokenException）。
        // onStartCommand 里已经检查过 canDrawOverlays，但用户完全可能在检查之后、
        // addView 之前把权限撤销掉 —— 这是真实竞态。这里兜一层：加不上球就结束服务，
        // 而不是让异常从 onStartCommand 逃出去终结整个进程（用户看到的是「闪退」）。
        WhaleMotion.overlay(params)
        val attached = runCatching { windowManager.addView(view, params) }
        if (attached.isFailure) {
            lastStartFailure = FAILURE_ATTACH_FAILED
            diagnostics.record(
                DiagnosticLevel.WARN,
                DiagnosticEvent.KEEP_ALIVE,
                mapOf("reason" to "overlay_attach_failed", "active" to "false"),
            )
            // 诊断日志只收白名单内的取值（reason 只接受全小写 token），异常类名进不去；
            // 而这里恰恰最需要区分「权限竞态 / token 非法 / 参数非法」，因此额外在
            // logcat 留一行类名，格式与前台失败路径一致。
            android.util.Log.w(
                "dsh-runtime",
                "overlay ball attach failed: ${attached.exceptionOrNull()?.javaClass?.simpleName}",
            )
            stopForegroundCompat()
            stopSelf()
            return false
        }
        ballView = view
        updateTokenBar(io.deepseekharness.mobile.companion.WhaleTokenMeter.snapshot(this))
        layoutParams = params
        bubbleChat.refreshWorkerStatus()
        // 乐观置位：addView 返回时窗口已登记，首次遍历（附着回调）还没跑完，
        // 这一小段空窗期不能把刚挂上的球误判成陈旧视图。
        // 必须在 configureCompanionMotion 之前置位：动画门控（companionMotionAllowed）要求球已挂上，
        // 否则首次挂载时球会一直停在静态站姿、直到下一次亮屏/解锁广播才动起来。
        ballAttached = true
        loadCompanionAvatar(view, size)
        configureCompanionMotion()
        return true
    }

    /**
     * The system animation scale and the in-app accessibility preference are both authoritative.
     * Keep a static, visible pose when motion is reduced rather than hiding feedback or changing
     * the conversation state machine.
     */
    private fun companionMotionEnabled(): Boolean =
        // Read the setting observed above. ValueAnimator's cached scale can still hold the old
        // value inside this ContentObserver callback, leaving a stopped/running loop out of sync.
        Settings.Global.getFloat(contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f &&
            !io.deepseekharness.mobile.companion.CompanionStore(this).reduceMotion

    /**
     * 动画是否可以真的跑：在 [companionMotionEnabled]（系统动画开关 + 用户「减少动态」）之外，
     * 再要求**球此刻可见**——已挂上窗口、没被本应用自己的全屏界面盖住（[hiddenForHostApp]）、
     * 屏幕亮着且没有锁屏。不可见时撤销唯一的动画回调（含眨眼）。
     *
     * 不可见时保留当前姿态，减少动态效果时选用语义静态姿态；恢复以当前画面为起点衔接。
     */
    private fun companionSurfaceVisible(): Boolean =
        ballAttached && !avatarDestroyed && !hiddenForHostApp &&
            ballView?.let { it.isAttachedToWindow && it.isShown && it.windowVisibility == View.VISIBLE } == true

    private fun companionVisible(): Boolean =
        companionSurfaceVisible() &&
            (getSystemService(PowerManager::class.java)?.isInteractive == true) &&
            (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true)

    private fun companionMotionAllowed(): Boolean = companionVisible() && companionMotionEnabled()

    private fun reconcileCompanionPresentation() {
        // Becoming visible does not always dispatch attach, a screen broadcast or a new message.
        // Conversely, layout passes during an action must not rewind its clock or clear its cue.
        if (!companionMotionAllowed() || companionFrame == null) configureCompanionMotion()
    }

    private fun updateVisibleStaticPet() {
        // Hidden business updates change the director only; do not decode unseen atlases.
        if (companionVisible() && !companionMotionEnabled()) petDrawable?.setPose(petActing.still())
    }

    /** Reconfigure the current avatar after the user changes the accessibility preference. */
    private fun applyCompanionMotionPreference(): Boolean {
        if (ballView == null) return false
        if (!ballAttached || avatarDestroyed) return false
        configureCompanionMotion()
        return true
    }

    private fun configureCompanionMotion(resumeTimeline: Boolean = true) {
        val wasRunning=companionFrame!=null
        companionFrame?.let(hintHandler::removeCallbacks)
        companionFrame = null
        val drawable=petDrawable ?: return
        if (!companionMotionAllowed()) {
            drawable.ambientTickAllowed = false
            petPlayback.reset()
            updateVisibleStaticPet()
            return
        }
        drawable.ambientTickAllowed = true
        drawable.resumeLiveTick()
        val resumedAt=SystemClock.uptimeMillis()
        if(!wasRunning && resumeTimeline) {
            petActing.resume(resumedAt,drawable.currentPose)
        }
        petPowerSave=getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        companionFrame = object : Runnable {
            override fun run() {
                if (companionFrame !== this) return
                if(!companionSurfaceVisible()) {
                    companionFrame=null;petPlayback.reset();return
                }
                val now = SystemClock.uptimeMillis()
                val current=petActing.sample(now)
                companionFrameCount++
                lastCompanionFrameAt=now
                // Save power during ambient rest, not by turning hand gestures into a 5 FPS slideshow.
                drawable.setAnimatedPose(current, petPlayback, now, quietIdle = petPowerSave)
                // Held cels sleep until their next boundary. No mesh, separate blink tick or idle FPS loop.
                val delay=minOf(drawable.nextFrameDelayMs,petActing.untilStateChange(now))
                if(delay!=Long.MAX_VALUE) hintHandler.postAtTime(this,now+delay.coerceIn(1L,60_000L))
            }
        }
        companionFrame?.run()
    }

    /** Events get an immediate frame even when the ambient loop is resting. */
    private fun wakePetMotion() {
        val frame = companionFrame
        if (frame != null) { hintHandler.removeCallbacks(frame);hintHandler.post(frame) }
        // A transient invisible frame may have disposed the loop. The incoming event already
        // selected a new cue, so recovery must not call PetActing.resume() and erase that cue.
        else configureCompanionMotion(resumeTimeline = false)
    }

    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>?) {
        val frame = companionFrame
        val drawable = petDrawable
        writer.println("petMotion visible=${companionVisible()} surfaceVisible=${companionSurfaceVisible()} enabled=${companionMotionEnabled()} powerSave=$petPowerSave")
        writer.println("petMotion loop=${frame != null} queued=${if (Build.VERSION.SDK_INT >= 29 && frame != null) hintHandler.hasCallbacks(frame) else false} frames=$companionFrameCount ageMs=${if (lastCompanionFrameAt == 0L) -1 else SystemClock.uptimeMillis() - lastCompanionFrameAt}")
        writer.println("petMotion action=${drawable?.currentPose?.action} clip=${drawable?.displayedClipName} cel=${drawable?.currentCel?.frame} nextMs=${drawable?.nextFrameDelayMs}")
    }

    /** Decode only the idle cel atlas off the UI thread; other actions enter the bounded async cache. */
    private fun loadCompanionAvatar(view: View, size: Int) {
        val generation = ++avatarGeneration
        avatarExecutor.execute {
            val next = runCatching {
                val curStyle = getSharedPreferences("whale-interface",0).getString("style","cute")
                io.deepseekharness.mobile.overlay.CompanionPetDrawable(resources,size,avatarExecutor,hintHandler,curStyle=="pixel")
            }.onFailure {
                android.util.Log.w("WhalePet", "Failed to load companion avatar (size=$size)", it)
            }.getOrNull() ?: return@execute
            if (avatarDestroyed) { next.close(); return@execute }
            val posted = hintHandler.post {
                if (!avatarDestroyed && avatarGeneration == generation && ballView === view && ballAttached) {
                    val old = petDrawable
                    companionFrame?.let(hintHandler::removeCallbacks);companionFrame=null
                    petDrawable = next
                    if (old != null && old.isPixelTheme == next.isPixelTheme) next.retainVisibleFrom(old)
                    next.onAtlasReady = {
                        if (petDrawable === next && companionSurfaceVisible() && companionMotionEnabled()) wakePetMotion()
                    }
                    if (companionVisible() && !companionMotionEnabled()) next.setPose(petActing.still())
                    view.findViewById<android.widget.ImageView>(R.id.companion_avatar)?.let { iv ->
                        iv.setImageDrawable(next)
                        if (old == null && companionMotionEnabled()) {
                            iv.alpha = 0f; iv.scaleX = 0.86f; iv.scaleY = 0.86f
                            iv.animate().alpha(1f).scaleX(1f).scaleY(1f)
                                .setDuration(260L)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                                .start()
                        }
                    }
                    old?.close()
                    // Replacing a decoded image (initial load/resize) is not a lifecycle resume:
                    // keep an active acceptance/reply cue and its original clock.
                    configureCompanionMotion(resumeTimeline = false)
                } else { next.close() }
            }
            if (!posted) { next.close() }
        }
    }

    /** Called on the main thread after the user changes the size preference. */
    private fun applyCompanionSize(): Boolean {
        val view = ballView ?: return false
        if (!ballAttached || stopIfOverlayPermissionRevoked()) return false
        val metrics = resources.displayMetrics
        val size = (preferences.readSizeDp() * metrics.density).toInt().coerceAtLeast(1)
        val next = WindowManager.LayoutParams().apply { copyFrom(layoutParams) }
        val (x, y) = OverlayBallPolicy.resizedPosition(layoutParams.x, layoutParams.y, metrics.widthPixels, metrics.heightPixels, layoutParams.width, size)
        next.width = size; next.height = size; next.x = x; next.y = y
        if (runCatching { windowManager.updateViewLayout(view, next) }.isFailure) return false
        view.postOnAnimation { updateControlBounds() }
        layoutParams = next
        preferences.writePosition(x, y)
        dismissPetMenu()
        removeCompanionHint()
        bubbleChat.hide()
        loadCompanionAvatar(view, size)
        return true
    }

    private fun detachBall() {
        dismissPetMenu()
        reminderHints.clear()
        bubbleChat.hide()
        avatarGeneration++
        companionFrame?.let(hintHandler::removeCallbacks)
        companionFrame = null
        ballView?.findViewById<android.widget.ImageView>(R.id.companion_avatar)?.setImageDrawable(null)
        petDrawable?.close(); petDrawable = null
        ballView?.let { view ->
            ballAttached = false
            runCatching { windowManager.removeView(view) }
        }
        ballView = null
        io.deepseekharness.mobile.companion.PetControlProtection.update("pet",null)
    }

    /**
     * 悬浮球属于“离开应用后仍可呼出”的入口，不该压在自己的全屏界面上。保留窗口与
     * 前台服务，只把窗口变透明并改为不接收触摸；回到其他应用时立即恢复，无需重载头像。
     */
    private fun setHostAppForeground(hostForeground: Boolean) {
        val foreground=hostForeground && DeviceControlState.current.phase=="idle"
        if (hiddenForHostApp == foreground) return
        hiddenForHostApp = foreground
        if (foreground) {
            removeCompanionHint()
            dismissPetMenu()
            bubbleChat.hide()
        }
        val view = ballView
        if (view != null && ballAttached) {
            val next = WindowManager.LayoutParams().apply { copyFrom(layoutParams) }
            next.alpha = if (foreground) 0f else 1f
            next.flags = if (foreground) next.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else next.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (runCatching { windowManager.updateViewLayout(view, next) }.isSuccess) layoutParams = next
        }
        // 可见性变了：动画门控必须跟着重算。被本应用自己的全屏界面盖住时停帧（用户看不到球，
        // 动画纯属白烧电），回到其他应用时从保留的姿态衔接。
        runCatching { applyCompanionMotionPreference() }
        updateControlBounds()
    }

    /**
     * 触摸处理：短按打开对话、长按弹二级球、拖动移动球。
     *
     * 判定复用 [OverlayBallPolicy]，与单测覆盖的是同一套规则。
     */
    /** 仿荣耀任意门：全局拖拽文字/图片时，屏幕右侧边缘滑出半透明「鲸鱼记忆 / 鲸鱼分析」停靠接收栏。 */
    private fun showRightEdgeDropDock() {
        if (rightDropDock != null || !android.provider.Settings.canDrawOverlays(this)) return
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.argb(232, 13, 24, 42))
                setStroke(dp(1), android.graphics.Color.argb(140, 56, 189, 248))
                cornerRadii = floatArrayOf(dp(20).toFloat(), dp(20).toFloat(), 0f, 0f, 0f, 0f, dp(20).toFloat(), dp(20).toFloat())
            }
        }
        fun makeZone(title: String, subtitle: String, accentColor: Int, openChatAfter: Boolean): android.widget.TextView {
            val normalBg = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.argb(46, 56, 189, 248))
                cornerRadius = dp(14).toFloat()
            }
            val hoverBg = android.graphics.drawable.GradientDrawable().apply {
                setColor(accentColor)
                cornerRadius = dp(14).toFloat()
            }
            return android.widget.TextView(this).apply {
                text = "$title\n$subtitle"
                textSize = 11.5f
                setTextColor(android.graphics.Color.WHITE)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(6), dp(12), dp(6), dp(12))
                background = normalBg
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ).apply { setMargins(0, dp(4), 0, dp(4)) }
                setOnDragListener { _, ev ->
                    when (ev.action) {
                        android.view.DragEvent.ACTION_DRAG_STARTED -> io.deepseekharness.mobile.companion.WhaleDirectCaptureActivity.accepts(ev.clipDescription)
                        android.view.DragEvent.ACTION_DRAG_ENTERED -> {
                            background = hoverBg
                            WhaleMotion.feedback(this)
                            true
                        }
                        android.view.DragEvent.ACTION_DRAG_EXITED -> {
                            background = normalBg
                            true
                        }
                        android.view.DragEvent.ACTION_DROP -> {
                            background = normalBg
                            hideRightEdgeDropDock()
                            val dropPrompt = if (openChatAfter) extractDropAnalysisPrompt(ev) else null
                            val ok = io.deepseekharness.mobile.companion.WhaleDirectCaptureActivity.drop(this@OverlayBallService, ev)
                            if (openChatAfter && (ok || !dropPrompt.isNullOrBlank())) {
                                val promptText = dropPrompt?.takeIf { it.isNotBlank() } ?: "请帮我解读分析刚拖入收藏的内容"
                                Handler(Looper.getMainLooper()).postDelayed({
                                    runCatching {
                                        clearIdleCompanionBadge()
                                        bubbleChat.openWithDraft(promptText)
                                    }
                                }, 220L)
                            }
                            ok
                        }
                        android.view.DragEvent.ACTION_DRAG_ENDED -> {
                            hideRightEdgeDropDock()
                            true
                        }
                        else -> true
                    }
                }
            }
        }
        container.addView(makeZone("鲸鱼记忆", "松手收藏", android.graphics.Color.argb(220, 14, 165, 233), openChatAfter = false))
        container.addView(makeZone("鲸鱼分析", "松手解读", android.graphics.Color.argb(220, 99, 102, 241), openChatAfter = true))
        val dockParams = WindowManager.LayoutParams(
            dp(78),
            dp(196),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
        }
        runCatching {
            windowManager.addView(container, dockParams)
            rightDropDock = container
        }
    }

    private fun extractDropAnalysisPrompt(ev: android.view.DragEvent): String {
        return runCatching {
            val clip = ev.clipData ?: return@runCatching "请帮我解读分析刚拖入收藏的内容"
            val texts = mutableListOf<String>()
            var uriCount = 0
            var hasImage = ev.clipDescription?.hasMimeType("image/*") == true
            for (i in 0 until minOf(clip.itemCount, 10)) {
                val item = clip.getItemAt(i)
                val directText = item.text?.toString()?.trim().orEmpty()
                if (directText.isNotEmpty()) {
                    texts.add(directText)
                } else if (item.uri != null) {
                    uriCount++
                    val mime = runCatching { contentResolver.getType(item.uri) }.getOrNull().orEmpty()
                    if (mime.startsWith("image/")) hasImage = true
                } else {
                    val coerced = runCatching { item.coerceToText(this@OverlayBallService)?.toString()?.trim() }.getOrNull().orEmpty()
                    if (coerced.isNotEmpty() && !coerced.startsWith("content://")) texts.add(coerced)
                }
            }
            val joined = texts.joinToString("\n").trim()
            when {
                joined.isNotEmpty() -> "请帮我解读分析以下刚拖入的内容：\n" + joined.take(1500)
                uriCount > 0 -> {
                    val label = ev.clipDescription?.label?.toString()?.trim().orEmpty()
                    val kind = if (hasImage) "图片" else "文件"
                    if (label.isNotEmpty()) "请帮我解读分析刚拖入的$kind「$label」（已同步收入鲸鱼记忆）"
                    else "请帮我解读分析刚拖入的${if (uriCount > 1) "${uriCount}个" else ""}$kind（已同步收入鲸鱼记忆）"
                }
                else -> "请帮我解读分析刚拖入收藏的内容"
            }
        }.getOrDefault("请帮我解读分析刚拖入收藏的内容")
    }

    private fun hideRightEdgeDropDock() {
        val dock = rightDropDock ?: return
        rightDropDock = null
        runCatching { windowManager.removeView(dock) }
    }

    private val cachedTouchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private var dragLayoutPending = false
    private var hoverPickArmed = false
    private var hoverAnchorX = 0f
    private var hoverAnchorY = 0f
    private var hoverPickRunnable: Runnable? = null

    private fun cancelHoverPick(view: View? = ballView) {
        hoverPickRunnable?.let { hintHandler.removeCallbacks(it) }
        hoverPickRunnable = null
        if (hoverPickArmed) {
            hoverPickArmed = false
            view?.findViewById<TextView>(R.id.companion_drop_hint)?.visibility = View.GONE
        }
    }

    private fun saveExtractedBitmapToGallery(bmp: android.graphics.Bitmap): Boolean = runCatching {
        val filename = "Whale_${System.currentTimeMillis()}.jpg"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_PICTURES}/WhaleAssistant")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            contentResolver.openOutputStream(uri)?.use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
            } ?: return false
            values.clear()
            values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            true
        } else {
            val dir = java.io.File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "WhaleAssistant").apply { mkdirs() }
            java.io.File(dir, filename).outputStream().use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
            }
            true
        }
    }.getOrDefault(false)

    /** 拖宠即问轮盘菜单（Radial Action Wheel）：自动区分完整图片/链接/文字并弹出主题原生 6 键矢量图标轮盘。 */
    private fun showDragToAskRadialWheel(
        dropX: Int,
        dropY: Int,
        target: DeepSeekAccessibilityService.DragPickTarget?,
        capturedBitmap: android.graphics.Bitmap?,
    ) {
        dismissRadialWheel()
        val ui = io.deepseekharness.mobile.companion.PetUi(this)
        val hasCapturedBmp = capturedBitmap != null && !capturedBitmap.isRecycled
        val kind = when {
            target?.targetKind == "image" -> "image"
            target?.targetKind == "link" -> "link"
            hasCapturedBmp && (target == null || target.bestHitText.isBlank()) -> "image"
            else -> "text"
        }
        val appLabel = target?.packageName?.let { pkg ->
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }?.takeIf(String::isNotBlank) ?: target?.packageName?.substringAfterLast('.') ?: "屏幕识图"

        val hasBmp = capturedBitmap != null && !capturedBitmap.isRecycled
        val centerTitle = when (kind) {
            "image" -> if (target?.imageBounds != null) "完整图片" else "画面识图"
            "link" -> "提取链接"
            else -> appLabel.take(6)
        }
        val centerSubtitle = when (kind) {
            "image" -> if (hasBmp) "${capturedBitmap!!.width}×${capturedBitmap.height}" else appLabel.take(10)
            "link" -> {
                val url = target?.extractedUrl.orEmpty()
                runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull()
                    ?.takeIf(String::isNotBlank)
                    ?: target?.linkTitle?.take(10)
                    ?: "链接卡片"
            }
            else -> target?.bestHitText?.take(10)?.ifBlank { "指中文字" } ?: "指中内容"
        }

        val Icon = io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind::class.java
        val actions = when (kind) {
            "image" -> listOf(
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("ask_image", "识图解读", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.SPARKLE, primary = true),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("search_image", "以图搜源", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.IMAGE_SEARCH),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("ocr_image", "提取文字", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.OCR),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("save_image", "保存图片", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.SAVE_IMAGE),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("free_ask", "自由提问", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.ASK_FREE),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("close", "关闭", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.CLOSE, muted = true),
            )
            "link" -> listOf(
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("sum_link", "总结链接", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.LINK_SUMMARY, primary = true),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("copy_link", "复制链接", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.COPY_LINK),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("verify_link", "深度查证", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.VERIFY),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("save_know", "存资料库", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.BOOKMARK),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("free_ask", "自由提问", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.ASK_FREE),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("close", "关闭", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.CLOSE, muted = true),
            )
            else -> listOf(
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("explain", "解释总结", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.SPARKLE, primary = true),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("translate", "精准翻译", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.TRANSLATE),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("verify", "核实真伪", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.VERIFY),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("save_mem", "存记忆", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.BOOKMARK),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("free_ask", "自由提问", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.ASK_FREE),
                io.deepseekharness.mobile.companion.RadialDragAskWheelView.WheelAction("close", "关闭", io.deepseekharness.mobile.companion.RadialDragAskWheelView.IconKind.CLOSE, muted = true),
            )
        }
        @Suppress("UNUSED_VARIABLE")
        val _keepIconRef = Icon

        fun encodeImage(): String? = runCatching {
            val bmp = capturedBitmap ?: return null
            if (bmp.isRecycled) return null
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, baos)
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull()

        fun sendToChat(question: String, attachImage: Boolean = true) {
            val imgUrl = if (attachImage) encodeImage() else null
            val urlLine = target?.extractedUrl?.let { "\n提取链接：$it" }.orEmpty()
            val ctxLine = target?.mergedContext?.takeIf(String::isNotBlank)?.let { "\n$it" }.orEmpty()
            val prompt = "$question\n\n来源应用：$appLabel$urlLine$ctxLine"
            runCatching {
                val payload = org.json.JSONObject().put("action", "ask").put("prompt", prompt)
                if (imgUrl != null) payload.put("image", imgUrl)
                io.deepseekharness.mobile.companion.WhaleAppControlBus.emit(payload)
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
        }

        val wheel = io.deepseekharness.mobile.companion.RadialDragAskWheelView(
            context = this,
            ui = ui,
            anchorX = dropX.toFloat(),
            anchorY = dropY.toFloat(),
            centerTitle = centerTitle,
            centerSubtitle = centerSubtitle,
            previewBitmap = if (kind == "image" && hasBmp) capturedBitmap else null,
            actions = actions,
            onSelect = { act ->
                dismissRadialWheel()
                var handedOffBitmap = false
                try {
                when (act.id) {
                    "close" -> Unit
                    "free_ask" -> {
                        handedOffBitmap = true
                        val preHit = target?.let { it.packageName to it.mergedContext }
                        showDragToAskMenu(dropX, dropY, preHit, capturedBitmap)
                    }
                    "save_image" -> {
                        val ok = if (hasBmp) saveExtractedBitmapToGallery(capturedBitmap!!) else false
                        android.widget.Toast.makeText(
                            this,
                            if (ok) "已保存完整图片到相册 Pictures/WhaleAssistant" else "暂未捕获到可保存的图片，请确认无障碍已开启",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                    "copy_link" -> {
                        val toCopy = target?.extractedUrl?.takeIf(String::isNotBlank)
                            ?: target?.linkTitle?.takeIf(String::isNotBlank)
                            ?: target?.bestHitText.orEmpty()
                        if (toCopy.isNotBlank()) {
                            val cm = getSystemService(android.content.ClipboardManager::class.java)
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("WhaleLink", toCopy))
                            android.widget.Toast.makeText(this, "已复制：${toCopy.take(48)}", android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            android.widget.Toast.makeText(this, "未检测到明文链接，可点「总结链接」联网反查", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    "ask_image" -> sendToChat("请详细解读这张完整图片的内容、细节与核心信息，并给出实用建议：", attachImage = true)
                    "search_image" -> sendToChat("请调用 whale_image_search 对这张完整图片进行以图搜图/搜同款/找原图出处，并把匹配结果与链接整理给我：", attachImage = true)
                    "ocr_image" -> sendToChat("请精准提取这张完整图片中的全部文字，按原排版整理输出，并概括重点：", attachImage = true)
                    "sum_link" -> sendToChat("请优先抓取并深度总结这个链接或卡片的核心内容与关键要点（若无明文 URL 则用 whale_web_search 按标题反查原文）：", attachImage = hasBmp)
                    "verify_link" -> sendToChat("请联网核查这个链接/文章提到的观点、数据与出处真伪，给出客观查证结论：", attachImage = hasBmp)
                    "save_know" -> sendToChat("请整理这段链接/卡片的标题、网址与核心要点，并调用 whale_knowledge_save 帮我存入本地资料库：", attachImage = hasBmp)
                    "explain" -> sendToChat("请用通俗清晰的话帮我解释并总结指中的这段内容：", attachImage = hasBmp)
                    "translate" -> sendToChat("请将指中的内容精准自然地翻译成中文（若已是中文则译为地道英文），保留专有名词：", attachImage = false)
                    "verify" -> sendToChat("请联网核实指中这段信息的真实性与最新进展，指出可能的误区：", attachImage = hasBmp)
                    "save_mem" -> sendToChat("请提炼指中内容的重点，并调用 whale_memory_save 帮我记住：", attachImage = false)
                }
                } finally {
                    if (!handedOffBitmap) {
                        capturedBitmap?.let { if (!it.isRecycled) it.recycle() }
                    }
                }
            },
            onDismiss = {
                dismissRadialWheel()
                capturedBitmap?.let { if (!it.isRecycled) it.recycle() }
            },
        )

        val overlayType = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        runCatching {
            windowManager.addView(wheel, params)
            radialWheelView = wheel
        }.onFailure {
            // 极端系统限制下回退到原追问卡片
            val preHit = target?.let { it.packageName to it.mergedContext }
            showDragToAskMenu(dropX, dropY, preHit, capturedBitmap)
        }
    }

    /** 拖宠即问（Drag-to-Ask）：主题原生悬浮追问卡片，支持自由输入任意问题与横向快捷胶囊。 */
    private fun showDragToAskMenu(
        dropX: Int,
        dropY: Int,
        preHit: Pair<String, String>? = null,
        preBitmap: android.graphics.Bitmap? = null,
    ) {
        val ui = io.deepseekharness.mobile.companion.PetUi(this)
        val hit = preHit ?: DeepSeekAccessibilityService.extractContextAt(dropX, dropY)
        val appLabel = hit?.first?.let { pkg ->
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }?.takeIf(String::isNotBlank) ?: if (hit != null) hit.first.substringAfterLast('.') else "视觉看屏"
        val previewText = hit?.second?.replace("【指中内容】", "")?.trim()
            ?: "未检测到纯文本（图片、网页或游戏画面），发送后将自动截取坐标 ($dropX, $dropY) 附近画面识别。"

        var dialogRef: android.app.AlertDialog? = null
        var capturedBitmap: android.graphics.Bitmap? = preBitmap
        var attachVisual = true

        fun encodeCapturedImage(): String? = runCatching {
            val bmp = capturedBitmap ?: return null
            if (bmp.isRecycled) return null
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos)
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull()

        fun dispatchAsk(question: String) {
            val imgDataUrl = if (attachVisual) encodeCapturedImage() else null
            val cleanQ = question.trim().ifEmpty {
                if (imgDataUrl != null) "请结合这张屏幕画面与内容，判断我最可能需要什么帮助并直接给出实用解答："
                else "请结合我指中的这段屏幕内容，判断我最可能需要什么帮助并直接给出实用解答："
            }
            val linkHint = "\n（注：若画面或文字是微信链接卡片、公众号文章、小红书笔记或商品图但未直接显示 URL，请先根据标题/作者/画面特征调用 whale_web_search 或 whale_image_search 联网检索原文与同款，再给出完整解答。）"
            val prompt = if (hit != null) {
                "$cleanQ\n\n来源应用：$appLabel\n${hit.second}$linkHint"
            } else if (imgDataUrl != null) {
                "$cleanQ（已附上当前屏幕画面，来源：$appLabel）"
            } else {
                "$cleanQ（请先截取当前屏幕并重点查看坐标 ($dropX, $dropY) 附近的内容）"
            }
            dialogRef?.dismiss()
            runCatching {
                val payload = org.json.JSONObject().put("action", "ask").put("prompt", prompt)
                if (imgDataUrl != null) payload.put("image", imgDataUrl)
                io.deepseekharness.mobile.companion.WhaleAppControlBus.emit(payload)
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.shape(ui.surface, 24, ui.line)
            setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16))
            elevation = ui.dp(12).toFloat()
        }

        // 1. 顶部栏：桌宠头像 + 标题 + 来源胶囊 + 关闭
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            io.deepseekharness.mobile.companion.PetPortrait(this, ui, R.drawable.ic_pet_whale),
            LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)).apply { marginEnd = ui.dp(10) },
        )
        header.addView(
            TextView(this).apply {
                text = "拖宠即问"
                textSize = 16.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ui.ink)
            },
            LinearLayout.LayoutParams(-2, -2),
        )
        header.addView(
            TextView(this).apply {
                text = appLabel.take(12)
                textSize = 11.5f
                setTextColor(ui.accent)
                background = ui.shape(ui.soft, 999, ui.line)
                setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3))
            },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.dp(8) },
        )
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(
            TextView(this).apply {
                text = "✕"
                textSize = 15f
                setTextColor(ui.muted)
                gravity = Gravity.CENTER
                setOnClickListener { dialogRef?.dismiss() }
            },
            LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)),
        )
        card.addView(header, LinearLayout.LayoutParams(-1, -2))

        // 2. 捕获内容预览块
        val previewBox = TextView(this).apply {
            text = previewText
            textSize = 13f
            setTextColor(ui.muted)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(ui.dp(2).toFloat(), 1f)
            background = ui.shape(ui.canvas, 14, ui.line)
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        // 2a. 实时捕获的图片/视频画面缩略图 + 附带画面开关
        val thumbRow = FrameLayout(this).apply {
            visibility = View.GONE
            background = ui.shape(ui.canvas, 14, ui.line)
            clipToOutline = true
        }
        val thumbView = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        }
        val attachBadge = TextView(this).apply {
            text = "附带画面 ✓"
            textSize = 11.5f
            setTextColor(ui.onPrimary)
            background = ui.shape(ui.primary, 999)
            setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
            setOnClickListener {
                attachVisual = !attachVisual
                text = if (attachVisual) "附带画面 ✓" else "仅发文字"
                alpha = if (attachVisual) 1f else 0.55f
                thumbView.alpha = if (attachVisual) 1f else 0.35f
            }
        }
        thumbRow.addView(thumbView, FrameLayout.LayoutParams(-1, ui.dp(126)))
        thumbRow.addView(
            attachBadge,
            FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
                setMargins(0, 0, ui.dp(8), ui.dp(8))
            },
        )
        card.addView(thumbRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        card.addView(previewBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })

        if (preBitmap != null && !preBitmap.isRecycled) {
            thumbView.setImageBitmap(preBitmap)
            thumbRow.visibility = View.VISIBLE
            if (hit == null) previewBox.visibility = View.GONE
        }

        // 3. 自由追问输入栏 + 发送按钮
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = android.widget.EditText(this).apply {
            hint = "随便问点什么…（留空直接智能解读）"
            setHintTextColor(ui.muted)
            setTextColor(ui.ink)
            textSize = 14f
            maxLines = 2
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = ui.shape(ui.canvas, 16, ui.line)
            setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                    dispatchAsk(text?.toString().orEmpty())
                    true
                } else false
            }
        }
        val sendBtn = TextView(this).apply {
            text = "发送"
            textSize = 13.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ui.onPrimary)
            gravity = Gravity.CENTER
            background = ui.shape(ui.primary, 16)
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            setOnClickListener { dispatchAsk(input.text?.toString().orEmpty()) }
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(8) })
        inputRow.addView(sendBtn, LinearLayout.LayoutParams(-2, -2))
        card.addView(inputRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })

        // 4. 横向滚动快捷意图胶囊（不占高度，一键触发）
        val chipsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val quickChips = listOf(
            "识图 / 找同款" to { dispatchAsk("请仔细识别这张画面里的物体、商品、视频场景或文字，并帮我分析或查同款：") },
            "翻译解释" to { dispatchAsk("请简明翻译或通俗解释这段屏幕内容：") },
            "高情商回复" to { dispatchAsk("请针对这段内容帮我拟 3 条自然、高情商的回复：") },
            "比价避坑" to { dispatchAsk("请帮我联网核查这段内容的真伪或全网比价避坑：") },
            "提炼要点" to { dispatchAsk("请用 3 条精炼要点提炼核心信息：") },
            "存资料库" to {
                dialogRef?.dismiss()
                if (hit != null) {
                    io.deepseekharness.mobile.companion.CompanionKnowledgeStore(applicationContext)
                        .add("[拖宠即问 · $appLabel]\n${hit.second}", source = "shared_text")
                    Toast.makeText(applicationContext, "已存入资料库", Toast.LENGTH_SHORT).show()
                } else {
                    dispatchAsk("请截取当前屏幕并把核心内容存入资料库")
                }
            },
            "转待办" to {
                dialogRef?.dismiss()
                if (hit != null) {
                    val title = previewText.lineSequence().firstOrNull()?.take(36).orEmpty().ifBlank { "屏幕待办" }
                    val req = org.json.JSONObject()
                        .put("action", "create")
                        .put("operationId", UUID.randomUUID().toString())
                        .put("title", title)
                        .put("note", hit.second.take(300))
                    io.deepseekharness.mobile.companion.UnifiedUnderstandingStore.open(applicationContext)
                        .use { it.queue.secretary.execute(req, owner = "whale-drag-ask") }
                    Toast.makeText(applicationContext, "已加入秘书待办", Toast.LENGTH_SHORT).show()
                } else {
                    dispatchAsk("请截取当前屏幕并提取待办事项")
                }
            },
        )
        quickChips.forEachIndexed { idx, (label, onTap) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(ui.ink)
                background = ui.shape(ui.soft, 999, ui.line)
                setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
                setOnClickListener { onTap() }
            }
            chipsStrip.addView(chip, LinearLayout.LayoutParams(-2, -2).apply {
                if (idx > 0) marginStart = ui.dp(7)
            })
        }
        val chipsScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsStrip, FrameLayout.LayoutParams(-2, -2))
        }
        card.addView(chipsScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(11) })

        val wrapper = FrameLayout(this).apply {
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
            addView(card, FrameLayout.LayoutParams(-1, -2))
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setView(wrapper)
            .setCancelable(true)
            .create()
        dialogRef = dialog
        dialog.setOnDismissListener {
            capturedBitmap?.let { if (!it.isRecycled) it.recycle() }
            capturedBitmap = null
        }
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setType(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            )
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        runCatching {
            dialog.show()
            dialog.window?.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            )
            dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        }.onFailure {
            Toast.makeText(applicationContext, previewText.take(48), Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleTouch(view: View, event: MotionEvent, size: Int): Boolean {
        val slop = cachedTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelSnapSpring()
                dragVelocityTracker?.recycle()
                dragVelocityTracker = android.view.VelocityTracker.obtain().also { it.addMovement(event) }
                petActing.dragging = false
                pinching = false
                dragLayoutPending = false
                cancelHoverPick(view)
                // 运行期复查权限：球还在屏幕上、用户仍然点得到，说明权限可能是在本服务运行期间
                // 被撤销的（部分 ROM 不杀进程也不摘窗口）。此时立即收尾并吞掉本次触摸，
                // 不留「球还在、通知也在」的假象。
                if (stopIfOverlayPermissionRevoked()) return true
                touchStartX = event.rawX
                touchStartY = event.rawY
                touchStartAt = SystemClock.uptimeMillis()
                initialX = layoutParams.x
                initialY = layoutParams.y
                longPressFired = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                dragVelocityTracker?.addMovement(event)
                val deltaX = event.rawX - touchStartX
                val deltaY = event.rawY - touchStartY
                // 双指捏合无级缩放桌宠大小（44dp–160dp）
                if (event.pointerCount >= 2) {
                    val dx = event.getX(0) - event.getX(1)
                    val dy = event.getY(0) - event.getY(1)
                    val span = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(10f)
                    if (!pinching) {
                        pinching = true
                        longPressFired = true
                        pinchStartSpan = span
                        pinchStartDp = preferences.readSizeDp()
                        pinchCurrentDp = pinchStartDp
                    } else if (pinchStartSpan > 10f) {
                        val nextDp = (pinchStartDp * (span / pinchStartSpan)).toInt().coerceIn(
                            io.deepseekharness.mobile.overlay.OverlayBallPreferences.MIN_SIZE_DP,
                            io.deepseekharness.mobile.overlay.OverlayBallPreferences.MAX_SIZE_DP,
                        )
                        if (kotlin.math.abs(nextDp - pinchCurrentDp) >= 2) {
                            pinchCurrentDp = nextDp
                            preferences.writeSizeDp(nextDp)
                            applyCompanionSizePreference()
                        }
                        view.findViewById<android.widget.TextView>(R.id.companion_drop_hint)?.let { hint ->
                            hint.text = "${pinchCurrentDp}dp"
                            hint.visibility = View.VISIBLE
                        }
                    }
                    return true
                }
                if (pinching) return true
                // 长按已弹出菜单后不再拖动：此时 ACTION_UP 会直接返回，跳过吸附与落盘，
                // 这样从长按直接松手不会意外移动桌宠。
                if (!longPressFired && (petActing.dragging || !OverlayBallPolicy.isClick(deltaX, deltaY, slop))) {
                    if (!petActing.dragging) {
                        petActing.dragging = true
                        wakePetMotion()
                    }
                    dragVelocityTracker?.let { vt ->
                        runCatching {
                            vt.computeCurrentVelocity(1000)
                            petDrawable?.setDragVelocity(vt.xVelocity)
                        }
                    }
                    val metrics = resources.displayMetrics
                    val (x, y) = OverlayBallPolicy.clampPosition(
                        initialX + deltaX.toInt(),
                        initialY + deltaY.toInt(),
                        metrics.widthPixels, metrics.heightPixels, size,
                    )
                    if (x != layoutParams.x || y != layoutParams.y) {
                        layoutParams.x = x
                        layoutParams.y = y
                        if (!dragLayoutPending) {
                            dragLayoutPending = true
                            val host = ballView
                            if (host != null) {
                                // 热拖动帧内仅更新桌宠自身窗口，杜绝每帧多次跨进程 IPC 与 requestLayout 引发卡顿
                                host.postOnAnimation {
                                    dragLayoutPending = false
                                    if (ballView === host && host.isAttachedToWindow) {
                                        runCatching { windowManager.updateViewLayout(host, layoutParams) }
                                    }
                                }
                            } else {
                                dragLayoutPending = false
                            }
                        }
                    }
                    // 320ms 停顿拾取防误触：仅在屏幕中间区域静止悬停时激活「拖宠即问」
                    val inContentZone = event.rawX > metrics.widthPixels * 0.14f && event.rawX < metrics.widthPixels * 0.86f
                    val movedSinceAnchor = kotlin.math.hypot((event.rawX - hoverAnchorX).toDouble(), (event.rawY - hoverAnchorY).toDouble())
                    val hoverThresholdPx = 12f * resources.displayMetrics.density
                    if (!inContentZone) {
                        cancelHoverPick(view)
                        hoverAnchorX = event.rawX
                        hoverAnchorY = event.rawY
                    } else if (movedSinceAnchor > hoverThresholdPx || hoverPickRunnable == null) {
                        cancelHoverPick(view)
                        hoverAnchorX = event.rawX
                        hoverAnchorY = event.rawY
                        val r = Runnable {
                            if (petActing.dragging && !pinching && !longPressFired) {
                                hoverPickArmed = true
                                WhaleMotion.feedback(view)
                                view.findViewById<TextView>(R.id.companion_drop_hint)?.let { hint ->
                                    hint.text = "松手识别此处"
                                    hint.visibility = View.VISIBLE
                                }
                            }
                        }
                        hoverPickRunnable = r
                        hintHandler.postDelayed(r, 320L)
                    }
                } else if (!longPressFired &&
                    OverlayBallPolicy.isLongPress(
                        deltaX, deltaY, slop,
                        SystemClock.uptimeMillis() - touchStartAt,
                        ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                ) {
                    // 拖动分支先被 isClick 排除，走到这里说明手指基本没动；
                    // 按住不动的期间收不到新的 MOVE 事件，靠这一次到达阈值时弹出菜单。
                    longPressFired = true
                    view.performLongClick()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pinching && event.pointerCount <= 2) {
                    preferences.writeSizeDp(pinchCurrentDp)
                    applyCompanionSizePreference()
                    view.findViewById<android.widget.TextView>(R.id.companion_drop_hint)?.visibility = View.GONE
                    WhaleMotion.feedback(view)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (pinching) {
                    pinching = false
                    view.findViewById<android.widget.TextView>(R.id.companion_drop_hint)?.visibility = View.GONE
                    return true
                }
                val wasDraggingPet = petActing.dragging
                petActing.dragging = false
                dragLayoutPending = false
                petDrawable?.clearDragVelocity()
                if (wasDraggingPet) petDrawable?.triggerLandingBounce()
                wakePetMotion()
                val deltaX = event.rawX - touchStartX
                val deltaY = event.rawY - touchStartY
                if (longPressFired) return true
                val held = SystemClock.uptimeMillis() - touchStartAt
                if (OverlayBallPolicy.isLongPress(
                        deltaX, deltaY, slop, held,
                        ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                ) {
                    view.performLongClick()
                    return true
                }
                if (OverlayBallPolicy.isClick(deltaX, deltaY, slop)) {
                    WhaleMotion.feedback(view)
                    view.performClick()
                } else {
                    val triggerDragAsk = hoverPickArmed
                    val dropX = event.rawX.toInt()
                    val dropY = event.rawY.toInt()
                    cancelHoverPick(view)
                    // 拖动结束：结合松手速度惯性预测落点，弹簧物理吸附边缘并带微挤压回弹
                    val metrics = resources.displayMetrics
                    var vx = 0f
                    var vy = 0f
                    dragVelocityTracker?.let { vt ->
                        vt.addMovement(event)
                        vt.computeCurrentVelocity(1000)
                        vx = vt.xVelocity
                        vy = vt.yVelocity
                        vt.recycle()
                    }
                    dragVelocityTracker = null
                    val projectedX = (layoutParams.x + (vx * 0.12f).toInt())
                    val projectedY = (layoutParams.y + (vy * 0.10f).toInt())
                    val (_, clampedY) = OverlayBallPolicy.clampPosition(projectedX, projectedY, metrics.widthPixels, metrics.heightPixels, size)
                    val targetX = OverlayBallPolicy.snapToEdge(projectedX, metrics.widthPixels, size)
                    if (triggerDragAsk) {
                        layoutParams.x = targetX
                        layoutParams.y = clampedY
                        runCatching { windowManager.updateViewLayout(ballView, layoutParams) }
                        preferences.writePosition(layoutParams.x, layoutParams.y)
                    } else {
                        animateSnapToEdgeWithSpring(ballView, targetX, clampedY)
                    }
                    if (triggerDragAsk) {
                        // 从 WindowManager 层级彻底透明隐藏桌宠并等待 SurfaceFlinger 提交两帧（140ms），确保截屏零桌宠遮挡
                        val host = ballView
                        val preTarget = DeepSeekAccessibilityService.extractDragTargetAt(dropX, dropY)
                        if (host != null) {
                            host.alpha = 0f
                            host.visibility = View.INVISIBLE
                            layoutParams.alpha = 0f
                            runCatching { windowManager.updateViewLayout(host, layoutParams) }
                        }
                        hintHandler.postDelayed({
                            DeepSeekAccessibilityService.captureVisualAt(dropX, dropY, exactBounds = preTarget?.imageBounds) { bmp ->
                                hintHandler.post {
                                    if (host != null && ballView === host) {
                                        layoutParams.alpha = 1f
                                        host.alpha = 1f
                                        host.visibility = View.VISIBLE
                                        runCatching { windowManager.updateViewLayout(host, layoutParams) }
                                    }
                                    showDragToAskRadialWheel(dropX, dropY, preTarget, bmp)
                                }
                            }
                        }, 140L)
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {cancelHoverPick(view);dragVelocityTracker?.recycle();dragVelocityTracker=null;petDrawable?.clearDragVelocity();pinching=false;dragLayoutPending=false;longPressFired=false;petActing.dragging=false;wakePetMotion();return true}
        }
        return false
    }

    /**
     * 短按：经 [PendingIntent] 转到 [KeepAliveEntryActivity]。
     *
     * 不直接 startActivity —— Android 10+ 限制后台启动 Activity，从 overlay 直接起
     * 会被静默丢弃。也不直接重建管理页：那会破坏正在显示的
     * HarnessActivity 并撤销会话凭据。
     */
    private fun openHarness(sessionId: String? = null) {
        val intent = Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION_ID, sessionId).putExtra(MainActivity.EXTRA_SHOW_HARNESS, MainHarnessSurface.hasOwnedSurface()).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        val pending = PendingIntent.getActivity(
            this,
            if (sessionId == null) 0 else 164,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { pending.send() }
    }

    /** Explicit main-workspace handoff.  It closes the competing overlay page, not Harness. */
    private fun resumeCompanionSession(sessionId: String): Boolean {
        if (conversationView != null || conversationOpening) detachConversation()
        return bubbleChat.resumeSession(sessionId)
    }

    private fun toggleConversation() {
        bubbleChat.hide()
        if (conversationView != null || conversationOpening) {
            detachConversation()
        } else {
            conversationOpening = true
            val request = ++conversationRequest
            Thread({
                // 启动阶段运行时可能占着锁好几秒；绝不能在悬浮球 UI 线程上等待。
                val access = RuntimeHost.controllerOrNull()?.let {
                    runCatching { it.openHarnessAccess() }.getOrNull()
                }
                Handler(Looper.getMainLooper()).post {
                    if (request != conversationRequest || activeService !== this) return@post
                    conversationOpening = false
                    if (!stopIfOverlayPermissionRevoked()) showConversation(access)
                }
            }, "dsh-overlay-access").start()
        }
    }

    /** The small window uses the same authenticated local page as the full Harness screen. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun showConversation(access: HarnessAccess?) {
        // 同一时刻只应有一个「展开物」：小窗打开时收起二级球，否则按钮会浮在小窗之上，
        // 用户点哪里都像在跟另一个界面打架。
        dismissPetMenu()
        val metrics = resources.displayMetrics
        val (width, height) = conversationSize(metrics.widthPixels, metrics.heightPixels)
        val (x, y) = OverlayBallPolicy.menuPosition(
            layoutParams.x, layoutParams.y, layoutParams.width,
            width, height, metrics.widthPixels, metrics.heightPixels,
        )
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(overlayColor(R.color.overlay_panel_background))
                cornerRadius = dp(18).toFloat()
            }
            elevation = dp(4).toFloat()
            clipToOutline = true
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnTouchListener(object : View.OnTouchListener {
                var startX = 0f
                var startY = 0f
                var panelX = 0
                var panelY = 0

                override fun onTouch(view: View, event: MotionEvent): Boolean {
                    val params = conversationParams ?: return false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = event.rawX
                            startY = event.rawY
                            panelX = params.x
                            panelY = params.y
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val screen = resources.displayMetrics
                            params.x = (panelX + (event.rawX - startX).toInt())
                                .coerceIn(0, (screen.widthPixels - params.width).coerceAtLeast(0))
                            params.y = (panelY + (event.rawY - startY).toInt())
                                .coerceIn(0, (screen.heightPixels - params.height).coerceAtLeast(0))
                            conversationView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                        }
                    }
                    return true
                }
            })
        }
        header.addView(TextView(this).apply {
            tag = R.string.overlay_conversation_title
            text = overlayString(R.string.overlay_conversation_title)
            setTextColor(overlayColor(R.color.overlay_panel_foreground))
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(16), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(56), 1f))
        header.addView(conversationAction(R.string.overlay_conversation_expand) {
            // 小窗可能跨越 Harness 的停止/自动重启而继续存在；这里不能重放 showConversation
            // 捕获的旧 access，否则通知或悬浮球会把已失效的 Basic Auth 重新授权给入口页。
            detachConversation()
            Thread({
                val currentAuthorization = RuntimeHost.controllerOrNull()?.let { controller ->
                    runCatching { controller.authorizeHarnessAccess() }.getOrNull()
                }
                Handler(Looper.getMainLooper()).post {
                    if (activeService !== this) {
                        currentAuthorization?.let { AppAuthenticationState.revokeHarness(it) }
                        return@post
                    }
                    openHarness()
                }
            }, "dsh-overlay-expand").start()
        })
        header.addView(conversationAction(R.string.overlay_conversation_close) { detachConversation() })
        frame.addView(header)

        val body = FrameLayout(this)
        frame.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val origin = HarnessOrigin.parse(access?.url)
        val cookie = access?.password?.let { runCatching { HarnessSessionCookie.authenticated(it) }.getOrNull() }
        if (access == null || origin == null || cookie == null) {
            body.addView(TextView(this).apply {
                tag = R.string.overlay_conversation_unavailable
                text = overlayString(R.string.overlay_conversation_unavailable)
                setTextColor(overlayColor(R.color.overlay_panel_foreground))
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(16), dp(24), dp(16))
                setOnClickListener {
                    detachConversation()
                    openHarness()
                }
            }, FrameLayout.LayoutParams(-1, -1))
        } else {
            val web = WebView(this)
            // 主题与主屏共用同一份 HarnessThemeBridge；透明 WebView 才能让图片/视频背景层显示。
            web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                // SAF grants access only to the user's selected content:// URI.
                allowContentAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                // DeepSeek account login opens an about:blank popup and assigns its location
                // asynchronously.  The popup is kept detached and JavaScript-disabled below;
                // only the exact authorize URL is handed to the system browser.
                setSupportMultipleWindows(true)
                safeBrowsingEnabled = true
                textZoom = AppTextScale.percentOf(resources.configuration.fontScale)
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(web, false)
            }
            val error = TextView(this).apply {
                tag = R.string.harness_page_failed
                text = overlayString(R.string.harness_page_failed)
                setTextColor(overlayColor(R.color.overlay_panel_foreground))
                gravity = Gravity.CENTER
                setBackgroundColor(overlayColor(R.color.overlay_panel_background))
                setPadding(dp(24), dp(16), dp(24), dp(16))
                visibility = View.GONE
            }
            body.addView(web, FrameLayout.LayoutParams(-1, -1))
            body.addView(error, FrameLayout.LayoutParams(-1, -1))
            conversationWebView = web
            conversationError = error
            web.webViewClient = HarnessRestrictedWebViewClient(
                origin, access.username, access.password,
                onDeepSeekAuthorization = ::openDeepSeekAuthorization,
                onMainFrameFailure = { if (conversationWebView === web) error.visibility = View.VISIBLE },
                onRendererGone = { detachConversation() },
                onMainFrameLoaded = { },
            )
            web.webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    // Only a real click in this live conversation may open the transport page.
                    if (view !== conversationWebView || !isUserGesture || resultMsg == null ||
                        conversationView == null || conversationAccess == null
                    ) return false
                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                    closeAuthorizationPopup()
                    val popup = WebView(this@OverlayBallService).apply {
                        settings.apply {
                            javaScriptEnabled = false
                            domStorageEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            javaScriptCanOpenWindowsAutomatically = false
                            setSupportMultipleWindows(false)
                            safeBrowsingEnabled = true
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onCloseWindow(window: WebView?) {
                                if (window === authorizationPopup) closeAuthorizationPopup()
                            }
                        }
                        webViewClient = AuthorizationPopupClient()
                    }
                    authorizationPopup = popup
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window === authorizationPopup) closeAuthorizationPopup()
                }

                override fun onShowFileChooser(
                    view: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?,
                ): Boolean {
                    if (callback == null) return false
                    if (view !== conversationWebView) {
                        callback.onReceiveValue(null)
                        return true
                    }
                    cancelFileChooser()
                    val request = UUID.randomUUID().toString()
                    fileChooserRequest = request
                    fileChooserCallback = callback
                    if (!OverlayFileChooserActivity.open(this@OverlayBallService, request, params)) {
                        deliverFileChooserResult(request, emptyList())
                    }
                    return true
                }
            }
        }

        val params = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        WhaleMotion.overlay(params)
        if (runCatching { windowManager.addView(frame, params) }.isFailure) {
            conversationWebView?.destroy()
            conversationWebView = null
            conversationError = null
            return
        }
        conversationView = frame
        conversationParams = params
        conversationAccess = access
        attachResizeHandle()
        if (access == null || origin == null || cookie == null) return
        val web = conversationWebView ?: return
        val entry = runCatching {
            HarnessPageUrl.withVersions(
                origin.initialUrl, BuildConfig.VERSION_NAME,
                RuntimeStore(this).installedManifest()?.version,
            )
        }.getOrNull() ?: run {
            conversationError?.visibility = View.VISIBLE
            return
        }
        web.settings.cacheMode = when (HarnessPageCache.modeFor(entry)) {
            HarnessCacheMode.NORMAL -> WebSettings.LOAD_DEFAULT
            HarnessCacheMode.BYPASS -> WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setCookie(HarnessSessionCookie.origin(origin.port), HarnessSessionCookie.expiredBrowserSession())
        CookieManager.getInstance().setCookie(HarnessSessionCookie.origin(origin.port), cookie) { accepted ->
            if (conversationWebView !== web) return@setCookie
            // 悬浮球窗口可能早于整页 Activity 创建；Cookie 还没写好就加载入口页一定会失败。
            if (!accepted || conversationAccess !== access) {
                conversationError?.visibility = View.VISIBLE
                return@setCookie
            }
            CookieManager.getInstance().flush()
            web.loadUrl(entry)
        }
    }

    // ── 小窗缩放 ────────────────────────────────────────────────────────────

    /**
     * 挂上右下角的缩放手柄。
     *
     * 为什么手柄是**独立窗口**而不是小窗内部的子视图：小窗的根是 `showConversation` 里
     * 现搭的 `LinearLayout`，往里面塞一个悬浮在内容之上的手柄需要把根换成 `FrameLayout`
     * 并重排 header/body 两层（还要动 `res/layout`，那不在本轮范围内）。独立窗口只依赖
     * 已经存在的 `WindowManager` 与 `conversationParams`，和二级球用的是同一套机制。
     *
     * 代价说清楚：手柄窗口会盖住小窗右下角约 44dp 的一小块内容（它就落在那里，否则用户
     * 找不到它），以及拖动时多一次 `updateViewLayout`。两者都不影响内容本身。
     */
    private fun attachResizeHandle() {
        detachResizeHandle()
        val params = conversationParams ?: return
        val size = dp(OverlayConversationSizePolicy.HANDLE_TOUCH_SIZE_DP)
        val handle = FrameLayout(this).apply {
            contentDescription = overlayString(R.string.overlay_conversation_resize_description)
            isClickable = true
            addView(TextView(this@OverlayBallService).apply {
                text = RESIZE_GLYPH
                setTextColor(overlayColor(R.color.overlay_panel_foreground))
                textSize = 14f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(overlayColor(R.color.overlay_resize_background))
                }
                val visual = dp(OverlayConversationSizePolicy.HANDLE_VISUAL_SIZE_DP)
                layoutParams = FrameLayout.LayoutParams(visual, visual, Gravity.CENTER)
                isClickable = false
                isFocusable = false
                contentDescription = (parent as? View)?.contentDescription
            }, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            setOnTouchListener { _, event -> handleResizeTouch(event, size) }
        }
        val windowParams = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        val (handleX, handleY) = resizeHandlePosition(params, size)
        windowParams.x = handleX
        windowParams.y = handleY
        WhaleMotion.overlay(windowParams,critical=true)
        if (runCatching { windowManager.addView(handle, windowParams) }.isFailure) {
            // 手柄挂不上不算失败：小窗本身照常用，只是这次不能缩放。
            return
        }
        conversationResizeHandle = handle
    }

    private fun detachResizeHandle() {
        conversationResizeHandle?.let { runCatching { windowManager.removeView(it) } }
        conversationResizeHandle = null
    }

    /**
     * 手柄在小窗**外面**的那点内缩怎么算：手柄的左上角 = 面板右下角 - 手柄边长 - 内缩。
     *
     * 全部用绝对屏幕坐标，因为手柄是独立窗口，不共享小窗的坐标系。
     */
    private fun resizeHandlePosition(
        params: WindowManager.LayoutParams,
        handleSize: Int,
    ): Pair<Int, Int> {
        val inset = dp(OverlayConversationSizePolicy.HANDLE_INSET_DP)
        val (localX, localY) = OverlayConversationSizePolicy.handlePosition(
            panelWidth = params.width,
            panelHeight = params.height,
            handleSize = handleSize,
            inset = inset,
        )
        return params.x + localX to params.y + localY
    }

    private fun updateResizeHandlePosition() {
        val handle = conversationResizeHandle ?: return
        val params = conversationParams ?: return
        val size = dp(OverlayConversationSizePolicy.HANDLE_TOUCH_SIZE_DP)
        val windowParams = handle.layoutParams as? WindowManager.LayoutParams ?: return
        val (x, y) = resizeHandlePosition(params, size)
        windowParams.x = x
        windowParams.y = y
        runCatching { windowManager.updateViewLayout(handle, windowParams) }
    }

    /**
     * 手柄拖动：按下时记基准尺寸，移动时按位移算新尺寸并夹取。
     *
     * 以**按下时的尺寸 + 位移**为基准（而不是逐帧累加当前尺寸）：后者会把夹取结果当成
     * 用户意图，手指拖回原处时窗口回不到原大小。
     *
     * 用 `event.rawX/rawY` 而不是局部坐标：手柄窗口本身会随着缩放一起移动，
     * 局部坐标在拖动过程中同时被「手指位移」和「窗口位移」改变，算出来的位移会翻倍。
     */
    private fun handleResizeTouch(event: MotionEvent, handleSize: Int): Boolean {
        val params = conversationParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resizeStartWidth = params.width
                resizeStartHeight = params.height
                resizeTouchStartX = event.rawX
                resizeTouchStartY = event.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val screen = resources.displayMetrics
                val minWidth = dp(OverlayConversationSizePolicy.MIN_WIDTH_DP)
                val minHeight = dp(OverlayConversationSizePolicy.MIN_HEIGHT_DP)
                val availableWidth = (screen.widthPixels - dp(CONVERSATION_MARGIN_H_DP)).coerceAtLeast(1)
                val availableHeight = (screen.heightPixels - dp(CONVERSATION_MARGIN_V_DP)).coerceAtLeast(1)
                val (width, height) = OverlayConversationSizePolicy.resized(
                    startWidth = resizeStartWidth,
                    startHeight = resizeStartHeight,
                    deltaX = (event.rawX - resizeTouchStartX).toInt(),
                    deltaY = (event.rawY - resizeTouchStartY).toInt(),
                    availableWidth = availableWidth,
                    availableHeight = availableHeight,
                    minWidth = minWidth,
                    minHeight = minHeight,
                )
                applyConversationSize(width, height)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 只在手指抬起时落盘：拖动过程中每一帧都写一次偏好没有意义，
                // 而且中途被杀会留下一个用户从没确认过的尺寸。
                persistConversationSize()
                return true
            }
        }
        return false
    }

    /**
     * 应用新的小窗尺寸，并把内容重新量一遍。
     *
     * 内容不会溢出/裁切，靠的是三层：
     *  1. `updateViewLayout` 带上新宽高会让 WindowManager 重新 measure/layout 整个
     *     overlay 视图树（header 是固定 52dp + weight，body 是 weight=1 的 FrameLayout），
     *     因此 WebView 自身会拿到新的尺寸；
     *  2. 这里再显式 `requestLayout()` 一次：拖动到系统帧边界时窗口尺寸可能没变
     *     （被夹取到同一个值），此时 WebView 仍需要一次重排来刷新它的 viewport；
     *  3. 窗口参数里的 `SOFT_INPUT_ADJUST_RESIZE` 保持不变，因此键盘弹出/收起时
     *     内容区高度照旧由系统重新计算，不依赖这一次缩放。
     */
    private fun applyConversationSize(width: Int, height: Int) {
        val params = conversationParams ?: return
        params.width = width
        params.height = height
        val screen = resources.displayMetrics
        // 变大之后右下角可能越界：位置必须一起夹，否则窗口会有一半在屏幕外。
        params.x = params.x.coerceIn(0, (screen.widthPixels - width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (screen.heightPixels - height).coerceAtLeast(0))
        conversationView?.let { view ->
            runCatching { windowManager.updateViewLayout(view, params) }
            view.requestLayout()
            view.invalidate()
        }
        conversationWebView?.let { web ->
            web.requestLayout()
            web.invalidate()
        }
        updateResizeHandlePosition()
    }

    private fun persistConversationSize() {
        val params = conversationParams ?: return
        val screen = resources.displayMetrics
        writeStoredSize(params.width, params.height, screen.widthPixels, screen.heightPixels)
    }

    private fun conversationAction(label: Int, action: () -> Unit): TextView = TextView(this).apply {
        tag = label
        text = overlayString(label)
        contentDescription = text
        setTextColor(overlayColor(R.color.overlay_panel_foreground))
        gravity = Gravity.CENTER
        textSize = 14f
        minWidth = dp(48)
        minHeight = dp(48)
        isFocusable = true
        background = overlayPalette().getDrawable(R.drawable.bg_overlay_action)
        setPadding(dp(8), 0, dp(8), 0)
        setOnClickListener { action() }
    }

    /**
     * 悬浮球与二级菜单取颜色、取 drawable 用的资源上下文。
     *
     * 直接复用 [AppThemePreference.palette]（不再在这里手抄一遍覆写 uiMode 的逻辑）：
     * 只有按**已保存的应用主题**覆写过 `uiMode`，`R.color.*` 才会解析成用户选的那一套；
     * 否则「应用选了浅色、系统停在深色」时悬浮球菜单会拿到系统主题的颜色，看起来就是没跟主题走。
     */
    private fun overlayPalette(): Context = AppThemePreference.palette(AppLanguage.localizedContext(this))

    private fun overlayString(id: Int): String = AppLanguage.localizedContext(this).getString(id)

    /** 在原视图上刷新，不销毁 WebView、认证会话或尚未提交的对话输入。 */
    private fun refreshVisibleAppearance() {
        ballView?.apply {
            contentDescription = overlayString(R.string.overlay_ball_content_description)
        }
        (conversationView?.background as? GradientDrawable)?.setColor(overlayColor(R.color.overlay_panel_background))
        fun refresh(view: View) {
            if (view is TextView) {
                (view.tag as? Int)?.let { view.text = overlayString(it) }
                setTextAppearance(view)
                if (view.background != null && view !== conversationError) {
                    view.background = overlayPalette().getDrawable(R.drawable.bg_overlay_action)
                }
            }
            if (view is android.view.ViewGroup && view !is WebView) {
                for (index in 0 until view.childCount) refresh(view.getChildAt(index))
            }
        }
        conversationView?.let(::refresh)
        conversationError?.setBackgroundColor(overlayColor(R.color.overlay_panel_background))
        conversationResizeHandle?.let { handle ->
            handle.contentDescription = overlayString(R.string.overlay_conversation_resize_description)
            if (handle is android.view.ViewGroup) {
                for (index in 0 until handle.childCount) {
                    val child = handle.getChildAt(index)
                    if (child is TextView) setTextAppearance(child)
                    (child.background as? GradientDrawable)?.setColor(overlayColor(R.color.overlay_resize_background))
                }
            }
        }
        val curStyle = getSharedPreferences("whale-interface", 0).getString("style", "cute")
        val wantPixel = curStyle == "pixel"
        val curView = ballView
        if (curView != null && ballAttached && petDrawable?.isPixelTheme != wantPixel) {
            val sizePx = maxOf(curView.width, curView.height, dp(64))
            loadCompanionAvatar(curView, sizePx)
        } else {
            petDrawable?.resumeLiveTick()
        }
        actionMenu?.let { showPetMenu(it.page) }
        refreshControlPose()
        runCatching {
            ensureNotificationChannel()
            if (isRunning) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun setTextAppearance(view: TextView) {
        view.setTextColor(overlayColor(R.color.overlay_panel_foreground))
        if (view.isClickable) view.contentDescription = view.text
    }

    /** 取一个随应用主题变化的颜色令牌（`res/values{,-night}/colors.xml`）。 */
    private fun overlayColor(resId: Int): Int = AppThemePreference.color(this, resId)

    /**
     * 小窗的初始尺寸。
     *
     * 优先用用户上次调好并留下的大小（同屏幕宽高时），否则用默认值；两种情况都会按
     * 「最小尺寸 / 屏幕可用区域的 90%」夹取一次，因此历史值损坏、或来自另一块屏幕的
     * 离谱数值都不会被直接套用（[OverlayConversationSizePolicy.storedState] 只负责判断
     * 「还算不算数」，合法范围一律走 clamp）。
     */
    private fun conversationSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val minWidth = dp(OverlayConversationSizePolicy.MIN_WIDTH_DP)
        val minHeight = dp(OverlayConversationSizePolicy.MIN_HEIGHT_DP)
        val availableWidth = (screenWidth - dp(CONVERSATION_MARGIN_H_DP)).coerceAtLeast(1)
        val availableHeight = (screenHeight - dp(CONVERSATION_MARGIN_V_DP)).coerceAtLeast(1)
        val storedState = OverlayConversationSizePolicy.storedState(
            storedWidth = storedInt(KEY_CONVERSATION_WIDTH),
            storedHeight = storedInt(KEY_CONVERSATION_HEIGHT),
            storedScreenWidth = storedInt(KEY_CONVERSATION_SCREEN_W),
            storedScreenHeight = storedInt(KEY_CONVERSATION_SCREEN_H),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        val requestedWidth = if (storedState == OverlayConversationSizePolicy.Stored.USABLE) {
            storedInt(KEY_CONVERSATION_WIDTH) ?: 0
        } else {
            dp(OverlayConversationSizePolicy.DEFAULT_WIDTH_DP)
        }
        val requestedHeight = if (storedState == OverlayConversationSizePolicy.Stored.USABLE) {
            storedInt(KEY_CONVERSATION_HEIGHT) ?: 0
        } else {
            dp(OverlayConversationSizePolicy.DEFAULT_HEIGHT_DP)
        }
        val width = OverlayConversationSizePolicy.clampWidth(requestedWidth, availableWidth, minWidth)
        val height = OverlayConversationSizePolicy.clampHeight(requestedHeight, availableHeight, minHeight)
        // 记下「这套尺寸是在哪块屏幕上定的」：旋转/分屏之后这份记录就对不上了，
        // 下次开窗会退回默认尺寸而不是把一张横向的宽窗硬塞进竖向屏幕。
        writeStoredSize(width, height, screenWidth, screenHeight)
        return width to height
    }

    /**
     * 尺寸存盘。
     *
     * 与球的位置共用 `dsh-overlay-ball` 偏好文件（同一份纯视图状态，不需要参与备份/清理），
     * 但**不复用 `OverlayBallPreferences`**：那个类的 `Storage` 抽象只暴露 int 的键值读写，
     * 尺寸需要的是「一组四个整数必须同时成立或同时作废」的语义，塞进去只会让位置那条
     * 已经稳定的路径跟着变复杂。这里用同一份 SharedPreferences 的独立键，互不影响。
     */
    private fun writeStoredSize(width: Int, height: Int, screenWidth: Int, screenHeight: Int) {
        runCatching {
            overlayPreferences().edit()
                .putInt(KEY_CONVERSATION_WIDTH, width)
                .putInt(KEY_CONVERSATION_HEIGHT, height)
                .putInt(KEY_CONVERSATION_SCREEN_W, screenWidth)
                .putInt(KEY_CONVERSATION_SCREEN_H, screenHeight)
                .apply()
        }
    }

    private fun storedInt(key: String): Int? = runCatching {
        val preferences = overlayPreferences()
        if (preferences.contains(key)) preferences.getInt(key, 0) else null
    }.getOrNull()

    private fun overlayPreferences() = applicationContext
        .getSharedPreferences(OVERLAY_PREFERENCES_FILE, Context.MODE_PRIVATE)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun cancelFileChooser() {
        fileChooserRequest = null
        val callback = fileChooserCallback ?: return
        fileChooserCallback = null
        runCatching { callback.onReceiveValue(null) }
    }

    private fun deliverFileChooserResult(request: String, uris: List<Uri>) {
        if (request != fileChooserRequest) return
        val callback = fileChooserCallback ?: return
        fileChooserRequest = null
        fileChooserCallback = null
        // The picker result is external input; WebView must never receive file:// or another scheme.
        val accepted = uris.filter {
            it.scheme == ContentResolver.SCHEME_CONTENT &&
                (it.authority?.length?.let { length -> length in 1..255 } == true) &&
                it.toString().length <= 4096
        }.take(16)
        runCatching { callback.onReceiveValue(accepted.takeIf { it.isNotEmpty() }?.toTypedArray()) }
    }

    private fun detachConversation() {
        conversationRequest++
        conversationOpening = false
        cancelFileChooser()
        closeAuthorizationPopup()
        detachResizeHandle()
        val access = conversationAccess
        conversationAccess = null
        conversationView?.let { runCatching { windowManager.removeView(it) } }
        conversationView = null
        conversationParams = null
        conversationError = null
        conversationWebView?.let { web ->
            conversationWebView = null
            runCatching {
                web.stopLoading()
                web.webChromeClient = null
                web.webViewClient = WebViewClient()
                web.destroy()
            }
        }
        // The full-page Activity owns its cookie; a standalone small window clears only its own.
        if (!AppAuthenticationState.isHarnessAuthenticated() && access != null) {
            HarnessOrigin.parse(access.url)?.let { origin ->
                val cookies = CookieManager.getInstance()
                cookies.setCookie(HarnessSessionCookie.origin(origin.port), HarnessSessionCookie.expired()) {
                    cookies.flush()
                }
            }
        }
    }

    /** Open only the exact DeepSeek account authorization URL in the system browser. */
    private fun openDeepSeekAuthorization(uri: Uri): Boolean {
        if (!isDeepSeekAuthorizationUrl(uri.toString()) || conversationWebView == null ||
            conversationView == null || conversationAccess == null
        ) return false
        return try {
            startActivity(
                Intent(Intent.ACTION_VIEW, uri)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            // The browser owns the OAuth page now; keeping a detached WebView would only retain
            // renderer state and cookies until the next popup or service teardown.
            closeAuthorizationPopup()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun closeAuthorizationPopup() {
        val popup = authorizationPopup ?: return
        authorizationPopup = null
        runCatching {
            popup.stopLoading()
            popup.webChromeClient = null
            popup.webViewClient = WebViewClient()
            popup.destroy()
        }
    }

    /** Never loads a network resource or carries the local Harness credentials. */
    private inner class AuthorizationPopupClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val uri = request?.url ?: return true
            if (uri.toString() == "about:blank") return false
            if (isDeepSeekAuthorizationNavigation(uri.toString(), request.method, request.isForMainFrame)) {
                openDeepSeekAuthorization(uri)
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
            if (request?.url?.toString() == "about:blank") null else blockedResponse()

        override fun onReceivedHttpAuthRequest(
            view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?,
        ) {
            handler?.cancel()
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (view === authorizationPopup) closeAuthorizationPopup()
            return true
        }
    }

    private fun togglePetMenu() {
        if (actionMenu == null) showPetMenu() else dismissPetMenu()
    }

    private fun showPetMenu(page: PetActionMenu.Page = PetActionMenu.Page.HOME) {
        dismissPetMenu()
        if (ballView == null) return
        if (bubbleChat.visible) bubbleChat.hide()
        val menu = PetActionMenu(overlayPalette(), page, { DeepSeekAccessibilityService.current() != null },
            ::runPetAction, ::layoutPetMenu, ::dismissPetMenu, bubbleChat::openTool)
        val params = WindowManager.LayoutParams(0, 0, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT }
        positionPetMenu(menu, params)
        menu.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> updateControlBounds() }
        WhaleMotion.overlay(params)
        if (runCatching { windowManager.addView(menu, params) }.isSuccess) actionMenu = menu
    }

    private fun runPetAction(action: PetActionMenu.Action) {
        dismissPetMenu()
        when (action) {
            PetActionMenu.Action.PAUSE -> DeviceControlState.pause()
            PetActionMenu.Action.RESUME -> DeviceControlState.resume()
            PetActionMenu.Action.STOP -> DeviceControlState.stop()
            PetActionMenu.Action.CHAT -> { clearIdleCompanionBadge(); bubbleChat.show() }
            PetActionMenu.Action.ASSIGN -> bubbleChat.composeTask()
            PetActionMenu.Action.INBOX -> bubbleChat.openTaskInbox()
            PetActionMenu.Action.WRITE -> bubbleChat.openCapture()
            PetActionMenu.Action.CLIPBOARD -> openPetCapture(Intent(this, WhaleDirectCaptureActivity::class.java)
                .setAction(WhaleDirectCaptureActivity.CLIPBOARD))
            PetActionMenu.Action.SCREEN -> openPetCapture(Intent(this, WhaleScreenConsentActivity::class.java))
            PetActionMenu.Action.FILES -> openPetCapture(Intent(this, WhaleMemoryShareActivity::class.java)
                .setAction(WhaleMemoryShareActivity.PICK))
            PetActionMenu.Action.HARNESS -> toggleConversation()
            PetActionMenu.Action.DISPLAY -> openVirtualScreen()
            PetActionMenu.Action.APP -> returnToApp()
            PetActionMenu.Action.HIDE -> hideBall()
            PetActionMenu.Action.DISABLE -> disableAccessibilityService()
        }
    }

    private fun openPetCapture(intent: Intent) {
        runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)) }
            .onFailure { toastCurrentThread(overlayString(R.string.pet_menu_launch_error)) }
    }

    /**
     * 「打开副屏」：把目标应用副屏以系统级悬浮窗的形式显示出来。
     *
     * 窗口本身、触摸直传与帧率档位都在 [VirtualScreenService.showOverlay] 里
     * （见 `docs/目标应用副屏.md`），这里只负责一件事：副屏没在跑时说清楚该从哪里打开，
     * 而不是让按钮看起来坏了。
     */
    private fun openVirtualScreen() {
        val screen = VirtualScreenService.current
        val shown = runCatching { screen?.showOverlay() }
        if (screen == null || shown.isFailure) {
            toastCurrentThread(overlayString(R.string.overlay_ball_secondary_virtual_screen_unavailable_toast))
        }
    }

    /**
     * 「关闭无障碍服务」。
     *
     * `disableSelf()` 只在**本应用进程当前正持有该服务**时有效（它是 `AccessibilityService`
     * 的实例方法），因此判断服务是否连着的唯一入口就是 `current()`：
     *  - 连着 → 关闭。系统会在服务断开后回调 `onDestroy`，`current()` 随之变 null。
     *  - 没连着 → 明确提示一次，不做任何动作。这里**不能**静默：用户点了一个按钮却什么都没发生，
     *    会以为是按钮坏了，而真实原因（服务早就关掉了）恰恰是他最需要知道的那一条。
     *
     * 厂商 ROM 上 `disableSelf()` 的实际行为需要在真机上确认（见 `docs/悬浮球与内容分享.md`）：
     * 有的 ROM 会把它当成「用户主动关闭」并记住，有的会立刻被系统重新拉起。
     * 外壳设置页的状态来自 5 秒轮询，因此关闭之后界面可能短暂仍显示「已开启」——
     * 这是**已知且不掩盖**的时延，不在这里假装同步。
     */
    private fun disableAccessibilityService() {
        val service = DeepSeekAccessibilityService.current()
        when (OverlayBallSecondaryPolicy.accessibilityState(serviceConnected = service != null)) {
            OverlayBallSecondaryPolicy.AccessibilityAction.DISABLE_SELF -> {
                runCatching { service?.disableSelf() }
                toastCurrentThread(overlayString(R.string.overlay_ball_secondary_accessibility_closed_toast))
            }
            OverlayBallSecondaryPolicy.AccessibilityAction.ALREADY_OFF ->
                toastCurrentThread(overlayString(R.string.overlay_ball_secondary_accessibility_disabled_toast))
        }
    }

    private fun toastCurrentThread(message: String) {
        // 点按来自窗口回调，本来就在主线程；仍然走一次 Handler 是为了让本方法在任何
        // 调用点都成立（例如将来从桥的回调里复用），而不是靠「现在只在主线程调」的隐含前提。
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        } else {
            Handler(Looper.getMainLooper()).post {
                runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun positionPetMenu(menu: PetActionMenu, params: WindowManager.LayoutParams) {
        val metrics = resources.displayMetrics
        val gap = dp(8)
        params.width = minOf(dp(264), (metrics.widthPixels - 2 * gap).coerceAtLeast(1))
        val top = overlayReserveTop().coerceAtMost((metrics.heightPixels - 1).coerceAtLeast(0))
        val bottom = (metrics.heightPixels - overlayReserveBottom()).coerceAtLeast(top + 1)
        val band = OverlayBallSecondaryPolicy.menuBand(layoutParams.x, layoutParams.y,
            layoutParams.width, layoutParams.height, params.width, metrics.widthPixels, top, bottom, gap)
        menu.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(band.maxHeight, View.MeasureSpec.AT_MOST))
        params.height = menu.measuredHeight.coerceIn(1, band.maxHeight)
        params.x = band.x
        params.y = band.yFor(params.height)
    }

    private fun layoutPetMenu() {
        val menu = actionMenu ?: return
        val params = menu.layoutParams as? WindowManager.LayoutParams ?: return
        val x = params.x; val y = params.y; val w = params.width; val h = params.height
        positionPetMenu(menu, params)
        if (x != params.x || y != params.y || w != params.width || h != params.height)
            runCatching { windowManager.updateViewLayout(menu, params) }
            menu.postOnAnimation { updateControlBounds() }
    }

    private fun dismissPetMenu() {
        val menu = actionMenu ?: return
        actionMenu = null
        runCatching { windowManager.removeView(menu) }
        io.deepseekharness.mobile.companion.PetControlProtection.update("menu",null)
    }

    private fun overlayReserveTop(): Int = dp(SYSTEM_BAR_RESERVE_DP)

    private fun overlayReserveBottom(): Int = dp(SYSTEM_BAR_RESERVE_DP)

    /**
     * 「回到应用」：把应用带回前台。
     *
     * 之所以要分两种情况，是因为对话界面存活时必须先把已有对话页带回前台，避免
     * 重建页面并连同一次性会话凭据一起销毁
     * （[KeepAliveEntryActivity] 的 KDoc 记录了同一失败模式）。也没有启动标志能绕开：
     * 旧的清栈模式实例只能是任务栈根，无法在不清理栈上活动的前提下被带到
     * `HarnessActivity` 之上。因此对话存活时退回到与短按相同的转发入口 ——
     * [KeepAliveEntryActivity] 正是为绕开这一点而存在的 —— 把应用带回前台，
     * 销毁只由用户在对话界面里主动发起。
     *
     * 对话不在时，直接启动管理界面。
     */
    private fun returnToApp() {
        if (!OverlayBallPolicy.canOpenManagementDirectly(
                harnessActivityAlive = AppAuthenticationState.isHarnessAuthenticated(),
            )
        ) {
            openHarness()
            return
        }
        val intent = Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        runCatching { startActivity(intent) }
    }

    /** 「隐藏悬浮球」：直接关闭设置开关并停止服务，不引入额外的「临时隐藏」状态。 */
    private fun hideBall() {
        if(DeviceControlState.current.phase!="idle") DeviceControlState.stop()
        // 直接构造 store，不依赖 RuntimeHost 是否还持有 controller：
        // controller 与悬浮球服务相互独立，「只开球不开后台保持」的用户划掉最近任务后
        // controller 会被释放，而此时长按菜单隐藏球是最常见的操作之一。
        // 构造 store 无副作用，也不读取任何凭据。
        runCatching { RuntimeStore(applicationContext).setOverlayBallEnabled(false) }
        stopSelf()
    }

    // ── 前台通知 ────────────────────────────────────────────────────────────

    private fun startForegroundCompat(): Boolean {
        // POST_NOTIFICATIONS 未授予时**不**阻止进入前台：Android 13+ 缺这个权限只会让
        // 常驻通知不可见，前台服务身份与悬浮球本身都照常工作。先前在这里直接返回 false
        // 会让「startForegroundService 之后一次 startForeground 都没调」的服务被系统
        // 以 ForegroundServiceDidNotStartInTimeException 终结整个进程（真机闪退根因）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            diagnostics.record(DiagnosticLevel.INFO, DiagnosticEvent.KEEP_ALIVE,
                mapOf("reason" to "overlay_notification_permission_missing", "active" to "true"))
        }
        return ForegroundServices.start(
            service = this,
            notificationId = NOTIFICATION_ID,
            notification = buildNotification(),
            logTag = "dsh-runtime",
            label = "overlay ball",
        ).also { started ->
            if (!started) {
                diagnostics.record(
                    DiagnosticLevel.WARN,
                    DiagnosticEvent.KEEP_ALIVE,
                    mapOf("reason" to "overlay_foreground_failed", "active" to "false"),
                )
            }
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /** 通知只使用固定资源文案，在锁屏与通知栏都不会泄露用户数据。 */
    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_overlay_ball)
            .setContentTitle(overlayString(R.string.overlay_ball_notification_title))
            .setContentText(overlayString(R.string.overlay_ball_notification_text))
            .setContentIntent(openApp)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            overlayString(R.string.overlay_ball_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = overlayString(R.string.overlay_ball_channel_description)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        @Volatile private var activeService: OverlayBallService? = null
        /**
         * The WebView supplies only a user-selected session identity.  Do not add a message,
         * title, anchor, or transcript parameter to this bridge: that would defeat the handoff
         * privacy boundary.
         */
        internal fun resumeCompanionSession(sessionId: String): Boolean {
            if (!sessionId.startsWith("session-") || !io.deepseekharness.mobile.companion.BubbleSessionRegistry.valid(sessionId)) return false
            val service = activeService ?: return false
            val accepted = java.util.concurrent.atomic.AtomicReference(false)
            val completed = java.util.concurrent.CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                accepted.set(activeService === service && service.resumeCompanionSession(sessionId))
                completed.countDown()
            }
            return try {
                completed.await(2, java.util.concurrent.TimeUnit.SECONDS) && accepted.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        /** Reminder bubble opens chat only after a user tap; it never inserts or sends a message. */
        internal fun companionRecurringConversationHint(text: String) {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    val message = io.deepseekharness.mobile.companion.CompanionHintContent.recurring(text, CompanionStore(service).recurringBubbleDetails)
                    service.showCompanionHint(message, reminder = true) {
                        if (service.conversationView == null && !service.conversationOpening) service.bubbleChat.show(message)
                    }
                }
            }
        }
        internal fun companionPendingMemoryHint() {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    service.showCompanionHint("有一条记忆待确认，点击查看。") {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra("open_pending_memories", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }
        internal fun companionMemorySuggestionHint() {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    if (!CompanionStore(service).notificationMemorySuggestions) return@let
                    service.showCompanionHint("发现一条小记忆～", notificationStyle = true) {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra("open_memory_suggestions", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }
        /** Opens only the local notification list on an explicit bubble tap. */
        internal fun wakeForContextChange(context: Context) {
            val service = activeService ?: return
            if (service.noBackupFilesDir != context.applicationContext.noBackupFilesDir) return
            service.hintHandler.post { if (activeService === service) service.scheduleContext(4_000) }
        }

        internal fun checkInitiativeAfterOptIn() {
            Handler(Looper.getMainLooper()).postDelayed({
                activeService?.let { service -> service.nextTopicScanAt = 0; service.checkProactiveMemoryChat() }
            }, 1200)
        }

        internal fun applyCompanionSizePreference(): Boolean {
            val service = activeService ?: return false
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return service.applyCompanionSize()
            }
            Handler(Looper.getMainLooper()).post { service.applyCompanionSize() }
            return true
        }

        /** Apply the app-level reduced-motion setting immediately when the floating companion exists. */
        internal fun applyCompanionMotionPreference(): Boolean = activeService?.applyCompanionMotionPreference() == true

        internal fun companionNotificationHint() {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    service.showCompanionHint("叮咚～新消息到啦", notificationStyle = true) {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra("open_notification_list", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }
        internal fun companionCandidateHint() {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    service.showCompanionHint("有件事需要留意～", notificationStyle = true) {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra("open_notification_candidates", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }
        internal fun companionTaskHint() {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    if (!CompanionStore(service).notificationBubbles) return@let
                    service.showCompanionHint("有新事项待核对，点击查看。", notificationStyle = true) {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra("open_task_list", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }
        /**
         * 软件在后台、仅桌宠在前台时，由桌宠直接推送可交互提问弹窗（支持一键点选选项或输入自定义回答）。
         */
        internal fun pushQuestionToPet(
            title: String,
            question: String,
            options: List<String> = emptyList(),
            workerId: String? = null,
            sessionId: String? = null,
        ) {
            Handler(Looper.getMainLooper()).post {
                activeService?.showAskPrompt(title, question, options, workerId, sessionId)
            }
        }

        internal fun companionHint(message: String) {
            Handler(Looper.getMainLooper()).post {
                activeService?.let { service ->
                    service.showCompanionHint("$message 点击查看提醒。", reminder = true) {
                        runCatching { service.startActivity(Intent(service, io.deepseekharness.mobile.companion.CompanionActivity::class.java)
                            .putExtra(io.deepseekharness.mobile.companion.CompanionHintContent.OPEN_ONCE_REMINDERS, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            .onFailure { Toast.makeText(service, "无法打开提醒，请在助手设置中查看。", Toast.LENGTH_LONG).show() }
                    }
                }
            }
        }

        internal fun refreshAppearance() {
            Handler(Looper.getMainLooper()).post { activeService?.refreshVisibleAppearance() }
        }
        /** Reuse the real pet during an authorized operation without changing its persistent switch. */
        internal fun refreshDeviceControl(context: Context) {
            Handler(Looper.getMainLooper()).post {
                val service=activeService
                if(service!=null) service.refreshControlPose()
                else if(DeviceControlState.current.phase!="idle" && Settings.canDrawOverlays(context)) start(context)
            }
        }

        /** Hide the system overlay while one of this app's own full-screen Activities is visible. */
        internal fun updateForHostAppForeground(foreground: Boolean) {
            val service = activeService ?: return
            Handler(Looper.getMainLooper()).post {
                if (activeService === service) service.setHostAppForeground(foreground)
            }
        }

        /** A full-page logout invalidates the shared one-time session immediately. */
        fun closeConversation() {
            activeService?.detachConversation()
        }

        /** 非导出的 SAF 跳板 Activity 回传结果；过期的 picker 结果一律忽略。 */
        internal fun deliverFileChooserResult(request: String, uris: List<Uri>) {
            activeService?.deliverFileChooserResult(request, uris)
        }

        private const val CHANNEL_ID = "harness_overlay_ball"
        private const val NOTIFICATION_ID = 0x44534802
        private const val DEFAULT_MARGIN_DP = 12
        private const val MENU_TEXT_SIZE_SP = 15f

        /**
         * 二级球外观。
         *
         * 图标用 Unicode 字符而不是新 drawable：本仓的 `res/drawable` 不在本轮可改范围，
         * 而这三个动作的语义（回首页 / 关闭 / 禁用）在 Unicode 里都有无歧义的现成字符。
         * 每个按钮同时带 `contentDescription`，因此即便字体缺字（只有豆腐块）也不会失去含义。
         */

        /**
         * overlay 窗口要避开的顶部 / 底部安全区高度（dp）。
         *
         * 24dp 覆盖绝大多数状态栏与手势条；取固定值而不是真实 inset，是因为 Service 侧
         * 拿不到可靠的 Activity 窗口（见调用点的说明）。宁可多让一点。
         */
        private const val SYSTEM_BAR_RESERVE_DP = 24

        /**
         * 小窗的可缩放范围与留白。
         *
         * 上下留出 72dp / 左右留出 24dp 是改动前 `conversationSize` 里的既有边距，
         * 保持不变：它同时保证了「小窗不会铺满屏幕」与「窗口边缘不贴手势区」。
         */
        private const val CONVERSATION_MARGIN_H_DP = 24
        private const val CONVERSATION_MARGIN_V_DP = 72

        /** 缩放手柄的图标：右下角的双斜线是缩放手柄的通用符号。 */
        private const val RESIZE_GLYPH = "\u25E2" // ◢

        /** 小窗尺寸存盘用的键；与球的位置共用 `dsh-overlay-ball` 偏好文件。 */
        private const val OVERLAY_PREFERENCES_FILE = "dsh-overlay-ball"
        private const val KEY_CONVERSATION_WIDTH = "conversation_width"
        private const val KEY_CONVERSATION_HEIGHT = "conversation_height"
        private const val KEY_CONVERSATION_SCREEN_W = "conversation_screen_w"
        private const val KEY_CONVERSATION_SCREEN_H = "conversation_screen_h"

        /** 服务当前是否在运行；仅用于界面显示状态，不参与任何决策。 */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * 最近一次启动失败的原因令牌（null 表示没有失败或上次启动已成功）。
         *
         * 仅取下方受控常量，界面据此给出针对性指引；服务不直接弹任何 UI。
         * 与 [isRunning] 一样只表示状态，不参与服务自身决策。
         */
        @Volatile
        var lastStartFailure: String? = null
            private set

        /** 前台身份被系统拒绝（厂商后台策略 / 后台启动限制 / specialUse 不被受理）。 */
        const val FAILURE_FOREGROUND_DECLINED = "foreground_declined"

        /** 悬浮窗权限在启动时已被撤销。 */
        const val FAILURE_OVERLAY_DENIED = "overlay_denied"

        /** 悬浮球布局充气失败（厂商主题劫持等）。 */
        const val FAILURE_INFLATE_FAILED = "inflate_failed"

        /** 球窗口挂载失败（权限竞态 / BadTokenException / 厂商禁止后台弹出界面）。 */
        const val FAILURE_ATTACH_FAILED = "attach_failed"

        /** 系统连 startForegroundService 都拒绝（后台启动限制）；与进入前台后失败区分开。 */
        const val FAILURE_START_DISALLOWED = "start_disallowed"

        /**
         * 启动前台服务。
         *
         * 系统可能因后台启动限制或厂商策略拒绝启动；此时静默降级，
         * 球不显示，应用其余部分不受影响。
         */
        fun start(context: Context) {
            isRunning = true
            val intent = Intent(context, OverlayBallService::class.java)
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (error: Throwable) {
                isRunning = false
                lastStartFailure = FAILURE_START_DISALLOWED
                android.util.Log.w(
                    "dsh-runtime",
                    "overlay ball start disallowed: ${error.javaClass.simpleName}",
                )
            }
        }

        /** 显式停止：由 stopService 触发 [onDestroy]。 */
        fun stop(context: Context) {
            isRunning = false
            try {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, OverlayBallService::class.java),
                )
            } catch (_: Throwable) {
                // 服务未运行时 stopService 本身即为无操作。
            }
        }
    }
}
