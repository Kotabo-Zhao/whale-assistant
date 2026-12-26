package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Intent
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Mode
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target

/** Shortcuts for local user gestures. A model response or an element number is never a shortcut. */
internal object GuideNavigation {
    private val label = Regex("""[\p{L}\p{N}][\p{L}\p{N} _·+-]{0,31}""")

    /** A plain label defaults to highlighting. Even in quick mode, only an
     * explicit tap request can press it. Preserve navigation and study commands. */
    fun plainLabel(raw: String): String? {
        val text = raw.trim()
        if (!label.matches(text) || FreefallProtocol.parse(text) != null || Vocabulary.requested(text) ||
            !FreefallProtocol.sharable(text, 32)) return null
        val intent = FreefallProtocol.parse("find 「$text」") as? Intent.Find ?: return null
        return text.takeIf { !intent.click }
    }

    fun editorCommand(text: String): String =
        plainLabel(text)?.let { "find 「$it」" } ?: text.trim()

    // Exact navigation labels across applications. Other allowed taps keep their preview.
    private val destinations = setOf(
        "搜索", "查找", "首页", "目录", "分类", "筛选", "排序", "更多", "菜单", "设置", "帮助", "详情",
        "search", "find", "home", "contents", "categories", "filter", "sort", "more", "menu", "settings", "help", "details",
    )

    fun direct(frame: Frame, intent: Intent, target: Target, mode: Mode): Boolean {
        if (mode != Mode.ASSIST || intent !is Intent.Find || !intent.click ||
            frame.controlVersion.isEmpty() || frame.practiceBlocked || !target.canPress ||
            !target.shareable || !target.box.valid || !FreefallProtocol.sharable(target.label)) return false
        val label = FreefallProtocol.normalize(target.label)
        return label in destinations && label == FreefallProtocol.normalize(intent.label) &&
            frame.targets.singleOrNull { FreefallProtocol.normalize(it.label) == label } == target
    }

    /** Describe disjoint rows or columns using positions. Boxes never become tap coordinates. */
    data class Options(val targets: List<Target>, val horizontal: Boolean)

    fun choices(frame: Frame, intent: Intent): Options? {
        if (intent !is Intent.Find || frame.controlVersion.isEmpty()) return null
        val label = FreefallProtocol.normalize(intent.label)
        val same = frame.targets.filter { FreefallProtocol.normalize(it.label) == label }
        if (same.size !in 2..4 || same.distinctBy { it.path }.size != same.size ||
            same.any { !it.box.valid || !FreefallProtocol.sharable(it.label, 60) }) return null
        val rows = same.sortedBy { it.box.top }
        if (rows.zipWithNext().all { (a, b) -> a.box.bottom <= b.box.top }) return Options(rows, false)
        val columns = same.sortedBy { it.box.left }
        if (columns.zipWithNext().all { (a, b) -> a.box.right <= b.box.left }) return Options(columns, true)
        return null
    }
}
