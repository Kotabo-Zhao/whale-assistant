package io.deepseekharness.mobile

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.AssetFileDescriptor
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import android.webkit.WebViewDatabase
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.getcapacitor.BridgeActivity
import io.deepseekharness.mobile.runtime.RuntimeSharedInbox
import io.deepseekharness.mobile.runtime.RuntimeStore
import io.deepseekharness.mobile.runtime.SharedFileImportBatch
import io.deepseekharness.mobile.runtime.SharedFileImportBatch.Status as ImportResult
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Capacitor 外壳 Activity，承载管理界面（`src/` 的 React 页面）。
 *
 * 先让应用收起最上层面板或回到上一页。系统通知、助手自动跳转等路径没有
 * 触摸手势，部分 WebView 会在 canGoBack/goBack 中跳过这些历史项。
 * 外壳还没就绪时沿用 WebView 回退。到达首页才把任务移到后台。
 *
 * 关于「双重处理」：Capacitor 7.4.3 的 `BridgeActivity` 没有实现 `onBackPressed`，
 * 也不注册任何 `OnBackPressedCallback`（已核对上游源码），因此这里注册的回调是返回键的
 * 唯一处理路径。回调被消费后不会再落到 AppCompat 默认的 `finish()`；本类也刻意不重写
 * `onBackPressed()`，避免「既 goBack 又 finish」的两条路径同时生效。
 */
