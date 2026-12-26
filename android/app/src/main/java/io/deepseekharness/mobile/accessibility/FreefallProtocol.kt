/*
 * Android adaptation of Freefall instant.py and commands.py, revision 67d3757.
 * Copyright (c) 2026 Freefall contributors. MIT, see legal/licenses/freefall-LICENSE.txt.
 * Only semantic actions on a reviewed foreground Android window are supported.
 */
package io.deepseekharness.mobile.accessibility

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

internal object FreefallProtocol {
    const val REPEAT_MS = 15_000L
    const val REVIEW_MS = 15_000L
    const val PAGE_FRACTION = 0.85f
    private const val NOTCH_PX = 120f
    const val MAX_COMMAND = 160
    const val MAX_VISIBLE = 96
    const val MAX_SHARED = 24

    enum class Mode { GUIDE, ASSIST }
    data class Window(val app: String, val id: Int, val display: Int = 0)
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val valid get() = left >= 0 && top >= 0 && width > 0 && height > 0
    }
    data class Target(
        val ref: Int, val label: String, val box: Box, val path: List<Int>,
        val canPress: Boolean, val shareable: Boolean,
    )
    data class ScrollArea(val path: List<Int>, val box: Box, val down: Int, val up: Int)
    data class Frame(
        val window: Window, val version: String, val targets: List<Target>,
        val scroll: ScrollArea? = null, val admission: Long = 0,
        val practiceBlocked: Boolean = false,
        // Present only after a complete, guarded native scan. Never supplied by the model.
        val controlVersion: String = "",
    )
    /** A time label changing elsewhere is not evidence that the requested list moved. */
    fun moved(before: Frame, after: Frame, action: Resolution): Boolean {
        if (before.window != after.window || before.admission != after.admission) return false
        if (action is Resolution.Review) {
            if (before.controlVersion.isEmpty()) return before.version != after.version
            // A banner can change between the review and dispatch. It is not proof of a click.
            return after.controlVersion.isNotEmpty() && before.controlVersion != after.controlVersion
        }
        if (action !is Resolution.Move) return false
        val area = action.area
        fun within(frame: Frame) = frame.targets.asSequence()
            .filter { it.path.take(area.path.size) == area.path && it.box.top < area.box.bottom &&
                it.box.bottom > area.box.top && it.box.left < area.box.right && it.box.right > area.box.left }
            .map { (if (it.canPress) it.label else PageContinuity.passive(it.label)) to it.box }.toList()
        val old = within(before)
        val fresh = within(after)
        return fresh.isNotEmpty() && old != fresh
    }

    data class LastScroll(val window: Window, val path: List<Int>, val at: Long, val pages: Float)

    sealed interface Intent {
        data object Stop : Intent
        data object Clear : Intent
        data class Scroll(val pages: Float) : Intent
        data class Notches(val count: Int) : Intent
        data class Find(val label: String, val click: Boolean) : Intent
        data class Element(val ref: Int, val click: Boolean) : Intent
        data class Repeat(val scale: Float) : Intent
    }

    sealed interface Resolution {
        data class Point(val target: Target) : Resolution
        data class Review(val target: Target) : Resolution
        data class Move(val area: ScrollArea, val pages: Float, val action: Int) : Resolution
        data class Blocked(val reason: Reason) : Resolution
    }

    enum class Reason { NO_MATCH, AMBIGUOUS, GUIDE_ONLY, NO_SCROLL, NO_REPEAT, NOT_ALLOWED, STALE, PARTIAL_UNSUPPORTED }

    private val lead = Regex("^(?:(?:please|can you|could you)\\s+|(?:hey )?(?:freefall|whale)[, ]+|小鲸[，, ]*|请(?:你)?|麻烦(?:你)?|帮我)+", RegexOption.IGNORE_CASE)
    private val tail = Regex("""\s+please$""", RegexOption.IGNORE_CASE)
    private val scroll = Regex("""(?:往|向)?([上下])(?:滚(?:动)?|滑(?:动)?|翻|划)(?:动)?(一页|一屏|一下|一点点?|半页|半屏)?|(?:scroll|move|go)\s+(up|down)(?:\s+(?:by\s+)?(a page|one page|half a page|a little|a bit))?""")
    private val page = Regex("""(?:scroll|move|go)\s+(up|down)\s+(?:by\s+)?(half(?: of)? a|a|one|1)(?: (?:full|whole|entire))? (?:page|screen)""")
    private val notches = Regex("""scroll (up|down) (?:by )?(\d{1,2}) (?:times|notches|steps|lines)""")
    private val find = Regex("""(指出|指给我看|标出|圈出|高亮|找一下|找找|找到|点一下|点开|点击|打开|按下|点|找|point(?: (?:to|at))?\s+|highlight\s+|find\s+|tap\s+|click\s+|press\s+|open\s+)\s*(.{1,60})""")
    private val mixed = Regex("""[,，;；。?!？！:\n\r]|然后|并且|同时|接着|之后|以后|再(?:帮我|点|按|打|搜|滑|翻|发|跳)|如果|不要|别点|\b(and|then|after|until|before|with|if|also)\b""")
    private val wire = Regex("""(point|press|click) #([1-9]\d{0,2})(?: "([^"\\\p{Cc}]{1,40})")?""")
    private val whitespace = Regex("""[\s\u3000\u200b-\u200f\u2060\ufeff]+""")
    private val controls = Regex("""[\p{Cc}\p{Cf}]""")

    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(whitespace, "").lowercase(Locale.ROOT)

    /** Only one whole local command. "Open" refers to a visible control, never a URL or package. */
    fun parse(raw: String): Intent? {
        if (raw.length > MAX_COMMAND || controls.containsMatchIn(raw)) return null
        val value = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()
            .trimEnd('.', '!', '?', '。').replace(lead, "").replace(tail, "").trim().lowercase(Locale.ROOT)
        when (value) {
            "停止", "退出", "结束随行", "停止随行", "stop", "exit", "quit" -> return Intent.Stop
            "取消", "清除", "收起", "clear", "cancel", "dismiss" -> return Intent.Clear
            "again", "once more", "one more time", "keep scrolling", "scroll more", "再来一次", "再翻一次", "继续翻", "再来", "再翻一页" -> return Intent.Repeat(1f)
            "a little more", "a bit more", "再多一点", "再来一点", "再滚一点" -> return Intent.Repeat(.5f)
            "下一页", "翻页", "下页", "page down", "next page" -> return Intent.Scroll(1f)
            "上一页", "上页", "page up", "previous page" -> return Intent.Scroll(-1f)
        }
        page.matchEntire(value)?.groupValues?.let { parts ->
            val sign = if (parts[1] == "down") 1f else -1f
            return Intent.Scroll(sign * if (parts[2].startsWith("half")) .5f else 1f)
        }
        notches.matchEntire(value)?.groupValues?.let { parts ->
            val count = parts[2].toIntOrNull()?.takeIf { it in 1..30 } ?: return null
            return Intent.Notches(if (parts[1] == "down") count else -count)
        }
        scroll.matchEntire(value)?.groupValues?.let { groups ->
            val direction = if (groups[1] == "下" || groups[3] == "down") 1f else -1f
            val half = groups[2] in setOf("半页","半屏","一点","一点点") || groups[4] in setOf("half a page","a little","a bit")
            return Intent.Scroll(direction * if (half) .5f else 1f)
        }
        element(value)?.let { return it }
        val groups = find.matchEntire(value)?.groupValues ?: return null
        val label = groups[2].trim().removeSurrounding("“","”").removeSurrounding("「","」").removeSurrounding("\"")
        if (label.isBlank() || mixed.containsMatchIn(label) || label.startsWith('#') || controls.containsMatchIn(label)) return null
        val click = groups[1].trim() in setOf("点击","点开","点一下","点","打开","按下","open","press","tap","click")
        return Intent.Find(label, click)
    }

    /** Parse the entire message. No multiple lines, arbitrary verbs or trailing actions. */
    fun element(line: String): Intent.Element? {
        val groups = wire.matchEntire(line)?.groupValues ?: return null
        val ref = groups[2].toIntOrNull()?.takeIf { it in 1..MAX_VISIBLE } ?: return null
        if (groups[1] != "point" && groups[3].isNotEmpty()) return null
        return Intent.Element(ref, groups[1] != "point")
    }

    // Match compound controls (btnDial, payNow) as well as split or obscured actions.
    // A dialog or a border is not an action. Keep scanning the rest of the label and ID.
    private val uiNoun = Regex("""(?i)(?<![a-z])(?:dialogs?|borders?)(?![a-z])""")
    private val irreversible = Regex(
        "发送|发出|发帖|发布|转发|分享|提交|确认|确定|删除|清空|移除|注销|同意|允许|授权|支付|付款|购买|下单|续费|订阅|安装|卸载|登录|注册|绑定|退出|关机|重启|格式化|重置|呼叫|拨号|接听|录制|录音|上传|下载|保存|交易|转账|清除|取消订单|充值|解锁|启用|密钥|口令|密码|" +
            "send|publish|forward|share|confirm|submit|accept|delete|erase|remove|clear|allow|grant|agree|approve|pay|payment|order|buy|purchase|subscribe|install|login|signin|signup|signout|logout|reboot|reset|call|dial|record|upload|download|save|transfer|unlock|apikey|password|checkout",
    )
    private val protected = Regex(
        """\d{4,}|[@:/\\¥￥$]|https?|[a-z0-9_-]+\.[a-z][a-z]+|邮箱|地址|姓名|电话|私信|聊天|私密|账号|账户|token|secret|key=|sk-|验证码|账户|支付""",
        RegexOption.IGNORE_CASE,
    )

    private val opaqueToken = Regex("""[a-zA-Z0-9_-]{18,}""")
    private val contactNumber = Regex("""(?:\d[\s\-().　]*){6,}""")

    fun safeToPress(label: String): Boolean {
        val normalized = normalize(label)
        if (normalized.isBlank() || controls.containsMatchIn(label) ||
            AccessibilityAutomationPolicy.containsSensitiveText(label) ||
            (label != normalized && AccessibilityAutomationPolicy.containsSensitiveText(normalized))) return false
        if (!irreversible.containsMatchIn(normalized)) return true
        // Only mask whole lexical units in the original spelling. Never mask an assembled "d i a l".
        return uiNoun.containsMatchIn(label) && !irreversible.containsMatchIn(normalize(uiNoun.replace(label, "#")))
    }

    fun sharable(text: String, max: Int = 24): Boolean =
        text.isNotBlank() && text.length <= max && safeToPress(text) && publicText(text)

    /** Only for a single validated English headword on a reviewed study card. */
    fun publicText(text: String): Boolean =
            !protected.containsMatchIn(normalize(text)) && !protected.containsMatchIn(text) &&
            !opaqueToken.containsMatchIn(text) && !contactNumber.containsMatchIn(text)

    fun resolve(
        frame: Frame, intent: Intent, mode: Mode, last: LastScroll?, now: Long,
        partialSupported: Boolean,
    ): Resolution {
        if (intent is Intent.Scroll || intent is Intent.Repeat || intent is Intent.Notches) {
            if (mode != Mode.ASSIST) return Resolution.Blocked(Reason.GUIDE_ONLY)
            val area = frame.scroll ?: return Resolution.Blocked(Reason.NO_SCROLL)
            val pages = when (intent) {
                is Intent.Scroll -> intent.pages
                is Intent.Notches -> intent.count * NOTCH_PX / (PAGE_FRACTION * area.box.height)
                is Intent.Repeat -> {
                    if (last == null || last.window != frame.window || last.path != area.path ||
                        now - last.at !in 0..REPEAT_MS) return Resolution.Blocked(Reason.NO_REPEAT)
                    last.pages * intent.scale
                }
                else -> return Resolution.Blocked(Reason.NOT_ALLOWED)
            }
            val amount = kotlin.math.abs(pages)
            if (amount !in 0.125f..1f || !area.box.valid) return Resolution.Blocked(Reason.NO_SCROLL)
            if (amount < 1f && !partialSupported) return Resolution.Blocked(Reason.PARTIAL_UNSUPPORTED)
            val action = if (pages > 0f) area.down else area.up
            if (action <= 0) return Resolution.Blocked(Reason.NO_SCROLL)
            return Resolution.Move(area, pages, action)
        }
        val target: Target
        val click: Boolean
        when (intent) {
            is Intent.Find -> {
                val query = normalize(intent.label)
                if (query.isEmpty()) return Resolution.Blocked(Reason.NO_MATCH)
                val exact = frame.targets.filter { normalize(it.label) == query }
                val matches = if (exact.isNotEmpty() || intent.click || query.length < 2) exact
                    else frame.targets.filter { normalize(it.label).contains(query) }
                if (matches.isEmpty()) return Resolution.Blocked(Reason.NO_MATCH)
                target = matches.singleOrNull() ?: return Resolution.Blocked(Reason.AMBIGUOUS)
                click = intent.click
            }
            is Intent.Element -> {
                target = frame.targets.singleOrNull { it.ref == intent.ref } ?: return Resolution.Blocked(Reason.NO_MATCH)
                click = intent.click
            }
            else -> return Resolution.Blocked(Reason.NOT_ALLOWED)
        }
        if (!target.box.valid || !safeToPress(target.label) || (click && !sharable(target.label, 60))) return Resolution.Blocked(Reason.NOT_ALLOWED)
        if (!click || mode == Mode.GUIDE) return Resolution.Point(target)
        if (!target.canPress) return Resolution.Blocked(Reason.NOT_ALLOWED)
        return Resolution.Review(target)
    }

    data class Proposal(val frame: Frame, val target: Target, val started: Long, val userReviewed: Boolean = false) {
        /** Re-read a reviewed control without inheriting the old numeric ref or extending its lifetime. */
        fun refresh(current: Frame, mode: Mode, now: Long): Proposal? {
            if (!valid(frame, mode, now)) return null
            if (current == frame) return this
            if (frame.window != current.window || frame.admission != current.admission ||
                frame.controlVersion.isEmpty() || frame.controlVersion != current.controlVersion ||
                frame.scroll != current.scroll || frame.practiceBlocked != current.practiceBlocked) return null
            val intent = Intent.Find(target.label, true)
            val live = resolve(current, intent, mode, null, now, false) as? Resolution.Review ?: return null
            if (live.target.copy(ref = target.ref) != target ||
                frame.targets.count { normalize(it.label) == normalize(target.label) } != 1) return null
            return copy(frame = current, target = live.target)
        }

        fun valid(current: Frame, mode: Mode, now: Long) =
            mode == Mode.ASSIST && now - started in 0..REVIEW_MS && current == frame &&
                target.canPress && target in current.targets && sharable(target.label, 60)
    }

    /** The preview is the exact payload. Only short eligible control labels, never the tree or screenshot. */
    data class Share(val payload: String, val allowed: Set<Int>) {
        fun point(line: String): Intent.Element? = element(line.trim())?.takeIf { !it.click && it.ref in allowed }
    }

    fun share(frame: Frame, question: String): Share? {
        if (!sharable(question, MAX_COMMAND)) return null
        val labels = frame.targets.filter {
            it.ref in 1..MAX_VISIBLE && it.box.valid && it.shareable && it.canPress && sharable(it.label)
        }
            .take(MAX_SHARED)
        if (labels.isEmpty() || labels.distinctBy { it.ref }.size != labels.size) return null
        val data = JSONObject().put("goal", question.trim()).put("controls", JSONArray(labels.map {
            JSONObject().put("ref", it.ref).put("label", it.label)
        }))
        return Share(data.toString(), labels.mapTo(mutableSetOf()) { it.ref })
    }
}
