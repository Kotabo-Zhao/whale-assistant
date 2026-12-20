package io.deepseekharness.mobile

/**
 * 仅供可调试包上的模拟器冒烟使用：正式启动不会带这个 extra，release 包即使带了也忽略。
 *
 * 网页里的引导按钮经常进不了 uiautomator 树（英文案是 “Skip setup”，脚本按坐标也点不中）。
 * 冒烟在启动 Intent 里请求跳过引导后，这里把本机的引导标记写成「已完成」，
 * 并在无障碍树上留下 `whale-page:*`，让脚本能确认当前是聊天页还是「我的」。
 */
internal object SmokeOnboarding {
    const val EXTRA_SKIP_ONBOARDING = "io.deepseekharness.mobile.extra.SKIP_ONBOARDING"
    /** 只接受 `chat` 或 `account`。其它值一律当成聊天页，避免把启动参数拼进脚本。 */
    const val EXTRA_SMOKE_PAGE = "io.deepseekharness.mobile.extra.SMOKE_PAGE"
    const val ONBOARDING_STORAGE_KEY = "dsh-mobile-onboarding-v1"

    const val PAGE_PENDING = "pending"
    const val PAGE_ONBOARDING = "onboarding"
    const val PAGE_CHAT = "chat"
    const val PAGE_ACCOUNT = "account"
    const val PAGE_OTHER = "other"

    const val MARKER_CHAT = "whale-page:chat"
    const val MARKER_ACCOUNT = "whale-page:account"

    fun shouldApply(debuggable: Boolean, skipRequested: Boolean): Boolean = debuggable && skipRequested

    fun normalizePage(raw: String?): String = if (raw == PAGE_ACCOUNT) PAGE_ACCOUNT else PAGE_CHAT

    /**
     * 写入引导完成标记。引导层还在就刷新一次，让首屏按已完成的标记重绘。
     * 「我的」页和聊天页会同时留在文档里（聊天只是隐藏），所以先认设置页。
     *
     * 请求「我的」时直接点底栏按钮。无障碍树报出的 “Account” 中心点会落在系统手势条里，
     * `input tap` 到不了按钮；点不到按钮时再走外壳已经在用的 `dsh-native-tab`。
     */
    fun probeScript(requestedPage: String = PAGE_CHAT): String {
        val open = if (normalizePage(requestedPage) == PAGE_ACCOUNT) OPEN_ACCOUNT_JS else OPEN_CHAT_JS
        return """
            (function(){
              try { localStorage.setItem('$ONBOARDING_STORAGE_KEY','1'); }
              catch (e) { return '$PAGE_PENDING'; }
              if (document.querySelector('.onboarding-dialog')) { location.reload(); return '$PAGE_ONBOARDING'; }
              $open
              if (document.querySelector('.account-workspace, .tide-me')) return '$PAGE_ACCOUNT';
              if (document.querySelector('.whale-chat-screen')) return '$PAGE_CHAT';
              return '$PAGE_OTHER';
            })()
        """.trimIndent()
    }

    /** 只点底栏上的「我的 / Account」。点不中才派发外壳已有的设置页事件。 */
    private const val OPEN_ACCOUNT_JS =
        "if (!document.querySelector('.account-workspace, .tide-me')) {" +
            "var opened=false; var buttons=document.querySelectorAll('button.bottom-navigation-item');" +
            "for (var i=0;i<buttons.length;i++) {" +
            "var label=((buttons[i].getAttribute('aria-label')||'')+' '+(buttons[i].textContent||'')).toLowerCase();" +
            "if (label.indexOf('我的')>=0 || label.indexOf('account')>=0) { buttons[i].click(); opened=true; break; }" +
            "}" +
            "if (!opened) window.dispatchEvent(new CustomEvent('dsh-native-tab',{detail:'settings'}));" +
            "}"

    /** 从「我的」回到对话时点底栏，不另开导航入口。 */
    private const val OPEN_CHAT_JS =
        "if (document.querySelector('.account-workspace, .tide-home')) {" +
            "var opened=false; var buttons=document.querySelectorAll('button.bottom-navigation-item');" +
            "for (var i=0;i<buttons.length;i++) {" +
            "var label=((buttons[i].getAttribute('aria-label')||'')+' '+(buttons[i].textContent||'')).toLowerCase();" +
            "if (label.indexOf('对话')>=0 || label.indexOf('conversation')>=0) { buttons[i].click(); opened=true; break; }" +
            "}" +
            "if (!opened) window.dispatchEvent(new CustomEvent('dsh-native-tab',{detail:'conversation'}));" +
            "}"

    fun parseProbe(raw: String?): String {
        val value = raw?.trim()?.removeSurrounding("\"") ?: return PAGE_PENDING
        return if (value in KNOWN_PAGES) value else PAGE_PENDING
    }

    fun contentMarker(page: String): String = when (page) {
        PAGE_CHAT -> MARKER_CHAT
        PAGE_ACCOUNT -> MARKER_ACCOUNT
        PAGE_ONBOARDING -> "whale-page:onboarding"
        PAGE_OTHER -> "whale-page:other"
        else -> "whale-page:pending"
    }

    private val KNOWN_PAGES = setOf(PAGE_PENDING, PAGE_ONBOARDING, PAGE_CHAT, PAGE_ACCOUNT, PAGE_OTHER)
}
