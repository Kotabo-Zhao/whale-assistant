package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 源自 Mobile-Agent-E (arXiv:2501.11733) 的「按 App 自进化 Tips + Shortcuts 持久化记忆」。
 *
 * - **Tips**：记录在特定 App（按包名隔离）中踩过的坑或高效操作经验（如弹窗关闭位置、输入框聚焦顺序）；
 * - **Shortcuts**：记录可复用的多步原子操作子程序摘要，下次进入同一 App 时注入动态上下文区（不破坏静态 KV 前缀），
 *   让手机操控越用越稳、越用越快。
 */
internal object WhaleMobileAppTipsStore {

    private const val PREFS = "whale_mobile_app_tips_v1"
    private const val MAX_TIPS_PER_APP = 6
    private const val MAX_SHORTCUTS_PER_APP = 4

    data class AppKnowledge(
        val packageName: String,
        val tips: List<String> = emptyList(),
        val shortcuts: List<Pair<String, String>> = emptyList(), // name -> stepsSummary
    ) {
        fun json(): JSONObject = JSONObject()
            .put("packageName", packageName)
            .put("tips", JSONArray(tips))
            .put(
                "shortcuts",
                JSONArray().apply {
                    shortcuts.forEach { (n, s) -> put(JSONObject().put("name", n).put("steps", s)) }
                },
            )
    }

    private val BUILTIN_APP_CARDS: Map<String, List<String>> = mapOf(
        "com.tencent.mm" to listOf(
            "微信底部四栏为微信/通讯录/发现/我；搜人或聊天记录优先点右上角放大镜或顶部搜索框。",
            "发送消息前先确认聊天标题与目标联系人一致；发语音/转账等敏感动作须由用户确认。",
        ),
        "com.taobao.taobao" to listOf(
            "淘宝首页顶部搜索栏常为复合容器，优先用 whale_phone_deep_link(target='taobao_search') 一步直达搜索结果。",
            "遇到领红包/升级弹窗先用 dismiss_popup 关闭再操作。",
        ),
        "com.sankuai.meituan" to listOf(
            "美团搜索商品或店铺优先用 whale_phone_deep_link(target='meituan_search') 直达，跳过首页弹窗与活动浮层。",
        ),
        "com.xingin.xhs" to listOf(
            "小红书搜攻略/笔记优先用 whale_phone_deep_link(target='xhs_search') 直达；底部加号为发布，右上方放大镜为搜索。",
        ),
        "com.ss.android.ugc.aweme" to listOf(
            "抖音主页为全屏视频流，右上角放大镜为搜索；切换下一条用向上滑动手势 swipe。",
        ),
        "com.autonavi.minimap" to listOf(
            "高德查地点或规划路线优先用 whale_phone_deep_link(target='amap_search' 或 'amap_nav') 一步直达。",
        ),
        "com.eg.android.AlipayGphone" to listOf(
            "支付宝仅允许浏览首页、查账单或公交卡等非支付页面；付款码、转账与密码界面严格交由用户本人操作。",
        ),
        "com.jingdong.app.mall" to listOf(
            "京东首页顶部搜索框可能嵌套在轮播下方，遇到开屏广告先执行 dismiss_popup。",
        ),
        "tv.danmaku.bili" to listOf(
            "B站搜视频或 UP 主优先用 whale_phone_deep_link(target='bilibili_search') 一步直达。",
        ),
        "com.android.settings" to listOf(
            "Wi-Fi/蓝牙/亮度/声音/电池/应用管理优先用 whale_phone_deep_link(target='wifi'|'bluetooth'|'display'|'sound'|'battery'|'apps') 一步直达。",
        ),
    )

    internal fun builtinTipsFor(packageName: String): List<String> =
        BUILTIN_APP_CARDS[packageName.trim()].orEmpty()

