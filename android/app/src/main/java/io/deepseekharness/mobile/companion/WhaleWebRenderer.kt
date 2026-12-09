package io.deepseekharness.mobile.companion

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 后台共享浏览器引擎（Local Shared WebView Sandbox + Human Takeover）。
 *
 * 对标 Muse 的人机共享浏览器（纯本机运行，不抢占用户前台屏幕）：
 * 1. 支持离屏页面渲染提取（[renderAndExtract]）与持久会话 DOM 操作（click / fill / scroll / extract）；
 * 2. 自动复用 [WhaleSiteVault] 加密站点登录态 Cookie 与 [WhaleWebFetcher.validatePublicUrl] SSRF 防护；
 * 3. 内置登录/验证码/支付阻断检测（[detectBlocker]）与人工 5 秒接管握手（[requestHumanTakeover] / [resolveTakeover]），
 *    遇到人机验证或敏感确认时通知前台弹接管卡，用户处理完后共享同一份 CookieManager 会话无缝交回 Agent 续跑。
 */
internal object WhaleWebRenderer {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private const val MAX_SESSIONS = 3

    data class BlockerInfo(
        val blocked: Boolean,
        val kind: String = "", // login | captcha | payment | ""
        val reason: String = "",
    )

    data class TakeoverTicket(
        val id: String,
        val url: String,
        val reason: String,
        val kind: String,
        val createdAtMs: Long = System.currentTimeMillis(),
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var resolved: Boolean = false,
        @Volatile var continued: Boolean = false,
        @Volatile var note: String = "",
    ) {
        fun json(): JSONObject = JSONObject()
            .put("takeoverId", id)
            .put("url", url)
            .put("reason", reason)
            .put("kind", kind)
            .put("resolved", resolved)
            .put("continued", continued)
            .put("note", note)
    }

    private data class PersistentSession(
        val id: String,
        val webView: WebView,
        @Volatile var currentUrl: String = "",
        @Volatile var lastUsedAtMs: Long = System.currentTimeMillis(),
    )

    private val sessions = ConcurrentHashMap<String, PersistentSession>()
    private val takeovers = ConcurrentHashMap<String, TakeoverTicket>()

    /** 检测页面标题、URL 或文本是否命中登录墙、验证码或敏感支付确认。 */
    fun detectBlocker(url: String, title: String, content: String): BlockerInfo {
        val hay = "${url.lowercase()} ${title.lowercase()} ${content.take(800).lowercase()}"
        val captchaCues = listOf("captcha", "recaptcha", "hcaptcha", "geetest", "滑动验证", "人机验证", "安全验证", "验证码", "verify you are human")
        if (captchaCues.any { it in hay }) {
            return BlockerInfo(true, "captcha", "页面触发人机/验证码校验，需要你接管完成验证后交回继续。")
        }
        val paymentCues = listOf("checkout", "pay now", "确认支付", "立即支付", "收银台", "支付密码", "银行卡号", "credit card")
        if (paymentCues.any { it in hay }) {
            return BlockerInfo(true, "payment", "页面进入支付/结账敏感环节，必须由你亲自确认。")
        }
        val loginUrlCues = listOf("/login", "/signin", "/sign-in", "passport.", "oauth/authorize", "accounts.google.com")
        val loginTextCues = listOf("请先登录", "扫码登录", "账号密码登录", "sign in to continue", "log in to continue")
        if (loginUrlCues.any { it in url.lowercase() } || (loginTextCues.any { it in hay } && content.trim().length < 500)) {
            return BlockerInfo(true, "login", "页面需要登录态，请接管完成登录后交回鲸鱼娘继续。")
        }
        return BlockerInfo(false)
    }

    /** 发起一次人工接管请求，并通过 ControlBus 通知前台弹出接管卡片。 */
    fun requestHumanTakeover(
        url: String,
        reason: String,
        kind: String = "login",
        waitTimeoutMs: Long = 0L,
    ): TakeoverTicket {
        val id = "to-${UUID.randomUUID().toString().take(8)}"
        val ticket = TakeoverTicket(id = id, url = url.trim(), reason = reason.trim().take(240), kind = kind)
        takeovers[id] = ticket
        runCatching {
            WhaleAppControlBus.emit(
                JSONObject()
                    .put("action", "browser_takeover")
                    .put("takeoverId", id)
                    .put("url", ticket.url)
                    .put("reason", ticket.reason)
                    .put("kind", ticket.kind),
            )
        }
        if (waitTimeoutMs > 0L) {
            ticket.latch.await(waitTimeoutMs.coerceAtMost(180_000L), TimeUnit.MILLISECONDS)
        }
        return ticket
    }

