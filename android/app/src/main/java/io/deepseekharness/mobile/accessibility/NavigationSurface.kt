package io.deepseekharness.mobile.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject

/** A reference only exists within a specific, freshly observed single-selection strip. */
internal object NavigationSurface {
    fun access(service: DeepSeekAccessibilityService, args: JSONObject): DeviceCommandResult {
        fun denied() = DeviceCommandResult(false,1,"页面已变化或没有可安全操作的导航栏",false,"NAVIGATION_UNAVAILABLE")
        val pkg = args.getString("packageName")
        val display = args.optInt("display",0)
        if (!args.has("display")) {
            fun primary(): AccessibilityNodeInfo? {
                val root = service.rootInActiveWindow ?: return null
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val window = root.window ?: return null
                    try { if (window.displayId != android.view.Display.DEFAULT_DISPLAY) return null }
                    finally { window.recycle() }
                }
                return root
            }
            val root = primary() ?: return denied()
            return try {
                inspect(service,args,root,{ service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }) {
                    primary()?.let { fresh -> try { fresh.windowId } finally { fresh.recycle() } }
                }
            } finally { root.recycle() }
        }
        if (display <= 0) return denied()
        val virtual = io.deepseekharness.mobile.virtualscreen.VirtualScreenService.current ?: return denied()
        return virtual.navigationStep(args.getString("session"),display,pkg,args.getLong("revision")) { valid,back ->
            val root = service.displayRootFor(display).root ?: return@navigationStep denied()
            try {
                inspect(service,args,root,back) {
                    if (!valid()) null else service.displayRootFor(display).root?.let { fresh ->
                        try { fresh.windowId } finally { fresh.recycle() }
                    }
                }
            } finally { root.recycle() }
        }
    }

    private fun inspect(service: DeepSeekAccessibilityService, args: JSONObject, root: AccessibilityNodeInfo,
                        back: () -> Boolean, currentWindow: () -> Int?): DeviceCommandResult {
        fun denied() = DeviceCommandResult(false,1,"导航目标已失效",false,"NAVIGATION_UNAVAILABLE")
        val pkg = args.getString("packageName")
        if (root.packageName?.toString() != pkg || service.isLockedOrScreenOff() ||
            !AccessibilityAutomationPolicy.validPackage(pkg) ||
            pkg !in AccessibilityAutomationStore.allowedPackages(service) || service.containsSensitiveWindow(root)) return denied()

        if (args.has("browse")) return BrowseSurface.access(service,root,args,currentWindow,back)
        val read = args.optBoolean("collect") && !args.has("ref")
        val lines = linkedSetOf<String>()
        val entries = JSONArray()
        val targets = mutableListOf<AccessibilityNodeInfo>()
        var count = 0
        fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }
        fun label(n: AccessibilityNodeInfo) = n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: n.text?.toString().orEmpty()
        fun safe(n: AccessibilityNodeInfo) = n.isVisibleToUser && n.isEnabled &&
            !n.isEditable && !n.isPassword && !n.isCheckable && !n.isLongClickable &&
            n.packageName?.toString() == pkg && n.windowId == root.windowId &&
            (n.isClickable || n.isSelected) && label(n).length in 1..48 && !bounds(n).isEmpty &&
            !AccessibilityAutomationPolicy.containsSensitiveText(label(n)) &&
            !AccessibilityConfirmationPolicy.requires("click",n.viewIdResourceName.orEmpty(),n.text?.toString(),n.contentDescription?.toString())

        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (++count > 800 || depth > 24 || n.childCount > 100) return
            if (n.isEditable || n.isPassword) return
            val children = (0 until n.childCount).mapNotNull { n.getChild(it) }
            // Accessibility can omit layout-only parents. Recover only a contiguous, aligned
            // single-selection strip, never infer targets from the surrounding body text.
            fun register(group: List<AccessibilityNodeInfo>, flattened: Boolean): Boolean {
                if (group.size !in 2..10 || group.count { it.isSelected } != 1 || !group.all(::safe) ||
                    group.map { it.className.toString() }.distinct().size != 1 ||
                    group.map(::label).distinct().size != group.size) return false
                val rects = group.map(::bounds)
                val horizontal = rects.all { it.top == rects.first().top && it.bottom == rects.first().bottom }
                val vertical = rects.all { it.left == rects.first().left && it.right == rects.first().right }
                val strip = (!flattened && (n.collectionInfo?.let { it.rowCount == 1 || it.columnCount == 1 } == true ||
                    n.className == "android.widget.TabWidget")) ||
                    group.all { it.className == "android.widget.LinearLayout" && !it.contentDescription.isNullOrBlank() }
                if (!strip || (!horizontal && !vertical) || rects.zipWithNext().any { Rect.intersects(it.first,it.second) }) return false
                if (flattened && (!horizontal || !rects.zipWithNext().all { (a,b) ->
                        a.right == b.left || b.right == a.left
                    } || rects.minOf { it.left } != bounds(n).left || rects.maxOf { it.right } != bounds(n).right))
                    return false
                for (child in group) {
                    entries.put(JSONObject().put("ref",targets.size).put("label",label(child))
                        .put("selected",child.isSelected).put("bounds",bounds(child).flattenToString()))
                    targets.add(child)
                }
                return true
            }
            if (children.size == n.childCount && register(children,false)) return
            val skip = mutableSetOf<AccessibilityNodeInfo>()
            if (children.size == n.childCount && children.size >= 3) {
                for (selected in children.indices.filter { children[it].isSelected && safe(children[it]) }) {
                    val band = bounds(children[selected])
                    fun aligned(node: AccessibilityNodeInfo) = safe(node) && bounds(node).let {
                        it.top == band.top && it.bottom == band.bottom
                    }
                    var start = selected
                    var end = selected
                    while (start > 0 && aligned(children[start-1])) start--
                    while (end < children.lastIndex && aligned(children[end+1])) end++
                    val group = children.subList(start,end+1)
                    if (register(group,true)) skip.addAll(group)
                }
            }
            if (read && lines.size < 36 && n.isVisibleToUser && n.packageName?.toString() == pkg &&
                n.windowId == root.windowId && !bounds(n).isEmpty && (children.isEmpty() || n.isClickable)) {
                val line = label(n).trim().replace(Regex("""\s+""")," ")
                if (line.length in 1..120 && !AccessibilityAutomationPolicy.containsSensitiveText(line) &&
                    !io.deepseekharness.mobile.companion.CompanionStore.sensitive(line) &&
                    !android.util.Patterns.EMAIL_ADDRESS.matcher(line).find() &&
                    !Regex("""\d{7,}""").containsMatchIn(line)) lines.add(line)
            }
            for (child in children) if (child !in skip) walk(child,depth+1)
        }
        walk(root,0)
        if (count > 800 || targets.isEmpty() || targets.size > 30) return denied()
        val snapshot = JSONObject().put("window",root.windowId).put("items",entries).toString()
        if (read) {
            if (snapshot != args.optString("expected") || currentWindow() != root.windowId ||
                service.isLockedOrScreenOff() || pkg !in AccessibilityAutomationStore.allowedPackages(service)) return denied()
            return DeviceCommandResult(true,0,JSONArray(lines.toList()).toString(),false,null)
        }
        if (args.has("ref")) {
            if (args.getString("expected") != snapshot) return denied()
            val ref = args.getInt("ref")
            val node = targets.getOrNull(ref) ?: return denied()
            val observed = entries.getJSONObject(ref)
            if (!node.refresh() || !safe(node) || node.isSelected || !node.isClickable ||
                label(node) != observed.getString("label") || bounds(node).flattenToString() != observed.getString("bounds") ||
                currentWindow() != root.windowId || service.isLockedOrScreenOff() ||
                service.containsSensitiveWindow(root) || pkg !in AccessibilityAutomationStore.allowedPackages(service)) return denied()
            DeviceControlState.checkCurrent()
            if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return denied()
        }
        return DeviceCommandResult(true,0,snapshot,false,null)
    }
}
