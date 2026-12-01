package io.deepseekharness.mobile.companion

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.net.URLEncoder

/**
 * 纯本地 Android Intent / Deep Link 一步直达路由器（0 费用、0 桌面翻页点击）。
 *
 * 借鉴 ACL 2026 MobileWorld 的「混合路由（GUI + 系统/Deep Link 直达）」思路：
 * 能通过系统 Intent 或主流国产 App URI Scheme 直达的页面，直接一步打开，
 * 跳过脆弱的桌面翻页与多步搜索点击。
 */
internal object WhalePhoneDeepLinkRouter {

    data class RouteSpec(
        val id: String,
        val title: String,
        val action: String,
        val uri: String? = null,
        val packageName: String? = null,
    )

    data class LaunchOutcome(
        val ok: Boolean,
        val target: String,
        val detail: String,
    )

    private fun encode(raw: String): String =
        runCatching { URLEncoder.encode(raw.trim(), "UTF-8") }.getOrDefault(raw.trim())

    /**
     * 纯 JVM 可测试的路由解析函数：根据目标别名与可选关键词生成安全的 Android Intent 规范。
     * 严禁自动拨号（仅 `ACTION_DIAL` 填入号码）及任何支付/转账 Scheme。
     */
    internal fun resolveRoute(target: String, query: String = ""): RouteSpec? {
        val key = target.trim().lowercase()
        val q = query.trim()
        return when (key) {
            "wifi", "wlan" -> RouteSpec("wifi", "系统 Wi-Fi 设置", Settings.ACTION_WIFI_SETTINGS)
            "bluetooth", "bt" -> RouteSpec("bluetooth", "系统蓝牙设置", Settings.ACTION_BLUETOOTH_SETTINGS)
            "display", "brightness" -> RouteSpec("display", "系统显示与亮度设置", Settings.ACTION_DISPLAY_SETTINGS)
            "sound", "volume" -> RouteSpec("sound", "系统声音与振动设置", Settings.ACTION_SOUND_SETTINGS)
            "battery" -> RouteSpec("battery", "系统电池与省电设置", Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "accessibility" -> RouteSpec("accessibility", "系统无障碍设置", Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "apps", "app_settings" -> RouteSpec("apps", "系统应用管理", Settings.ACTION_APPLICATION_SETTINGS)
            "location", "gps" -> RouteSpec("location", "系统定位设置", Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "settings" -> RouteSpec("settings", "系统设置主页", Settings.ACTION_SETTINGS)

            "amap_search", "gaode_search" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "amap_search",
                    title = "高德地图搜索「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "androidamap://poi?sourceApplication=whale&keywords=${encode(q)}&dev=0",
                    packageName = "com.autonavi.minimap",
                )
            }
            "amap_nav", "gaode_nav" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "amap_nav",
                    title = "高德地图路线规划「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "androidamap://route/plan/?sourceApplication=whale&dname=${encode(q)}&dev=0&t=0",
                    packageName = "com.autonavi.minimap",
                )
            }
            "taobao_search" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "taobao_search",
                    title = "淘宝搜索「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "taobao://s.taobao.com/search?q=${encode(q)}",
                    packageName = "com.taobao.taobao",
                )
            }
            "meituan_search" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "meituan_search",
                    title = "美团搜索「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "imeituan://www.meituan.com/search?q=${encode(q)}",
                    packageName = "com.sankuai.meituan",
                )
            }
            "bilibili_search", "bili_search" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "bilibili_search",
                    title = "B站搜索「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "bilibili://search?keyword=${encode(q)}",
                    packageName = "tv.danmaku.bili",
                )
            }
            "xhs_search", "xiaohongshu_search" -> {
                if (q.isEmpty()) return null
                RouteSpec(
                    id = "xhs_search",
                    title = "小红书搜索「$q」",
                    action = Intent.ACTION_VIEW,
                    uri = "xhsdiscover://search/result?keyword=${encode(q)}",
                    packageName = "com.xingin.xhs",
                )
            }
            "dial" -> {
                val digits = q.filter { it.isDigit() || it == '+' || it == '-' }
                if (digits.isEmpty()) return null
                RouteSpec("dial", "打开拨号盘（不自动拨出）", Intent.ACTION_DIAL, uri = "tel:$digits")
            }
            "url", "browser" -> {
                if (!q.startsWith("http://", ignoreCase = true) && !q.startsWith("https://", ignoreCase = true)) {
                    return null
                }
                RouteSpec("browser", "系统浏览器打开网页", Intent.ACTION_VIEW, uri = q)
            }
            else -> null
        }
    }

    fun supportedTargetsSummary(): String =
        "wifi / bluetooth / display / sound / battery / accessibility / apps / location / settings / amap_search / amap_nav / taobao_search / meituan_search / bilibili_search / xhs_search / dial / browser"

    fun launch(context: Context, target: String, query: String = ""): LaunchOutcome {
        val km = runCatching { context.applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager }.getOrNull()
        if (km?.isKeyguardLocked == true) {
            return LaunchOutcome(false, target, "设备当前处于锁屏状态，已拒绝自动跳转应用")
        }
        val spec = resolveRoute(target, query)
            ?: return LaunchOutcome(
                ok = false,
                target = target,
                detail = "不支持的直达目标或缺少必要关键词 query。支持：${supportedTargetsSummary()}",
            )
        return runCatching {
            val intent = Intent(spec.action).apply {
                spec.uri?.let { data = Uri.parse(it) }
                spec.packageName?.let { setPackage(it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.applicationContext.startActivity(intent)
            LaunchOutcome(true, spec.id, "已一步直达：${spec.title}")
        }.getOrElse { err ->
            LaunchOutcome(
                ok = false,
                target = spec.id,
                detail = "直达「${spec.title}」失败（可能未安装对应应用或系统拦截）：${err.message ?: err.javaClass.simpleName}",
            )
        }
    }
}