    internal fun formatCompactHint(knowledge: AppKnowledge): String {
        if (knowledge.tips.isEmpty() && knowledge.shortcuts.isEmpty()) return ""
        val parts = mutableListOf<String>()
        knowledge.tips.take(3).forEach { parts.add("· $it") }
        knowledge.shortcuts.take(2).forEach { (n, s) -> parts.add("· 快捷路径[$n]: $s") }
        return parts.joinToString("\n").take(320)
    }

    fun load(context: Context, packageName: String): AppKnowledge {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return AppKnowledge("")
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("pkg_$pkg", null)
        val stored = if (raw != null) parseJson(pkg, raw) else AppKnowledge(pkg)
        val mergedTips = (builtinTipsFor(pkg) + stored.tips).distinct().take(MAX_TIPS_PER_APP + 2)
        return stored.copy(tips = mergedTips)
    }

    internal fun parseJson(pkg: String, raw: String): AppKnowledge = runCatching {
        val o = JSONObject(raw)
        val tipsArr = o.optJSONArray("tips")
        val tips = mutableListOf<String>()
        if (tipsArr != null) {
            for (i in 0 until tipsArr.length()) tipsArr.optString(i).takeIf(String::isNotBlank)?.let(tips::add)
        }
        val scArr = o.optJSONArray("shortcuts")
        val shortcuts = mutableListOf<Pair<String, String>>()
        if (scArr != null) {
            for (i in 0 until scArr.length()) {
                val item = scArr.optJSONObject(i) ?: continue
                val n = item.optString("name").trim()
                val s = item.optString("steps").trim()
                if (n.isNotEmpty() && s.isNotEmpty()) shortcuts.add(n to s)
            }
        }
        AppKnowledge(pkg, tips, shortcuts)
    }.getOrElse { AppKnowledge(pkg) }

    internal fun mergeTip(cur: AppKnowledge, tip: String): AppKnowledge {
        val clean = tip.trim().take(120)
        if (clean.isEmpty()) return cur
        val list = cur.tips.toMutableList()
        if (list.any { it.equals(clean, ignoreCase = true) }) return cur
        list.add(clean)
        while (list.size > MAX_TIPS_PER_APP) list.removeAt(0)
        return cur.copy(tips = list)
    }

    internal fun mergeShortcut(cur: AppKnowledge, name: String, stepsSummary: String): AppKnowledge {
        val cleanName = name.trim().take(48)
        val cleanSteps = stepsSummary.trim().take(240)
        if (cleanName.isEmpty() || cleanSteps.isEmpty()) return cur
        val list = cur.shortcuts.filterNot { it.first.equals(cleanName, ignoreCase = true) }.toMutableList()
        list.add(cleanName to cleanSteps)
        while (list.size > MAX_SHORTCUTS_PER_APP) list.removeAt(0)
        return cur.copy(shortcuts = list)
    }

    fun recordTip(context: Context, packageName: String, tip: String): AppKnowledge {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return AppKnowledge("")
        val next = mergeTip(load(context, pkg), tip)
        save(context, next)
        return next
    }

    fun recordShortcut(context: Context, packageName: String, name: String, stepsSummary: String): AppKnowledge {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return AppKnowledge("")
        val next = mergeShortcut(load(context, pkg), name, stepsSummary)
        save(context, next)
        return next
    }

    fun buildDynamicPrompt(knowledge: AppKnowledge): String {
        if (knowledge.tips.isEmpty() && knowledge.shortcuts.isEmpty()) return ""
        return buildString {
            append("[当前应用自进化操作经验（").append(knowledge.packageName).append("）]\n")
            if (knowledge.tips.isNotEmpty()) {
                append("- 避坑 Tips：").append(knowledge.tips.takeLast(3).joinToString("；")).append("\n")
            }
            if (knowledge.shortcuts.isNotEmpty()) {
                append("- 可复用 Shortcuts：")
                append(knowledge.shortcuts.takeLast(2).joinToString("；") { "${it.first}（${it.second}）" })
            }
        }.trim()
    }

    private fun save(context: Context, knowledge: AppKnowledge) {
        if (knowledge.packageName.isBlank()) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("pkg_${knowledge.packageName}", knowledge.json().toString())
            .apply()
    }
}
