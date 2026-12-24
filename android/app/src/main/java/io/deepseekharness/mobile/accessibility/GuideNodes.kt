@file:Suppress("DEPRECATION")

package io.deepseekharness.mobile.accessibility

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Box
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Frame
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Resolution
import io.deepseekharness.mobile.accessibility.FreefallProtocol.ScrollArea
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Target
import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import java.security.MessageDigest
import kotlin.math.abs

/**
 * A frame never owns Android nodes. Only visible controls and a private, short-lived
 * revision leave this pass. Discard incomplete trees rather than approving partial scans.
 */
internal object GuideNodes {
    private const val MAX_NODES = 2048
    private const val MAX_DEPTH = 24
    private const val MAX_MS = 1_500L

    // Keep prefetch interruptible so a disappearing Compose node can return "unavailable"
    // and a queued Stop never has to wait for an entire subtree to load.
    internal fun root(window: android.view.accessibility.AccessibilityWindowInfo): AccessibilityNodeInfo? =
        if (Build.VERSION.SDK_INT >= 33) window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST)
        else window.root

    internal fun child(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? =
        if (Build.VERSION.SDK_INT >= 33) node.getChild(index, AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST)
        else node.getChild(index)

    // A single progress counter is display-only, never a second action or a price.
    private val progress = Regex("""([0-9]{1,3})\s*/\s*([0-9]{1,3})[\p{Zs}\t]*(?:组|题|词|页|课|项)""")
    internal fun progressLabel(value: String): Boolean {
        val parts = progress.matchEntire(value.trim())?.groupValues ?: return false
        return parts[1].toInt() in 0..parts[2].toInt() && parts[2].toInt() > 0
    }

    private val riskyClass = Regex("EditText|SeekBar|CheckBox|Switch|Toggle|RadioButton|Password|Keyguard", RegexOption.IGNORE_CASE)

    // Material navigation items often expose the same name on the clickable container
    // and its printed label. Accept one matching passive label and at most one icon only.
    private fun labelledGroup(node: AccessibilityNodeInfo, window: Window, rect: Rect,
                              label: String, refresh: Boolean): Boolean {
        var labels = 0
        var icons = 0
        var indicators = 0
        fun children(parent: AccessibilityNodeInfo, bounds: Rect, depth: Int): Boolean {
            if (depth > 3 || parent.childCount !in 1..2) return false
            for (i in 0 until parent.childCount) {
                val item = child(parent,i) ?: return false
                try {
                    if ((refresh && !item.refresh()) || item.windowId != window.id ||
                        item.packageName?.toString() != window.app || !item.isEnabled ||
                        item.isClickable || item.isLongClickable || item.isFocusable || item.isEditable ||
                        item.isCheckable || item.isPassword || item.isScrollable || !item.hintText.isNullOrEmpty() ||
                        !item.contentDescription.isNullOrEmpty() || item.actionList.any {
                            it.id == AccessibilityNodeInfo.ACTION_CLICK || it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK
                        }) return false
                    val id = item.viewIdResourceName.orEmpty()
                    if (id.isNotBlank() && !FreefallProtocol.safeToPress(id)) return false
                    val box = Rect().also(item::getBoundsInScreen)
                    if (box.isEmpty || !bounds.contains(box)) return false
                    val text = item.text.orEmptyText().trim()
                    // The selection highlight can be an invisible, empty sibling of the icon.
                    if (item.className.orEmptyText() == "android.view.View" && item.childCount == 0 &&
                        text.isEmpty() && ++indicators == 1) continue
                    if (!item.isVisibleToUser) return false
                    when (item.className.orEmptyText()) {
                        "android.widget.TextView" -> if (item.childCount != 0 || text != label || ++labels > 1) return false
                        "android.widget.ImageView" -> if (item.childCount != 0 || text.isNotEmpty() || ++icons > 1) return false
                        "android.widget.FrameLayout", "android.widget.LinearLayout", "android.view.ViewGroup" ->
                            if (text.isNotEmpty() || !children(item,box,depth+1)) return false
                        else -> return false
                    }
                } finally { item.recycle() }
            }
            return true
        }
        return children(node,rect,1) && labels == 1
    }

    /**
     * Lists often put the click on a small wrapper and the text on its only child. Require a
     * single, unbroken chain with one visible label. Never walk up to a row of sibling choices.
     * The identical check runs again on freshly acquired nodes just before dispatch.
     */
    internal fun pressLabel(
        node: AccessibilityNodeInfo, window: Window, parent: Rect? = null,
        depth: Int = 0, refresh: Boolean = false,
    ): String? {
        if (depth > 3 || (refresh && !node.refresh()) || node.windowId != window.id ||
            node.packageName?.toString() != window.app || !node.isVisibleToUser || !node.isEnabled ||
            node.isPassword || node.isEditable || node.isCheckable || node.isScrollable ||
            riskyClass.containsMatchIn(node.className.orEmptyText())) return null
        val clickable = node.isClickable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        if (parent == null && !clickable || parent != null && (node.isClickable || node.isLongClickable)) return null
        val rect = Rect().also(node::getBoundsInScreen)
        if (rect.isEmpty || parent != null && !parent.contains(rect)) return null
        val text = node.text.orEmptyText().trim()
        val description = node.contentDescription.orEmptyText().trim()
        if (!listOf(text, description, node.hintText.orEmptyText(), node.viewIdResourceName.orEmpty())
                .filter(String::isNotBlank).all(FreefallProtocol::safeToPress)) return null
        if (node.childCount == 0) {
            if (text.isNotEmpty() && description.isNotEmpty() && description != text) return null
            return text.ifEmpty { description }.takeIf { it.isNotEmpty() }
        }
        val kind = node.className.orEmptyText()
        if (parent == null && description.isNotEmpty() && text.isEmpty() && node.hintText.isNullOrBlank() &&
            kind.endsWith("Layout") && labelledGroup(node,window,rect,description,refresh)) return description
        if (node.childCount !in 1..3 || text.isNotEmpty() || description.isNotEmpty() || !node.hintText.isNullOrBlank() ||
            !(kind.endsWith("Layout") || kind == "android.view.View")) return null
        var result: String? = null
        var hasProgress = false
        var hasBackground = false
        for (i in 0 until node.childCount) {
            val child = child(node, i) ?: return null
            try {
                val kindName = child.className.orEmptyText()
                val passive = child.childCount == 0 && child.windowId == window.id &&
                    child.packageName?.toString() == window.app && !child.isFocusable && !child.isEditable &&
                    !child.isCheckable && !child.isPassword && !child.isClickable && !child.isScrollable &&
                    !child.isLongClickable && child.hintText.isNullOrEmpty() && child.contentDescription.isNullOrEmpty() &&
                    child.viewIdResourceName.isNullOrEmpty() && child.actionList.none {
                        it.id == AccessibilityNodeInfo.ACTION_CLICK || it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK
                    }
                if (passive && !hasBackground && child.text.isNullOrEmpty() &&
                    (kindName == "android.view.View" || kindName == "android.widget.Button") &&
                    rect == Rect().also(child::getBoundsInScreen)) {
                    hasBackground = true
                    continue
                }
                if (passive && !hasProgress && kindName == "android.widget.TextView" &&
                    child.isVisibleToUser && child.isEnabled && progressLabel(child.text.orEmptyText())) {
                    val bounds = Rect().also(child::getBoundsInScreen)
                    if (bounds.isEmpty || !rect.contains(bounds)) return null
                    hasProgress = true
                    continue
                }
                if (result != null) return null
                result = pressLabel(child, window, rect, depth + 1, refresh) ?: return null
            } finally { child.recycle() }
        }
        return result
    }

    fun snapshot(root: AccessibilityNodeInfo, admission: Long, valid: () -> Boolean): Frame {
        val packageName = requireNotNull(root.packageName?.toString())
        val windowId = root.windowId
        val frame = Window(packageName, windowId)
        val digest = MessageDigest.getInstance("SHA-256")
        val controls = MessageDigest.getInstance("SHA-256")
        var includeControl = false
        val targets = mutableListOf<Target>()
        val buttonGroups = mutableSetOf<List<Int>>()
        val descriptions = mutableSetOf<Int>()
        val scrolls = mutableListOf<ScrollArea>()
        val deadline = SystemClock.elapsedRealtime() + MAX_MS
        val content = WindowContent()
        var practiceBlocked = false
        var count = 0
        fun account(value: String) {
            val bytes = value.toByteArray()
            check(bytes.size <= 32_768)
            digest.update((bytes.size ushr 8).toByte())
            digest.update(bytes.size.toByte())
            digest.update(bytes)
            if (includeControl) {
                controls.update((bytes.size ushr 8).toByte())
                controls.update(bytes.size.toByte())
                controls.update(bytes)
            }
        }
        fun visit(node: AccessibilityNodeInfo, path: List<Int>, claimed: Boolean = false, inControl: Boolean = false) {
            check(valid())
            if (path.size > MAX_DEPTH || ++count > MAX_NODES) throw IncompleteGuideFrame()
            if (SystemClock.elapsedRealtime() > deadline) throw IncompleteGuideFrame()
            val bounds = Rect().also(node::getBoundsInScreen)
            val box = Box(bounds.left, bounds.top, bounds.right, bounds.bottom)
            val text = node.text?.toString().orEmpty()
            val description = node.contentDescription?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty()
            val kind = node.className?.toString().orEmpty()
            val size = node.childCount
            if (size !in 0..MAX_NODES - count) throw IncompleteGuideFrame()
            val hints = node.hintText?.toString().orEmpty()
            when (content.inspect(node)) {
                WindowInspection.SENSITIVE -> throw SensitiveGuideFrame()
                WindowInspection.INCOMPLETE -> throw IncompleteGuideFrame()
                WindowInspection.SAFE -> Unit
            }
            if (node.isVisibleToUser &&
                (node.isEditable || listOf(text, description, hints).any {
                    // WindowContent already reviewed mentions in prose. The action and answer
                    // filters below still reject payment labels, including study options.
                    Vocabulary.prohibited(it.replace("支付", ""))
                })) practiceBlocked = true
            // Include every action and its nested labels, even if omitted from the visible list.
            // Standalone passive text (clocks, tips, counters) still participates in the full digest.
            val inside = inControl || node.isClickable || node.isLongClickable || node.isCheckable || node.isEditable
            includeControl = inside || node.isScrollable || node.isSelected || path.isEmpty()
            val actions = node.actionList.map { it.id }
            account("$path/$box/$size/$kind/$actions")
            account(listOf(node.isClickable, node.isVisibleToUser, node.isEnabled, node.isEditable, node.isChecked, node.isSelected).joinToString())
            account(node.packageName?.toString().orEmpty())
            account(id)
            account(text)
            account(description)
            account(hints)
            var claimedChildren = claimed
            if (!claimed && node.windowId == windowId && node.packageName?.toString() == packageName &&
                node.isVisibleToUser && node.isEnabled && box.valid && !node.isEditable && !node.isCheckable &&
                !riskyClass.containsMatchIn(kind)) {
                val actionable = if (node.isClickable) pressLabel(node, frame) else null
                val label = actionable ?: text.trim().ifEmpty { description.trim() }
                val wordOnly = packageName == Vocabulary.APP && Vocabulary.readOnlyWord(label)
                val actionAllowed = actionable != null && !wordOnly
                if (node.isClickable && size > 1) buttonGroups += path
                if (label.length in 1..60 && (wordOnly || FreefallProtocol.safeToPress(label)) && !label.contains('\n')) {
                    // Never authorize a tap if further matching controls could have been omitted.
                    if (targets.size >= FreefallProtocol.MAX_VISIBLE) throw IncompleteGuideFrame()
                    if (text.isBlank() && !actionAllowed) descriptions += targets.size + 1
                    val shareable = actionAllowed && (kind.endsWith("Button") || kind.endsWith("MenuItem") ||
                        kind.endsWith("Tab") || (kind.endsWith("TextView") && id.isNotBlank()))
                    targets.add(Target(targets.size+1, label, box, path, actionAllowed, shareable))
                    claimedChildren = actionAllowed
                }
                if (node.isScrollable && box.height > 64 && box.width > 64 && !kind.contains("Horizontal")) {
                    val down = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD).firstOrNull { it in actions } ?: 0
                    val up = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD).firstOrNull { it in actions } ?: 0
                    if (down > 0 || up > 0) scrolls += ScrollArea(path, box, down, up)
                }
            }
            for (i in 0 until size) {
                val child = child(node, i) ?: throw IncompleteGuideFrame(transient = true)
                try { visit(child, path + i, claimedChildren, inside) } finally { child.recycle() }
            }
        }
        visit(root, emptyList())
        check(valid())
        if (SystemClock.elapsedRealtime() > deadline) throw IncompleteGuideFrame()
        if (content.finish() != WindowInspection.SAFE) throw SensitiveGuideFrame()
        if (SystemClock.elapsedRealtime() > deadline) throw IncompleteGuideFrame()
        val revision = Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
        // Refuse to choose between independent scroll regions. A parent and child
        // with the same view bounds are treated as one region.
        val scroll = scrolls.distinctBy { it.box }.singleOrNull()
        // A cover description and the printed title inside the same tappable card often
        // duplicate each other. Prefer the visible title. Never combine independent controls.
        val duplicates = targets.filter { !it.canPress && it.path.isNotEmpty() && it.path.dropLast(1) in buttonGroups }
            .groupBy { it.path.dropLast(1) to it.label }.values.mapNotNull { group ->
                if (group.size == 2) group.singleOrNull { it.ref in descriptions }?.ref else null
            }.toSet()
        return Frame(frame, revision, targets.filterNot { it.ref in duplicates }, scroll, admission, practiceBlocked,
            Base64.encodeToString(controls.digest(), Base64.NO_WRAP))
    }

    /** Dispatch only semantic node actions. Never tap a coordinate, inject keys or paste. */
    fun perform(
        root: AccessibilityNodeInfo,
        frame: Frame,
        result: Resolution,
        echo: FreefallEcho? = null,
        admit: () -> Boolean,
    ): Boolean {
        val path = when (result) {
            is Resolution.Review -> {
                if (!result.target.canPress || result.target !in frame.targets) return false
                result.target.path
            }
            is Resolution.Move -> {
                if (result.area != frame.scroll || abs(result.pages) !in 0.125f..1f ||
                    result.action != (if (result.pages > 0f) frame.scroll.down else frame.scroll.up)) return false
                if (abs(result.pages) < 1f && Build.VERSION.SDK_INT < 35) return false
                result.area.path
            }
            else -> return false
        }
        fun at(node: AccessibilityNodeInfo, i: Int): Boolean {
            if (i < path.size) {
                val child = node.getChild(path[i]) ?: return false
                return try { at(child, i+1) } finally { child.recycle() }
            }
            if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || node.isPassword ||
                node.isEditable || node.isCheckable || node.windowId != frame.window.id ||
                node.packageName?.toString() != frame.window.app) return false
            val rect = Rect().also(node::getBoundsInScreen)
            val box = Box(rect.left, rect.top, rect.right, rect.bottom)
            return when (result) {
                is Resolution.Review -> {
                    val label = pressLabel(node, frame.window, refresh = true) ?: return false
                    val bounds = Rect().also(node::getBoundsInScreen)
                    FreefallProtocol.sharable(label, 60) && label == result.target.label &&
                        box == result.target.box && rect == bounds &&
                        admit() && (echo?.record(frame.window, box) { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                            ?: node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }
                is Resolution.Move -> {
                    val args = Bundle()
                    if (Build.VERSION.SDK_INT >= 35) args.putFloat(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT,
                        abs(result.pages) * FreefallProtocol.PAGE_FRACTION,
                    )
                    node.isScrollable && box == result.area.box && node.actionList.any { it.id == result.action } &&
                        admit() && node.performAction(result.action, args)
                }
                else -> false
            }
        }
        return at(root, 0)
    }
    private fun CharSequence?.orEmptyText() = this?.toString().orEmpty()
}
