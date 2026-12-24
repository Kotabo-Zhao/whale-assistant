package io.deepseekharness.mobile.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.companion.CompanionStore
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject

/** Exposes only scroll containers and named non-editable collection entries. No arbitrary taps. */
internal object BrowseSurface {
    private data class Node(val node: AccessibilityNodeInfo, val kind: String, val label: String,
                            val rect: Rect, val forward: Int?, val backward: Int?, val owner: Int)
    private fun rect(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }
    private fun clean(raw: CharSequence?): String {
        val text = raw?.toString()?.trim()?.replace(Regex("""\s+""")," ").orEmpty()
        return text.takeIf { it.length in 1..120 && !AccessibilityAutomationPolicy.containsSensitiveText(it) &&
            !CompanionStore.sensitive(it) && !android.util.Patterns.EMAIL_ADDRESS.matcher(it).find() &&
            !Regex("""\d{7,}""").containsMatchIn(it) }.orEmpty()
    }
    private fun usable(n: AccessibilityNodeInfo) = !n.isEditable && !n.isCheckable && !n.isPassword &&
        n.isEnabled && n.isVisibleToUser && !n.isDismissable &&
        !AccessibilityConfirmationPolicy.requires("click",n.viewIdResourceName.orEmpty(),n.text?.toString(),n.contentDescription?.toString())

    fun access(service: DeepSeekAccessibilityService, root: AccessibilityNodeInfo, args: JSONObject,
               currentWindow: () -> Int?, back: () -> Boolean): DeviceCommandResult {
        fun fail() = DeviceCommandResult(false,1,"当前页面不支持安全浏览或已经变化",false,"BROWSE_STALE")
        val pkg = args.getString("packageName")
        val nodes = mutableListOf<Node>()
        val lines = linkedSetOf<String>()
        val regions = mutableMapOf<Int,LinkedHashSet<String>>()
        val childrenToRelease = mutableListOf<AccessibilityNodeInfo>()
        val viewport = rect(root)
        var visited = 0
        var truncated = false
        val forwardIds = listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id) + if (android.os.Build.VERSION.SDK_INT >= 29)
            listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id) else emptyList()
        val reverseIds = listOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id) + if (android.os.Build.VERSION.SDK_INT >= 29)
            listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT.id) else emptyList()
        fun walk(n: AccessibilityNodeInfo, depth: Int, collection: Boolean, clip: Rect, owner: Int): List<String> {
            if (depth > 26 || ++visited > 850 || n.childCount > 180) { truncated = true; return emptyList() }
            if (!n.isVisibleToUser || n.isPassword || n.isEditable || n.packageName?.toString()!=pkg ||
                n.windowId != root.windowId) return emptyList()
            val bounds = rect(n)
            val visible = Rect(bounds)
            if (!visible.intersect(clip)) return emptyList()
            val words = linkedSetOf<String>()
            val own = clean(n.text).ifEmpty { clean(n.contentDescription) }
            if (own.isNotBlank()) { words.add(own); lines.add(own) }
            val ids = n.actionList.map { it.id }
            val f = forwardIds.firstOrNull { it in ids }
            val b = reverseIds.firstOrNull { it in ids }
            val scroll = n.isScrollable || f != null || b != null
            val region = if (scroll && usable(n) && (f != null || b != null)) {
                val id = nodes.size
                nodes.add(Node(n,"scroll",own,bounds,f,b,owner))
                regions[id] = linkedSetOf()
                id
            } else owner
            if (own.isNotBlank()) regions[region]?.add(own)
            val start = nodes.size
            val children = (0 until n.childCount).mapNotNull { n.getChild(it) }
            childrenToRelease.addAll(children)
            // A short menu may fit entirely on screen and expose no scroll action.
            val choices = children.filter { it.isVisibleToUser && it.isClickable }
            val menu = choices.size >= 2 && choices.all { usable(it) && it.className == choices.first().className } &&
                choices.map { rect(it) }.zipWithNext().all { (a,b) ->
                    a.left == b.left && a.right == b.right && a.bottom <= b.top
                }
            val parent = collection || scroll || n.collectionInfo != null
            for (child in children) {
                words.addAll(walk(child,depth+1,parent || (menu && child in choices),if (scroll) visible else clip,region))
            }
            if (!scroll && (collection || n.collectionItemInfo != null) && n.isClickable && usable(n) &&
                n.className != "android.widget.Button" && n.className != "android.widget.ImageButton" &&
                nodes.size == start && words.isNotEmpty() && words.size <= 6 &&
                visible.height()*2 >= bounds.height() && visible.width()*2 >= bounds.width() &&
                words.none { AccessibilityConfirmationPolicy.requires("click","",it,null) }) {
                val label = words.first()
                if (label.length <= 80) nodes.add(Node(n,"entry",label,bounds,null,null,owner))
            }
            return words.toList()
        }
        try {
            walk(root,0,false,viewport,-1)
            if (truncated || nodes.size > 120 || lines.size > 120 || viewport.isEmpty()) return fail()
            val snapshot = JSONObject().put("window",root.windowId).put("lines",JSONArray(lines.toList()))
                .put("items",JSONArray(nodes.mapIndexed { i,node ->
                    JSONObject().put("ref",i).put("kind",node.kind).put("label",node.label)
                        .put("bounds",node.rect.flattenToString()).put("forward",node.forward!=null)
                        .put("backward",node.backward!=null).put("owner",node.owner)
                        .put("regionLines",if (regions.size>1 && i in regions) JSONArray(regions.getValue(i).toList()) else null)
                })).toString()
            if (currentWindow()!=root.windowId || service.isLockedOrScreenOff() ||
                pkg !in AccessibilityAutomationStore.allowedPackages(service)) return fail()
            if (!args.has("ref")) return DeviceCommandResult(true,0,snapshot,false,null)
            if (!PageContinuity.sameBrowse(args.optString("expected").takeIf { it.isNotBlank() }, snapshot) ||
                service.containsSensitiveWindow(root)) return fail()
            val op = args.getString("browse")
            DeviceControlState.checkCurrent()
            val ok = if (op=="back") back() else {
                val target = nodes.getOrNull(args.getInt("ref")) ?: return fail()
                val n = target.node
                if (!n.refresh() || !usable(n) || rect(n)!=target.rect || n.windowId!=root.windowId ||
                    n.packageName?.toString()!=pkg || currentWindow()!=root.windowId) return fail()
                val action = when(op) {
                    "forward" -> target.forward
                    "backward" -> target.backward
                    "open" -> AccessibilityNodeInfo.ACTION_CLICK.takeIf { target.kind=="entry" && n.isClickable &&
                        nodes.count { it.kind=="entry" && it.label==target.label }==1 }
                    else -> null
                } ?: return fail()
                DeviceControlState.checkCurrent()
                n.performAction(action)
            }
            return if (ok) DeviceCommandResult(true,0,"{}",false,null) else fail()
        } finally {
            childrenToRelease.forEach { it.recycle() }
        }
    }
}