class MainActivity : BridgeActivity() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(AppThemePreference.palette(AppLanguage.localizedContext(base)))
    }
    private val harnessSurface = MainHarnessSurface(this)
    private val importExecutor = Executors.newSingleThreadExecutor()
    private val pendingShortcut = java.util.concurrent.atomic.AtomicReference<String?>()
    internal fun consumeShortcut(): String? = pendingShortcut.getAndSet(null)
    /** 冒烟跳过引导的轮询。只有可调试包且启动 Intent 明确要求时才会转起来。 */
    private val smokeHandler = Handler(Looper.getMainLooper())
    private var smokeSkipActive = false
    /** 冒烟要看的页。只有可调试包上的跳过引导参数会改它，默认停在聊天页。 */
    private var smokePage = SmokeOnboarding.PAGE_CHAT
    /** 1 像素的无障碍节点。WebView 自己的文字经常不进 uiautomator，页面标记放在这个原生节点上。 */
    private var smokeMarkerView: View? = null
    private val smokeTick = object : Runnable {
        override fun run() {
            if (!smokeSkipActive) return
            val webView = bridge?.webView
            if (webView == null) {
                smokeHandler.postDelayed(this, SMOKE_PROBE_MS)
                return
            }
            webView.evaluateJavascript(SmokeOnboarding.probeScript(smokePage)) { raw ->
                if (!smokeSkipActive) return@evaluateJavascript
                val marker = SmokeOnboarding.contentMarker(SmokeOnboarding.parseProbe(raw))
                webView.contentDescription = marker
                publishSmokeMarker(marker)
                smokeHandler.postDelayed(this, SMOKE_PROBE_MS)
            }
        }
    }
    private var fallbackMimeTypes = arrayOf(ANY_MIME_TYPE)
    private val fallbackFilePicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) enqueueFileImport(uris, allowPermissionFallback = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 尽早在后台线程预热 WebView 提供方，与下面的桥接初始化、布局 inflate 并行。
        warmUpWebView()
        pendingShortcut.set(if (savedInstanceState == null) WhaleShortcuts.destination(this, intent)
            else savedInstanceState.getString(PENDING_SHORTCUT))
        registerPlugin(MobileRuntimePlugin::class.java)
        super.onCreate(savedInstanceState)
        val app = applicationContext
        importExecutor.execute { WhaleShortcuts.publish(app) }
        io.deepseekharness.mobile.companion.SharedMemoryJobs.bootstrap(applicationContext)
        io.deepseekharness.mobile.companion.WhaleParseJobs.recover(applicationContext)
        val semantic = io.deepseekharness.mobile.companion.SemanticControl(applicationContext)
        if (semantic.enabled && !semantic.isComplete()) runCatching { io.deepseekharness.mobile.companion.SemanticIndexJobs.schedule(applicationContext, 5_000) }
        io.deepseekharness.mobile.companion.CompanionRecurringReminder.requestRecovery(applicationContext)
        io.deepseekharness.mobile.companion.WorkerRuntimeWake.resumeInterrupted(applicationContext)
        io.deepseekharness.mobile.companion.WhaleDreamingJob.schedule(applicationContext)
        AppWindowInsets.apply(this)
        handleExternalFileIntent(intent, acceptText = savedInstanceState == null)
        applySystemFontScale()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (harnessSurface.onBack()) return
                val webView = bridge?.webView
                if (webView == null) {
                    moveTaskToBack(true)
                    return
                }
                // The event is local to the Capacitor shell. It exposes no native API to guest pages.
                webView.evaluateJavascript(
                    "!window.dispatchEvent(new Event('whale:system-back',{cancelable:true}))"
                ) { handled ->
                    if (handled == "true" || isFinishing || isDestroyed || bridge?.webView !== webView) {
                        return@evaluateJavascript
                    }
                    if (webView.canGoBack()) webView.goBack()
                    else if (!harnessSurface.returnFromManage()) moveTaskToBack(true)
                }
            }
        })

        /*
         * 外壳壁纸可能是视频：WebView 默认 `mediaPlaybackRequiresUserGesture = true`。
         * 用户刚选完壁纸时那次手势还能放行播放，但冷启动后没有任何用户手势，
         * AppBackground 里的 muted autoplay 会被拦下，壁纸就只剩一层底色。
         * 外壳只加载本仓库打包的本地页面，这里放开自动播放不会引入外部内容。
         */
        bridge?.webView?.settings?.mediaPlaybackRequiresUserGesture = false
        maybeStartSmokeSkip(intent)
        io.deepseekharness.mobile.companion.InterruptionBroker.noteOpened(this, intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShortcut.get()?.let { outState.putString(PENDING_SHORTCUT, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A one-shot editor request must not replace the task's original launch intent.
        WhaleShortcuts.destination(this, intent)?.let {
            pendingShortcut.set(it)
            io.deepseekharness.mobile.companion.WhaleAppControlBus.emit(org.json.JSONObject().put("action", "shortcut"))
            return
        }
        setIntent(intent)
        maybeStartSmokeSkip(intent)
        io.deepseekharness.mobile.companion.InterruptionBroker.noteOpened(this, intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_HARNESS, false)) {
            val sessionId = runCatching { HarnessPageUrl.requireValidSessionId(intent.getStringExtra(EXTRA_SESSION_ID)) }.getOrNull()
            if (sessionId == null || !openHarnessSurface(sessionId)) harnessSurface.showIfOwned()
        }
        handleExternalFileIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppForeground.onActivityStarted()
    }

    override fun onStop() {
        io.deepseekharness.mobile.companion.ChatPresence.note(false)
        AppForeground.onActivityStopped()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        io.deepseekharness.mobile.companion.EntrustWork.signal(applicationContext)
        harnessSurface.resume()
        bridge?.webView?.let {WhaleMotion.sync(it)}
        // 主题可能刚在 Web 侧被改过，系统深色模式也可能在后台切换过；每次回到前台重算一次状态栏，
        // 比在每条改动路径上分别通知可靠。
        AppThemePreference.applySafely(this)
        // 用户已经回到应用，界面本身就会显示运行时状态：任务通知在这里没有存在价值（登记册 §5.5）。
        io.deepseekharness.mobile.runtime.TaskNotification.clear(this)
        io.deepseekharness.mobile.companion.InterruptionBroker.onAppForeground(this)
        io.deepseekharness.mobile.companion.PendingRecovery.onAppForeground(this)
        io.deepseekharness.mobile.companion.OfflineRequestQueue.onAppForeground(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // `uiMode` 在 configChanges 列表里，系统切换深色**不会重建本 Activity**，
        // 所以这里必须自己重算：否则「跟随系统」时状态栏会一直停在旧配色。
        AppThemePreference.applySafely(this)
    }

    override fun onDestroy() {
        smokeSkipActive = false
        smokeHandler.removeCallbacksAndMessages(null)
        smokeMarkerView?.let { marker -> (marker.parent as? ViewGroup)?.removeView(marker) }
        smokeMarkerView = null
        harnessSurface.destroy()
        importExecutor.shutdownNow()
        super.onDestroy()
    }

    /** 冒烟专用。普通启动不会走到这里，也不会往界面上加这个节点。 */
    private fun publishSmokeMarker(marker: String) {
        val host = window?.decorView as? ViewGroup ?: return
        val view = smokeMarkerView ?: View(this).also { created ->
            created.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            created.isClickable = false
            created.isFocusable = false
            val params = FrameLayout.LayoutParams(1, 1).apply { gravity = Gravity.TOP or Gravity.START }
            host.addView(created, params)
            smokeMarkerView = created
        }
        view.contentDescription = marker
    }

    /**
     * 可调试包收到冒烟 extra 时，把引导标记写成已完成，并在 WebView 的 contentDescription 上
     * 报告当前是聊天页还是「我的」。正式包和普通启动不进这里，也不改用户已经保存的其它数据。
     */
    private fun maybeStartSmokeSkip(intent: Intent?) {
        val requested = intent?.getBooleanExtra(SmokeOnboarding.EXTRA_SKIP_ONBOARDING, false) == true
        if (!SmokeOnboarding.shouldApply(isDebuggable(), requested)) return
        intent?.getStringExtra(SmokeOnboarding.EXTRA_SMOKE_PAGE)?.let { raw ->
            smokePage = SmokeOnboarding.normalizePage(raw)
        }
        if (smokeSkipActive) return
        smokeSkipActive = true
        smokeHandler.post(smokeTick)
    }

    private fun isDebuggable(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Only the native bridge dispatches this after publishing the current session authorization. */
    internal fun openHarnessSurface(sessionId: String?): Boolean {
        val access = AppAuthenticationState.harnessAccess() ?: return false
        val opened=harnessSurface.open(access, sessionId)
        if(opened) navigateFromHarness("harness")
        return opened
    }

    /** The check runs on the UI thread immediately before showing the isolated surface. */
    internal fun isHarnessTabSelected(): Boolean = bridge?.webView?.url?.substringAfter('#', "") == "harness"

    /** Fixed tab names only; no values from the isolated Harness page cross this boundary. */
    internal fun navigateFromHarness(tab: String) {
        val target = when (tab) {
            "harness" -> "harness"
            "conversation" -> "conversation"
            "assistant-memory" -> "assistant-memory"
            "assistant-tasks" -> "assistant-tasks"
            "tools" -> "tools"
            "plugins" -> "plugins"
            "settings" -> "settings"
            else -> return
        }
        bridge?.webView?.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('dsh-native-tab',{detail:'$target'}));", null,
        )
    }


    internal fun discardHarnessSurface() { harnessSurface.discard() }
    internal fun refreshHarnessTheme() { harnessSurface.refreshTheme() }
    internal fun updateHarnessViewport(visible:Boolean,x:Double,y:Double,width:Double,height:Double,viewportWidth:Double) {
        harnessSurface.updateViewport(visible,x,y,width,height,viewportWidth)
    }

    /** Called after a user edits and chooses a task in the local management UI. */
    internal fun insertTaskDraft(text: String): Boolean {
        if (!SharedTextImport.canInsertDraft(text) || isFinishing || isDestroyed) return false
        harnessSurface.showIfOwned()
        if (harnessSurface.insertSharedText(text)) return true
        harnessSurface.sharedTextCopyFallback(text)
        return false
    }

    /**
     * 管理界面的字号跟随系统字号（登记册 5.6-I）。
     *
     * 外壳的 CSS 已经把字号全部 rem 化、根字号也不写死，但 **WebView 不会因为系统字号变大
     * 就改变 rem 基准**——只有 `WebSettings.textZoom` 能带上这件事。不接这一步，
     * 用户在系统设置里把字体调到最大，应用内文字仍然纹丝不动。
     *
     * 时机：`fontScale` **不在** `configChanges` 列表里（见 AndroidManifest 的 MainActivity），
     * 所以系统改字号会重建 Activity，在 `onCreate` 里读一次就够；不需要额外监听。
     * `bridge` 在 `super.onCreate` 之后才可用，因此调用点放在那之后。
     */
    private fun applySystemFontScale() {
        val settings = bridge?.webView?.settings ?: return
        settings.textZoom = AppTextScale.percentOf(resources.configuration.fontScale)
    }

    /**
     * 在后台线程预热 WebView 提供方。
     *
     * 冷启动时第一个 WebView 实例化会触发系统 WebView APK 加载与 native 库初始化，
     * 这是主线程上的固定大头。[WebViewDatabase.getInstance] 内部同样会加载 WebView
     * provider，而该 API 官方允许在后台线程调用；在 onCreate 最早期发起后，它与
     * Capacitor 的桥接初始化并行，provider 初始化全局只发生一次，随后管理界面与
     * Harness 会话页创建 WebView 时直接复用。异常静默回退到系统默认的懒加载路径。
     */
    private fun warmUpWebView() {
        webViewWarmupExecutor.execute {
            runCatching { WebViewDatabase.getInstance(applicationContext) }
        }
    }

    /** 从外部 Intent 拿到用户选中的 content URI，复制进私有 inbox 目录。 */
    private fun handleExternalFileIntent(intent: Intent, acceptText: Boolean = true) {
        // 普通桌面启动使用 ACTION_MAIN（或没有 action），不属于外部文件导入。
        // 只有系统明确发起的查看/分享 Intent 才进入 URI 校验，否则每次打开应用都会
        // 因为没有 URI 错误地弹出“仅支持通过系统文件提供方导入文件”。
        val action = intent.action ?: return
        if (action != Intent.ACTION_VIEW &&
            action != Intent.ACTION_SEND &&
            action != Intent.ACTION_SEND_MULTIPLE
        ) return

        val uris = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
                    ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri,
            )
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: arrayListOf<Uri>())
                    .asSequence()
                    .filterIsInstance<Uri>()
                    .take(MAX_IMPORT_FILES)
                    .toList()
                    .ifEmpty {
                        (0 until minOf(intent.clipData?.itemCount ?: 0, MAX_IMPORT_FILES))
                            .map { intent.clipData!!.getItemAt(it).uri }
                    }
            }
            else -> emptyList()
        }
        val acceptedUris = uris.asSequence()
            .filter { it.scheme == "content" }
            .distinct()
            .take(MAX_IMPORT_FILES)
            .toList()
        if (acceptedUris.isEmpty()) {
            if (action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
                if (acceptText) reviewSharedText(runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull())
                return
            }
            Toast.makeText(this, "仅支持通过系统文件提供方导入文件", Toast.LENGTH_SHORT).show()
            return
        }
        fallbackMimeTypes = acceptedMimeTypes(intent)
        enqueueFileImport(acceptedUris, allowPermissionFallback = true)
    }

    private fun reviewSharedText(value: CharSequence?) {
        val bytes = SharedTextImport.encode(value)
        if (bytes == null) { showImportToast("分享文字为空或超过大小限制。") ; return }
        val text = String(bytes, Charsets.UTF_8)
        val preview = text.take(600) + if (text.length > 600) "\n…（预览已截断，保存的是完整内容）" else ""
        val askAction = {
            io.deepseekharness.mobile.companion.WhaleAppControlBus.emit(
                org.json.JSONObject().put("action", "ask").put("prompt", "请帮我分析或处理以下我刚分享过来的内容：\n\n" + text.take(8_000)),
            )
        }
        val saveAction = {
            androidx.appcompat.app.AlertDialog.Builder(AppThemePreference.palette(this)).setTitle("选择保存位置")
                .setMessage("本地资料支持最长 200 万字并自动分段保存；开启对话资料访问后，匹配内容可能发送给模型。收件箱可供运行环境读取。")
                .setPositiveButton("本地资料库") { _, _ -> saveSharedKnowledge(text) }
                .setNeutralButton("收件箱") { _, _ -> saveSharedTextToInbox(bytes) }
                .setNegativeButton("取消", null).show()
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(AppThemePreference.palette(this)).setTitle("处理分享的文字")
            .setMessage("$preview\n\n保存到本机收件箱后，运行环境及当前或后续对话可能读取并发送给模型。放入草稿后请核对，再自行发送。")
            .setPositiveButton("直接问助手") { _, _ -> askAction() }
        if (SharedTextImport.canInsertDraft(text)) {
            dialog.setNeutralButton("放入对话草稿") { _, _ ->
                harnessSurface.showIfOwned()
                if (!harnessSurface.insertSharedText(text)) harnessSurface.sharedTextCopyFallback(text)
            }
            dialog.setNegativeButton("保存…") { _, _ -> saveAction() }
        } else {
            dialog.setNeutralButton("保存…") { _, _ -> saveAction() }
            dialog.setNegativeButton("取消", null)
        }
        dialog.show()
    }

    private fun saveSharedKnowledge(text: String) {
        try {
            importExecutor.execute {
                val result = runCatching { io.deepseekharness.mobile.companion.CompanionKnowledgeStore(applicationContext).add(text) }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showImportToast(result.fold(
                        { if (it) "已保存到本地资料库，可在助手设置中查看。" else "资料库中已有相同内容。" },
                        { "无法保存资料：${it.message ?: "请检查资料库"}" },
                    ))
                }
            }
        } catch (_: Exception) { showImportToast("保存任务无法启动，请重试。") }
    }

    private fun saveSharedTextToInbox(bytes: ByteArray) {
                try {
                    importExecutor.execute {
                        val status = runCatching {
                            val inbox = RuntimeSharedInbox(RuntimeStore(applicationContext))
                            val dir = inbox.stagingDirectory()
                            inbox.withPendingFile { pending ->
                                Files.newOutputStream(pending.toPath(), StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { it.write(bytes) }
                                val target = File(dir, "${UUID.randomUUID()}-shared-text.txt")
                                RuntimeSharedInbox.withLock { Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                            }
                            inbox.deliver()
                        }
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) showImportToast(status.fold(
                                { if (it) "文字已保存到应用收件箱。" else "文字已安全暂存，运行环境准备完成后可在收件箱使用。" },
                                { "无法保存分享文字，请重试。" },
                            ))
                        }
                    }
                } catch (_: Exception) { showImportToast("导入任务无法启动，请重试。") }
    }

    private fun enqueueFileImport(uris: List<Uri>, allowPermissionFallback: Boolean) {
        try {
            importExecutor.execute {
                val result = try {
                    importFiles(uris)
                } catch (_: Throwable) {
                    SharedFileImportBatch.Result(ImportResult.SOURCE_UNREADABLE)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val partial = result.acceptedCount > 0 && result.status != ImportResult.SUCCESS && result.status != ImportResult.STAGED
                    if (partial) {
                        val received = if (result.deliveryComplete) "已导入" else "已暂存"
                        val failure = when (result.status) {
                            ImportResult.TOO_LARGE -> "其余超过 64 MB"
                            ImportResult.PERMISSION_DENIED -> "其余无读取权限"
                            ImportResult.DESTINATION_UNAVAILABLE -> "其余无法保存"
                            else -> "其余来源不可读"
                        }
                        // 已接收的文件不再用选择器整批重试，避免用户误以为全部失败而重复导入。
                        showImportToast("$received ${result.acceptedCount} 个；$failure")
                        return@runOnUiThread
                    }
                    when (result.status) {
                        ImportResult.SUCCESS -> showImportToast("文件已导入应用收件箱")
                        ImportResult.STAGED -> showImportToast("文件已安全暂存，运行时准备完成后可在工作区 inbox 中使用")
                        ImportResult.TOO_LARGE -> showImportToast("文件超过 64 MB，无法导入")
                        ImportResult.PERMISSION_DENIED -> {
                            if (allowPermissionFallback) launchPermissionFallback()
                            else showImportToast("无法读取所选文件，请更换文件提供方")
                        }
                        ImportResult.SOURCE_UNREADABLE -> showImportToast("文件来源不可读，请重新选择")
                        ImportResult.DESTINATION_UNAVAILABLE -> showImportToast("应用收件箱不可写，导入失败")
                    }
                }
            }
        } catch (_: Throwable) {
            showImportToast("导入任务无法启动，请重试")
        }
    }

    private fun importFiles(uris: List<Uri>): SharedFileImportBatch.Result {
        val store = RuntimeStore(applicationContext)
        val sharedInbox = RuntimeSharedInbox(store)
        val inbox = try {
            sharedInbox.stagingDirectory()
        } catch (_: Exception) {
            return SharedFileImportBatch.Result(ImportResult.DESTINATION_UNAVAILABLE)
        }

        return SharedFileImportBatch.run(uris.take(MAX_IMPORT_FILES), importOne = { index, uri ->
            val name = queryDisplayName(uri) ?: "shared-file-$index"
            val safeName = name.take(MAX_SOURCE_NAME_LENGTH)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(MAX_FILE_NAME_LENGTH)
                .ifEmpty { "shared-file-$index" }
            val target = File(inbox, "${UUID.randomUUID()}-$safeName")
            try {
                sharedInbox.withPendingFile { pending ->
                    val result = copySharedFile(uri, pending)
                    if (result != ImportResult.SUCCESS) result
                    else {
                        RuntimeSharedInbox.withLock {
                            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        }
                        ImportResult.SUCCESS
                    }
                }
            } catch (_: Exception) {
                ImportResult.DESTINATION_UNAVAILABLE
            }
        }, deliver = sharedInbox::deliver)
    }

    private fun copySharedFile(uri: Uri, target: File): ImportResult {
        val input = try {
            openSharedInputStream(uri)
        } catch (_: SecurityException) {
            return ImportResult.PERMISSION_DENIED
        } catch (_: IOException) {
            return ImportResult.SOURCE_UNREADABLE
        }

        return try {
            input.use { source ->
                try {
                    Files.newOutputStream(
                        target.toPath(),
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS,
                    ).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        var total = 0L
                        while (true) {
                            if (Thread.currentThread().isInterrupted) return ImportResult.SOURCE_UNREADABLE
                            val read = try {
                                source.read(buffer)
                            } catch (_: SecurityException) {
                                return ImportResult.PERMISSION_DENIED
                            } catch (_: IOException) {
                                return ImportResult.SOURCE_UNREADABLE
                            }
                            if (read < 0) break
                            total += read
                            if (total > MAX_IMPORT_BYTES) return ImportResult.TOO_LARGE
                            try {
                                output.write(buffer, 0, read)
                            } catch (_: IOException) {
                                return ImportResult.DESTINATION_UNAVAILABLE
                            }
                        }
                    }
                } catch (_: FileNotFoundException) {
                    return ImportResult.DESTINATION_UNAVAILABLE
                } catch (_: SecurityException) {
                    return ImportResult.DESTINATION_UNAVAILABLE
                } catch (_: IOException) {
                    return ImportResult.DESTINATION_UNAVAILABLE
                }
            }
            ImportResult.SUCCESS
        } catch (_: SecurityException) {
            ImportResult.PERMISSION_DENIED
        } catch (_: IOException) {
            ImportResult.SOURCE_UNREADABLE
        }
    }

    /** 部分云文档服务只通过 typed asset 暴露虚拟文件，openInputStream 拿不到。 */
    @Throws(IOException::class, SecurityException::class)
    private fun openSharedInputStream(uri: Uri): InputStream {
        try {
            contentResolver.openInputStream(uri)?.let { return it }
        } catch (_: FileNotFoundException) {
            // 普通 openInputStream 失败后回退到 openTypedAssetFileDescriptor（云文档虚拟文件走这里）。
        }
        val mimeType = try {
            contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
            ?.takeIf(::isValidMimeType)
            ?: ANY_MIME_TYPE
        val descriptor: AssetFileDescriptor = contentResolver.openTypedAssetFileDescriptor(
            uri,
            mimeType,
            null,
        ) ?: throw FileNotFoundException("content provider returned no file descriptor")
        return try {
            descriptor.createInputStream()
        } catch (error: Exception) {
            descriptor.close()
            throw error
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun acceptedMimeTypes(intent: Intent): Array<String> {
        val types = buildList {
            intent.type?.takeIf(::isValidMimeType)?.let(::add)
            val description = intent.clipData?.description
            if (description != null) {
                for (index in 0 until description.mimeTypeCount) {
                    description.getMimeType(index)?.takeIf(::isValidMimeType)?.let(::add)
                }
            }
        }.distinct().take(MAX_MIME_TYPES)
        return types.takeIf { it.isNotEmpty() }?.toTypedArray() ?: arrayOf(ANY_MIME_TYPE)
    }

    private fun isValidMimeType(value: String): Boolean =
        value.length in 3..MAX_MIME_TYPE_LENGTH &&
            value.contains('/') &&
            value.none { it.isISOControl() }

    private fun launchPermissionFallback() {
        showImportToast("文件来源未授予读取权限，请在系统选择器中重新选择")
        try {
            fallbackFilePicker.launch(fallbackMimeTypes)
        } catch (_: RuntimeException) {
            showImportToast("无法打开系统文件选择器")
        }
    }

    private fun showImportToast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val PENDING_SHORTCUT = "whale.pendingShortcut"
        internal const val EXTRA_SESSION_ID = "io.deepseekharness.mobile.extra.SESSION_ID"
        const val EXTRA_SHOW_HARNESS = "io.deepseekharness.mobile.extra.SHOW_EMBEDDED_HARNESS"
        /**
         * WebView 提供方预热专用线程：进程级单线程、守护线程，不随 Activity 销毁关闭。
         */
        private val webViewWarmupExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "dsh-webview-warmup").apply { isDaemon = true }
        }

        private const val SMOKE_PROBE_MS = 500L
        private const val ANY_MIME_TYPE = "*/*"
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val MAX_IMPORT_BYTES = 64L * 1024 * 1024
        private const val MAX_IMPORT_FILES = 16
        private const val MAX_FILE_NAME_LENGTH = 120
        private const val MAX_SOURCE_NAME_LENGTH = 512
        private const val MAX_MIME_TYPES = 16
        private const val MAX_MIME_TYPE_LENGTH = 127
    }

}