    /** 用户完成接管操作后调用，唤醒等待中的后台浏览器任务继续执行。 */
    fun resolveTakeover(takeoverId: String, continued: Boolean = true, note: String = ""): Boolean {
        val ticket = takeovers[takeoverId.trim()] ?: return false
        ticket.resolved = true
        ticket.continued = continued
        ticket.note = note.trim().take(200)
        ticket.latch.countDown()
        return true
    }

    fun getTakeover(takeoverId: String): TakeoverTicket? = takeovers[takeoverId.trim()]

    fun activeSessionCount(): Int = sessions.size

    fun closeSession(sessionId: String): Boolean {
        val removed = sessions.remove(sessionId.trim()) ?: return false
        Handler(Looper.getMainLooper()).post {
            runCatching {
                removed.webView.stopLoading()
                removed.webView.destroy()
            }
        }
        return true
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun executeSessionAction(
        context: Context,
        action: String,
        rawUrl: String = "",
        selector: String = "",
        value: String = "",
        sessionId: String = "default",
        waitMs: Long = 2200L,
        maxChars: Int = 6000,
    ): JSONObject {
        val cleanAction = action.trim().lowercase().ifBlank { "extract" }
        val sid = sessionId.trim().ifBlank { "default" }.take(40)
        if (cleanAction == "close") {
            val closed = closeSession(sid)
            return JSONObject().put("ok", true).put("action", "close").put("sessionId", sid).put("closed", closed)
        }
        if (cleanAction == "takeover") {
            val url = rawUrl.trim().ifBlank { sessions[sid]?.currentUrl.orEmpty() }
            if (url.isNotEmpty()) WhaleWebFetcher.validatePublicUrl(url)
            val ticket = requestHumanTakeover(
                url = url,
                reason = value.trim().ifBlank { "需要你人工接管完成当前网页操作（登录/验证/确认）后交回继续。" },
                kind = selector.trim().ifBlank { "manual" },
                waitTimeoutMs = 0L,
            )
            return JSONObject()
                .put("ok", true)
                .put("action", "takeover")
                .put("needsHumanTakeover", true)
                .put("takeover", ticket.json())
        }
        if (cleanAction == "extract" && rawUrl.isNotBlank() && !sessions.containsKey(sid)) {
            return renderAndExtract(context, rawUrl, waitMs, maxChars)
        }

        val app = context.applicationContext
        val targetUrl = if (rawUrl.isNotBlank()) WhaleWebFetcher.validatePublicUrl(rawUrl).toString() else ""
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return JSONObject().put("ok", false).put("error", "共享浏览器工具必须在后台线程调用")
        }
        val safeWait = waitMs.coerceIn(600L, 8000L)
        val safeMaxChars = maxChars.coerceIn(500, 12_000)
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<JSONObject>()
        val mainHandler = Handler(Looper.getMainLooper())

        mainHandler.post {
            try {
                // 控制持久会话上限，防止内存占用
                if (!sessions.containsKey(sid) && sessions.size >= MAX_SESSIONS) {
                    val oldest = sessions.values.minByOrNull { it.lastUsedAtMs }
                    if (oldest != null) closeSession(oldest.id)
                }
                val session = sessions.getOrPut(sid) {
                    val wv = WebView(app).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.userAgentString = DESKTOP_UA
                        layout(0, 0, 1080, 1920)
                    }
                    PersistentSession(sid, wv)
                }
                session.lastUsedAtMs = System.currentTimeMillis()
                val webView = session.webView

                fun runDomOp() {
                    val escapedSel = JSONObject.quote(selector.trim())
                    val escapedVal = JSONObject.quote(value)
                    val opJs = when (cleanAction) {
                        "click" -> """
                            (function() {
                              var sel = $escapedSel;
                              var el = null;
                              try { el = document.querySelector(sel); } catch (e) {}
                              if (!el && sel) {
                                var all = document.querySelectorAll('a,button,[role="button"],input[type="submit"]');
                                for (var i = 0; i < all.length; i++) {
                                  if ((all[i].innerText || all[i].value || '').indexOf(sel) >= 0) { el = all[i]; break; }
                                }
                              }
                              if (!el) return JSON.stringify({ ok: false, error: '未找到目标元素: ' + sel });
                              el.click();
                              return JSON.stringify({ ok: true, clicked: (el.innerText || el.tagName || sel).slice(0, 80), finalUrl: location.href });
                            })();
                        """.trimIndent()
                        "fill" -> """
                            (function() {
                              var sel = $escapedSel;
                              var val = $escapedVal;
                              var el = null;
                              try { el = document.querySelector(sel); } catch (e) {}
                              if (!el) return JSON.stringify({ ok: false, error: '未找到输入框: ' + sel });
                              el.focus();
                              el.value = val;
                              el.dispatchEvent(new Event('input', { bubbles: true }));
                              el.dispatchEvent(new Event('change', { bubbles: true }));
                              return JSON.stringify({ ok: true, filled: sel, length: val.length, finalUrl: location.href });
                            })();
                        """.trimIndent()
                        else -> """
                            (function() {
                              var title = (document.title || '').trim();
                              var url = location.href || '';
                              var clone = document.body ? document.body.cloneNode(true) : null;
                              if (clone) {
                                var rm = clone.querySelectorAll('script,style,noscript,svg,iframe');
                                for (var i = 0; i < rm.length; i++) rm[i].remove();
                              }
                              var text = (clone ? (clone.innerText || clone.textContent || '') : '')
                                .replace(/\s+/g, ' ').trim().slice(0, $safeMaxChars);
                              return JSON.stringify({ ok: true, title: title.slice(0, 180), finalUrl: url, content: text });
                            })();
                        """.trimIndent()
                    }
                    webView.evaluateJavascript(opJs) { rawJson ->
                        runCatching {
                            val unquoted = if (rawJson != null && rawJson.startsWith("\"")) {
                                JSONObject("{\"v\":$rawJson}").optString("v", "")
                            } else {
                                rawJson.orEmpty()
                            }
                            val parsed = JSONObject(unquoted)
                            val curUrl = parsed.optString("finalUrl", session.currentUrl)
                            if (curUrl.isNotBlank()) session.currentUrl = curUrl
                            val blocker = detectBlocker(curUrl, parsed.optString("title", ""), parsed.optString("content", ""))
                            if (blocker.blocked) {
                                val ticket = requestHumanTakeover(curUrl.ifBlank { targetUrl }, blocker.reason, blocker.kind, 0L)
                                parsed.put("needsHumanTakeover", true)
                                parsed.put("blockerKind", blocker.kind)
                                parsed.put("blockerReason", blocker.reason)
                                parsed.put("takeover", ticket.json())
                            }
                            parsed.put("sessionId", sid).put("action", cleanAction)
                            resultRef.set(parsed)
                        }.onFailure { err ->
                            resultRef.set(JSONObject().put("ok", false).put("error", "共享浏览器执行失败：${err.message}"))
                        }
                        latch.countDown()
                    }
                }

                if (targetUrl.isNotBlank() && targetUrl != session.currentUrl) {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    WhaleSiteVault.cookieForUrl(app, targetUrl)?.let { cookieStr ->
                        cookieStr.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
                            cm.setCookie(targetUrl, pair)
                        }
                        cm.flush()
                    }
                    val ran = AtomicBoolean(false)
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            session.currentUrl = url ?: targetUrl
                            if (ran.compareAndSet(false, true)) {
                                mainHandler.postDelayed({ runDomOp() }, safeWait)
                            }
                        }
                    }
                    mainHandler.postDelayed({
                        if (ran.compareAndSet(false, true)) runDomOp()
                    }, safeWait + 8_000L)
                    webView.loadUrl(targetUrl)
                } else {
                    runDomOp()
                }
            } catch (e: Exception) {
                resultRef.set(JSONObject().put("ok", false).put("error", "共享浏览器异常：${e.message}"))
                latch.countDown()
            }
        }

        if (!latch.await(safeWait + 12_000L, TimeUnit.MILLISECONDS)) {
            return JSONObject().put("ok", false).put("error", "共享浏览器操作超时（action=$cleanAction）")
        }
        return resultRef.get() ?: JSONObject().put("ok", false).put("error", "共享浏览器未返回结果")
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun renderAndExtract(
        context: Context,
        rawUrl: String,
        waitMs: Long = 2600L,
        maxChars: Int = 6000,
    ): JSONObject {
        val app = context.applicationContext
        val uri = WhaleWebFetcher.validatePublicUrl(rawUrl)
        val targetUrl = uri.toString()
        val safeWait = waitMs.coerceIn(1000L, 8000L)
        val safeMaxChars = maxChars.coerceIn(500, 12_000)

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return JSONObject().put("ok", false).put("error", "WebView 渲染工具必须在后台线程调用")
        }

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<JSONObject>()
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val webViewRef = AtomicReference<WebView?>()

        mainHandler.post {
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                WhaleSiteVault.cookieForUrl(app, targetUrl)?.let { cookieStr ->
                    cookieStr.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
                        cm.setCookie(targetUrl, pair)
                    }
                    cm.flush()
                }

                val webView = WebView(app).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkImage = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.userAgentString = DESKTOP_UA
                    layout(0, 0, 1080, 1920)
                }
                webViewRef.set(webView)

                fun extractNow() {
                    if (!finished.compareAndSet(false, true)) return
                    val js = """
                        (function() {
                          try {
                            var title = (document.title || '').trim();
                            var url = location.href || '';
                            var clone = document.body ? document.body.cloneNode(true) : null;
                            if (clone) {
                              var rm = clone.querySelectorAll('script,style,noscript,svg,iframe');
                              for (var i = 0; i < rm.length; i++) rm[i].remove();
                            }
                            var text = (clone ? (clone.innerText || clone.textContent || '') : '')
                              .replace(/\s+/g, ' ').trim().slice(0, $safeMaxChars);
                            var links = [];
                            var anchors = document.querySelectorAll('a[href]');
                            var seen = {};
                            for (var j = 0; j < anchors.length && links.length < 18; j++) {
                              var a = anchors[j];
                              var href = a.href || '';
                              var t = (a.innerText || a.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
                              if (href.indexOf('http') === 0 && t.length >= 4 && !seen[href]) {
                                seen[href] = 1;
                                links.push({ title: t.slice(0, 90), url: href });
                              }
                            }
                            return JSON.stringify({ ok: true, title: title.slice(0, 180), finalUrl: url, content: text, links: links });
                          } catch (e) {
                            return JSON.stringify({ ok: false, error: String(e) });
                          }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js) { rawJson ->
                        runCatching {
                            val unquoted = if (rawJson != null && rawJson.startsWith("\"")) {
                                JSONObject("{\"v\":$rawJson}").optString("v", "")
                            } else {
                                rawJson.orEmpty()
                            }
                            val parsed = JSONObject(unquoted)
                            val blocker = detectBlocker(
                                parsed.optString("finalUrl", targetUrl),
                                parsed.optString("title", ""),
                                parsed.optString("content", ""),
                            )
                            if (blocker.blocked) {
                                val ticket = requestHumanTakeover(
                                    url = parsed.optString("finalUrl", targetUrl),
                                    reason = blocker.reason,
                                    kind = blocker.kind,
                                    waitTimeoutMs = 0L,
                                )
                                parsed.put("needsHumanTakeover", true)
                                parsed.put("blockerKind", blocker.kind)
                                parsed.put("blockerReason", blocker.reason)
                                parsed.put("takeover", ticket.json())
                            }
                            resultRef.set(parsed)
                        }.onFailure { err ->
                            resultRef.set(JSONObject().put("ok", false).put("error", "解析页面渲染结果失败：${err.message}"))
                        }
                        runCatching {
                            webView.stopLoading()
                            webView.destroy()
                        }
                        webViewRef.set(null)
                        latch.countDown()
                    }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        mainHandler.postDelayed({ extractNow() }, safeWait)
                    }
                }

                // 兜底硬超时，防止页面一直卡 loading
                mainHandler.postDelayed({ extractNow() }, safeWait + 9_000L)
                webView.loadUrl(targetUrl)
            } catch (e: Exception) {
                resultRef.set(JSONObject().put("ok", false).put("error", "启动离屏浏览器失败：${e.message}"))
                latch.countDown()
            }
        }

        val completed = latch.await(safeWait + 12_000L, TimeUnit.MILLISECONDS)
        if (!completed) {
            mainHandler.post {
                runCatching {
                    webViewRef.getAndSet(null)?.let {
                        it.stopLoading()
                        it.destroy()
                    }
                }
            }
            return JSONObject().put("ok", false).put("error", "离屏浏览器渲染超时：$targetUrl")
        }

        val out = resultRef.get() ?: JSONObject().put("ok", false).put("error", "未获取到页面渲染内容")
        if (!out.has("links")) out.put("links", JSONArray())
        return out
    }
}
