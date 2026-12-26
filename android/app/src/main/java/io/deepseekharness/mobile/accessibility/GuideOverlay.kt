package io.deepseekharness.mobile.accessibility

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as Window
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Reason
import io.deepseekharness.mobile.accessibility.GuideSession.State
import io.deepseekharness.mobile.companion.WhaleNativeAgentEngine
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * One small window. Focus belongs to the foreground app except while editing a command.
 * Only the bubble or the command panel accepts touches. The separate marker never does.
 * This object is owned by the connected service and all its UI work runs on the main thread.
 */
internal class GuideOverlay(
    host: Context,
    screen: GuideScreen,
    private val mode: Mode,
    private val english: Boolean,
    private val voiceEnabled: Boolean,
    private val onClosed: (GuideOverlay) -> Unit,
    private val type: Int = Window.TYPE_ACCESSIBILITY_OVERLAY,
    private val windowToken: IBinder? = null,
    private val studyOnly: Boolean = false,
    private val quickNavigation: Boolean = false,
    private val arrival: GuideArrival? = null,
    private val study: ((Vocabulary.Card, WhaleNativeAgentEngine.RunControl) -> Vocabulary.Answer?)? = null,
    locate: (FreefallProtocol.Share, WhaleNativeAgentEngine.RunControl) -> FreefallProtocol.Intent.Element? =
        { share, control -> WhaleNativeAgentEngine(host).guidePoint(share, control) },
) {
    private val source = host as? DeepSeekAccessibilityService
    private var editingWindow: Int? = null
    private var handoff: GuideFocus? = null
    private var settled: GuideFocus? = null
    private fun foregroundId() = foreground()?.id
    @Suppress("DEPRECATION")
    private fun foreground(): GuideFocus.Foreground? {
        val windows = source?.windows ?: return null
        return try {
            val visible = windows.filter { Build.VERSION.SDK_INT < 30 || it.displayId == Display.DEFAULT_DISPLAY }
            val top = visible.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
                ?: return null
            GuideFocus.Foreground(top.id, top.isFocused || top.isActive,
                visible.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD })
        } finally { windows.forEach { it.recycle() } }
    }

    private val context = ContextThemeWrapper(host, android.R.style.Theme_Material_Light_NoActionBar)
    private val windows = host.getSystemService(WindowManager::class.java)
    private val keyboard = host.getSystemService(InputMethodManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val studyEngine by lazy { WhaleNativeAgentEngine(host) }
    private val session = GuideSession(mode, screen, Build.VERSION.SDK_INT >= 35, SystemClock::elapsedRealtime,
        { main.post(it) }, worker, locate, ::render,
        VocabularyRound(screen, SystemClock::elapsedRealtime, screen.changes ?: FreefallFrames(SystemClock::uptimeMillis)) { card, control ->
            if (study != null) study.invoke(card, control) else studyEngine.vocabulary(card, control)
        }, quickNavigation = quickNavigation && !studyOnly)
    private val voice = GuideVoice(context) { recognized ->
        if (!closed) edit(recognized ?: "", if (recognized == null)
            say("没听清，可以打字。", "Try typing instead.") else null)
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) stop()
        }
    }
    private val controlChanged: (DeviceControlState.Snapshot) -> Unit = {
        if (it.phase == "paused" || it.phase == "stopped") main.post { stop() }
    }
    private val container = FrameLayout(context)
    private val bounds = context.resources.displayMetrics
    private val blue = 0xff1563e6.toInt()
    private val ink = 0xff122b4d.toInt()
    private val soft = 0xffedf4ff.toInt()
    private val idle = Runnable { stop() }
    private val clearReview = Runnable { session.clear() }
    private val showArrival = Runnable {
        val window = arrival?.take()
        if (!closed && attached && arrival != null && window != null && (source == null || foregroundId() == window.id)) {
            session.pointOnArrival(window, arrival.query.label)
        }
    }
    private var marker: GuideMarker? = null
    private var closed = false
    private var attached = false
    private var bubbleX = bounds.widthPixels - dp(64)
    private var bubbleY = (bounds.heightPixels * .35f).toInt()
    private var revision = 0
    private var pending: Runnable? = null
    private val params = layout(dp(48), dp(48))

    private fun say(zh: String, en: String) = if (english) en else zh
    private fun dp(value: Int) = (value * bounds.density + .5f).toInt()
    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    // x is measured from the physical left edge, including for RTL drag distances.
    @Suppress("RtlHardcoded")
    private val physicalLeft get() = Gravity.LEFT

    private fun layout(w: Int, h: Int) = Window(w, h, type,
        Window.FLAG_SECURE or Window.FLAG_NOT_TOUCH_MODAL or Window.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT).apply {
        token = windowToken
        gravity = Gravity.TOP or physicalLeft
        softInputMode = Window.SOFT_INPUT_ADJUST_RESIZE
        title = "Whale Guide"
    }

    fun start(): Boolean {
        if (closed || attached) return false
        return runCatching {
            ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            DeviceControlState.subscribe(controlChanged)
            bubble()
            if (arrival != null && attached) main.postDelayed({ arrival.cancel() }, GuideArrival.WAIT_MS)
            attached
        }.getOrElse { stop(); false }
    }

    fun stop() {
        if (!closed) session.stop()
    }

    private fun dispose() {
        if (closed) return
        closed = true
        arrival?.cancel()
        revision++
        source?.guideEcho?.clear()
        DeviceControlState.unsubscribe(controlChanged)
        runCatching { context.unregisterReceiver(screenOff) }
        voice.cancel()
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        removeMarker()
        hideInput()
        if (attached) runCatching { windows.removeViewImmediate(container) }
        attached = false
        onClosed(this)
    }

    fun event(event: AccessibilityEvent) {
        if (closed || event.packageName?.toString() == context.packageName) return
        val transition = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            settled?.coveredLayout(event.windowId, event.eventTime, SystemClock.uptimeMillis()) == true) return
        if (arrival != null && (transition || event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            if (arrival.observe(event.packageName?.toString(), event.windowId, transition,
                    event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED || event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
                main.removeCallbacks(showArrival)
                main.postDelayed(showArrival, GuideArrival.SETTLE_MS)
            }
        }
        handoff?.let { focus ->
            if ((transition && foregroundId()?.let { it != focus.window } == true) ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                session.clear()
            } else focus.layout(event.windowId, event.eventTime)
            return
        }
        if (transition || event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val tap = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
            val expected = tap && session.expectingClick(event.windowId)
            val labels = if (expected) event.text.map { it.toString() } + event.contentDescription?.toString().orEmpty()
                else emptyList()
            session.takeover(transition, event.windowId, tap || event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED,
                labels, if (expected) eventBounds(event) else null)
        }
    }

    /** Never ask a disappearing Compose node for its location on the UI thread. */
    private fun eventBounds(event: AccessibilityEvent): FreefallProtocol.Box? {
        if (event.packageName?.toString() != Vocabulary.APP) return null
        return source?.guideEcho?.consumeUntagged(FreefallProtocol.Window(Vocabulary.APP, event.windowId), event.eventTime)
    }

    private fun awake() {
        main.removeCallbacks(idle)
        main.postDelayed(idle, 120_000)
    }

    private fun removeMarker() {
        marker?.let { runCatching { windows.removeViewImmediate(it) } }
        marker = null
    }

    private fun mark(box: FreefallProtocol.Box): Boolean {
        val view = GuideMarker(context, box)
        return runCatching {
            windows.addView(view, layout(MATCH_PARENT, MATCH_PARENT).apply {
                flags = flags or Window.FLAG_NOT_TOUCHABLE or Window.FLAG_LAYOUT_IN_SCREEN
            })
            marker = view
            true
        }.getOrDefault(false)
    }

    private fun hideInput() {
        if (!attached || container.findFocus() !is EditText) return
        runCatching { keyboard.hideSoftInputFromWindow(container.windowToken, 0) }
        container.clearFocus()
    }

    private fun mount(view: View, small: Boolean = false, editing: Boolean = false, lower: Boolean = false) {
        if (closed) return
        awake()
        pending?.let { main.removeCallbacks(it) }
        pending = null
        handoff = null
        main.removeCallbacks(clearReview)
        removeMarker()
        hideInput()
        revision++
        val width = if (small) dp(48) else minOf(dp(332), bounds.widthPixels - dp(24))
        params.width = width
        params.height = if (small) dp(48) else WRAP_CONTENT
        params.flags = if (editing) params.flags and Window.FLAG_NOT_FOCUSABLE.inv()
            else params.flags or Window.FLAG_NOT_FOCUSABLE
        params.gravity = physicalLeft or (if (lower) Gravity.BOTTOM else Gravity.TOP)
        params.x = if (small) bubbleX else bubbleX.coerceIn(dp(8), maxOf(dp(8), bounds.widthPixels - width - dp(12)))
        params.y = if (small) bubbleY else dp(16)
        container.removeAllViews()
        container.addView(view)
        runCatching {
            if (attached) windows.updateViewLayout(container, params)
            else windows.addView(container, params)
            attached = true
        }.onFailure { stop() }
    }

    private fun bubble() {
        if (closed) return
        voice.cancel()
        if (studyOnly) {
            val studyButton = action(say("背词", "Study"), true) { session.submit("背单词") }.apply {
                setPadding(0, 0, 0, 0)
                contentDescription = say("背词，长按停止", "Study. Hold to stop.")
                setOnLongClickListener { stop(); true }
            }
            draggable(studyButton)
            mount(studyButton, small = true)
            return
        }
        val icon = GuideCompass(context).apply {
            contentDescription = say("打开随行助手，长按停止", "Open guide. Hold to stop.")
            background = shape(blue, 24)
            setOnClickListener { edit("") }
            setOnLongClickListener { stop(); true }
            filterTouchesWhenObscured = true
        }
        draggable(icon)
        mount(icon, small = true)
    }

    private fun draggable(view: View) {
        var x = 0f
        var y = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        val hold = Runnable { if (!moved && !closed) view.performLongClick() }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    arrival?.cancel()
                    awake()
                    moved = false
                    x = event.rawX
                    y = event.rawY
                    startX = bubbleX
                    startY = bubbleY
                    main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - x
                    val dy = event.rawY - y
                    if (abs(dx) + abs(dy) > slop) moved = true
                    if (moved && attached) {
                        main.removeCallbacks(hold)
                        bubbleX = (startX + dx.toInt()).coerceIn(0, maxOf(0, bounds.widthPixels - dp(48)))
                        bubbleY = (startY + dy.toInt()).coerceIn(0, maxOf(0, bounds.heightPixels - dp(80)))
                        params.x = bubbleX
                        params.y = bubbleY
                        runCatching { windows.updateViewLayout(container, params) }.onFailure { stop() }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold)
                    if (!closed && !moved && event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
    }

    private fun line() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun panel() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(Color.WHITE, 21).apply { setStroke(dp(1), 0xffb7d1f7.toInt()) }
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isClickable = true
    }
    private fun words(value: String, size: Float = 15f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(ink)
        setPadding(dp(4), dp(4), dp(4), dp(6))
    }

    private fun action(label: String, primary: Boolean = false, act: () -> Unit) = words(label, 14f).apply {
        background = shape(if (primary) blue else soft, 16)
        setTextColor(if (primary) Color.WHITE else blue)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(6), dp(8), dp(6))
        minWidth = dp(48)
        minHeight = dp(48)
        filterTouchesWhenObscured = true
        isFocusable = true
        setOnClickListener {
            if (!closed && isAttachedToWindow) act()
        }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }

    private fun LinearLayout.fill(view: View, gap: Int = 0) {
        addView(view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(gap) })
    }
    private fun LinearLayout.trailing(view: View) {
        addView(view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
    }

    private fun edit(draft: String, hint: String? = null) {
        if (closed) return
        arrival?.cancel()
        editingWindow = foregroundId()
        settled = null
        voice.cancel()
        val entry = EditText(context).apply {
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(0xff536b8b.toInt())
            this.hint = if (mode == Mode.ASSIST) say("输入按钮名，或说向下翻", "Button name or scroll down")
                else say("输入要找的按钮名", "Enter a button name")
            contentDescription = say("随行指令", "Guide request")
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            filters = arrayOf(InputFilter.LengthFilter(FreefallProtocol.MAX_COMMAND))
            setText(draft)
            setSelection(length())
            setPadding(dp(8), 0, dp(4), 0)
            minHeight = dp(48)
            background = shape(soft, 16)
            setOnEditorActionListener { _, code, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP
                if (code == EditorInfo.IME_ACTION_SEND || enter) {
                    if (isAttachedToWindow) submit(GuideNavigation.editorCommand(text.toString()))
                    true
                } else false
            }
        }
        val go = action(say("发送", "Go"), true) { submit(GuideNavigation.editorCommand(entry.text.toString())) }
        val pages = line().apply {
            setPadding(0, dp(7), 0, 0)
            fill(action(say("上一页", "Page up")) { if (entry.text.isBlank()) submit("page up") })
            fill(action(say("下一页", "Page down")) { if (entry.text.isBlank()) submit("page down") }, 6)
        }
        val tap = action(say("点击", "Tap")) {
            GuideNavigation.plainLabel(entry.text.toString())?.let { submit("tap 「$it」") }
        }
        fun syncEditor() {
            val text = entry.text.toString()
            val plain = GuideNavigation.plainLabel(text)
            go.text = if (plain != null) say("找", "Find") else say("发送", "Go")
            go.isEnabled = text.isNotBlank()
            go.alpha = if (go.isEnabled) 1f else .55f
            pages.visibility = if (text.isBlank()) View.VISIBLE else View.GONE
            tap.visibility = if (mode == Mode.ASSIST && plain != null) View.VISIBLE else View.GONE
        }
        entry.doAfterTextChanged { syncEditor() }
        syncEditor()
        val panel = panel().apply {
            addView(line().apply {
                fill(entry)
                trailing(tap)
                trailing(go)
            })
            if (hint != null) addView(words(hint))
            if (mode == Mode.ASSIST && !studyOnly && bounds.heightPixels > dp(500)) addView(pages)
            addView(line().apply {
                setPadding(0, dp(7), 0, 0)
                fill(action(say("收起", "Hide")) { session.clear() })
                if (voiceEnabled) fill(action(say("说话", "Speak")) {
                    if (entry.text.isNotBlank()) {
                        entry.error = say("请先清空文字", "Clear the draft first")
                    } else listen()
                }, 6)
                fill(action(say("停止", "Stop")) { stop() }, 6)
            })
        }
        mount(panel, editing = true)
        entry.requestFocus()
        entry.post {
            if (entry.isAttachedToWindow && !closed) keyboard.showSoftInput(entry, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun listen() {
        val panel = panel().apply {
            addView(line().apply {
                fill(words(say("我在听…", "Listening…")))
                trailing(action(say("取消", "Cancel")) { edit("") })
                trailing(action(say("停止", "Stop")) { stop() })
            })
        }
        mount(panel)
        if (!closed) voice.start()
    }

    private fun submit(command: String) {
        if (closed || command.isBlank()) return
        if (FreefallProtocol.parse(command) == FreefallProtocol.Intent.Stop) { stop(); return }
        val original = editingWindow
        if (source != null && original == null) { render(State.Unavailable); return }
        fun imeVisible() = androidx.core.view.ViewCompat.getRootWindowInsets(container)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        val focus = original?.let {
            GuideFocus(it, SystemClock.uptimeMillis(), imeVisible() || foreground()?.keyboard == true)
        }
        render(State.Looking)
        val current = revision
        handoff = focus
        pending = object : Runnable {
            override fun run() {
                if (current != revision || closed || !attached || pending !== this) return
                val decision = focus?.check(SystemClock.uptimeMillis(), foreground(), imeVisible())
                if (decision == GuideFocus.Decision.WAIT) {
                    main.postDelayed(this, 40)
                    return
                }
                pending = null
                handoff = null
                if (decision == GuideFocus.Decision.CHANGED) {
                    render(State.Rejected(Reason.STALE))
                } else {
                    settled = focus
                    session.submit(command.trim(), expectedWindow = original)
                }
            }
        }.also { main.postDelayed(it, 16) }
    }

    private fun feedback(reason: Reason) = when (reason) {
        Reason.NO_MATCH -> say("没找到，试试按钮上的原话。", "Try the exact button name.")
        Reason.AMBIGUOUS -> say("有几个同名位置，请自己选择。", "More than one match. Please choose it yourself.")
        Reason.GUIDE_ONLY -> say("当前只指路，请手动翻页。", "Guide only. Scroll yourself.")
        Reason.NO_SCROLL -> say("这里不能继续翻页。", "No more pages here.")
        Reason.NO_REPEAT -> say("请再说一次翻页方向。", "Which way should I scroll?")
        Reason.NOT_ALLOWED -> say("这一步请你亲自操作。", "Please do this step yourself.")
        Reason.STALE -> say("页面变了，请重新选择。", "The page changed. Please try again.")
        Reason.PARTIAL_UNSUPPORTED -> say("这台设备只支持整页翻动。", "This device supports whole pages only.")
    }

    private fun review(share: FreefallProtocol.Share): String {
        val data = JSONObject(share.payload)
        val labels = data.getJSONArray("controls")
        return buildString {
            appendLine(data.getString("goal"))
            for (index in 0 until labels.length()) {
                val label = labels.getJSONObject(index)
                appendLine("· " + label.getString("label"))
            }
        }.trimEnd()
    }

    private fun render(state: State) {
        if (closed) return
        if (state == State.Closed) { dispose(); return }
        if (state == State.Ready) { bubble(); return }
        val message = when (state) {
            State.Closed, State.Ready -> return
            State.Looking -> say("找一下…", "Looking…")
            State.Asking -> say("正在找入口…", "Finding the right button…")
            State.Checking -> say("正在看结果…", "Checking…")
            State.Unchanged -> say("页面没变化，已停下。", "No visible change. Stopped.")
            State.Unchecked -> if (studyOnly) say("请看新页面，准备好后再点背词。", "Check the page, then tap Study.") else say("没能确认变化，请看一下。", "Couldn’t verify the result. Please check.")
            State.Clicked -> say("点击后页面有变化", "Page changed after the tap")
            State.Scrolled -> say("翻好了", "Scrolled")
            is State.Choose -> if (state.horizontal)
                say("「${state.label}」从左往右第几个？", "Which “${state.label}”, from the left?")
            else say("「${state.label}」从上往下第几个？", "Which “${state.label}”, from the top?")
            State.Sensitive -> say("这一步涉及敏感信息，请手动完成。", "This step needs you to handle it privately.")
            State.Incomplete -> say("页面没读完整，等它稳定后再试。", "Wait for the page to settle and try again.")
            State.Unavailable -> if (studyOnly) say("请先回到百词斩，关闭弹窗后再点背词。", "Return to Baicizhan and dismiss any pop-ups.")
                else say("请先打开已允许的应用。", "Open an approved app first.")
            State.NoConnection -> say("暂时无法连接，请稍后再试。", "Couldn’t connect. Please try later.")
            State.CannotShare -> say("有些内容不适合分享，请自己操作。", "Please handle this privately.")
            State.PracticeOff -> say("背词示范需要先允许点击。", "Enable reviewed taps to practice.")
            State.Recall -> say("这页由你选「记住了」或「没记住」。到四选一时再点背词。", "Choose what you remember. Tap Study on a four-choice card.")
            State.NeedCard -> say("请先打开百词斩的英文选四个中文释义练习。", "Open a Baicizhan word with four Chinese choices.")
            is State.StudyPreview -> say("从「${state.card.word}」开始示范？", "Start with “${state.card.word}”?")
            is State.Studying -> "${state.number} / ${Vocabulary.LIMIT}  ·  ${state.line}"
            is State.Studied -> if (state.count == 0)
                say("没有选答案，请检查题目或连接。", "No choice made. Check the question or connection.")
                else say("已选 ${state.count} 题。接下来交给你。", "Answered ${state.count}. Your turn.")
            is State.Rejected -> feedback(state.reason)
            is State.Unsure -> if (state.label != null)
                say("这一页没找到「${state.label}」", "No “${state.label}” on this page.")
            else say("没找到。要请 DeepSeek 帮忙吗？", "No match. Ask DeepSeek for help?")
            is State.Preview -> say("只把以下文字发给 DeepSeek？", "Share only these words with DeepSeek?")
            is State.Marked -> if (state.review)
                say("点击「${state.target.label}」？", "Tap “${state.target.label}”?")
                else say("在这里 · ${state.target.label}", "Here · ${state.target.label}")
        }
        if (state is State.Studying) {
            val compact = panel().apply {
                addView(line().apply {
                    fill(words(message).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    })
                    trailing(action(say("停止", "Stop")) { stop() })
                })
            }
            mount(compact)
            if (!closed && state.target != null && !mark(state.target.box)) session.clear()
            return
        }
        val panel = panel().apply {
            addView(words(message).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                typeface = Typeface.DEFAULT_BOLD
                maxLines = if (state is State.Marked && state.review) 5 else 3
                ellipsize = TextUtils.TruncateAt.END
            })
            if (state is State.Unsure && (state.up || state.down)) addView(line().apply {
                setPadding(0, dp(6), 0, 0)
                if (state.up) fill(action(say("往上找", "Look above")) { session.searchPage(false) })
                if (state.down) fill(action(say("往下找", "Look below"), true) { session.searchPage(true) }, if (state.up) 6 else 0)
            })
            if (state is State.Choose) addView(line().apply {
                repeat(state.count) { index ->
                    fill(action((index + 1).toString(), true) { session.choose(index) }, if (index == 0) 0 else 6)
                }
            })
            if (state is State.StudyPreview) addView(ScrollView(context).apply {
                val notice = say(
                    "仅本轮，最多 ${Vocabulary.LIMIT} 题。每题只把单词和四个释义发给 DeepSeek，自动选择并翻页，会改变学习记录。可随时停止。",
                    "Up to ${Vocabulary.LIMIT} cards. Share only each word and four meanings with DeepSeek. Auto-select and continue will update your progress. Stop anytime.")
                val choices = state.card.options.joinToString("\n") { "· " + Vocabulary.clean(it.label) }
                addView(words(notice + "\n\n" + choices, 14f))
            }, MATCH_PARENT, minOf(dp(200), bounds.heightPixels / 3))
            if (state is State.Preview) addView(ScrollView(context).apply {
                addView(words(review(state.share), 14f))
            }, MATCH_PARENT, minOf(dp(144), bounds.heightPixels / 4))
            addView(line().apply {
                setPadding(0, dp(7), 0, 0)
                val busy = state == State.Looking || state == State.Checking || state == State.Asking
                val review = state is State.Preview || state is State.StudyPreview || state is State.Choose || state is State.Marked && state.review
                fill(action(if (busy || review || state is State.Unsure) say("取消", "Cancel")
                    else say("收起", "Hide")) { session.clear() })
                trailing(action(say("停止", "Stop")) { stop() })
                when {
                    state is State.StudyPreview ->
                        trailing(action(say("开始本轮", "Start round"), true) { session.confirmPractice() })
                    state is State.Marked && state.review ->
                        trailing(action(say("确认点击", "Tap once"), true) { session.confirmClick() })
                    state is State.Unsure && state.label != null ->
                        trailing(action(say("请 AI 找", "Ask AI")) { session.preview(state.question) })
                    state is State.Unsure ->
                        trailing(action(say("先看看", "Preview"), true) { session.preview(state.question) })
                    state is State.Preview ->
                        trailing(action(say("仅这一次", "Share once"), true) { session.confirmShare() })
                    state is State.Choose -> Unit
                    state == State.Scrolled -> trailing(action(say("再翻一页", "Again"), true) { session.submit("again") })
                    studyOnly && !busy -> trailing(action(say("重看", "Check"), true) { session.submit("背单词") })
                    !busy -> trailing(action(say("继续", "Next"), true) { session.clear(); edit("") })
                }
            })
        }
        val target = (state as? State.Marked)?.target
        mount(panel, lower = target != null && target.box.top + target.box.bottom < bounds.heightPixels)
        if (closed) return
        if (target != null && !mark(target.box)) { session.clear(); return }
        val ttl = when (state) {
            is State.Marked, is State.Choose, is State.Preview, is State.StudyPreview -> FreefallProtocol.REVIEW_MS
            State.Looking, State.Checking, State.Asking -> return
            is State.Unsure -> 15_000L
            State.Clicked -> 2_500L
            State.Scrolled -> 5_000L
            else -> 5_000L
        }
        main.postDelayed(clearReview, ttl)
    }
}
