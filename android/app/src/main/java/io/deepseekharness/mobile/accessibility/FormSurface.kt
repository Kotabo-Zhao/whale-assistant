package io.deepseekharness.mobile.accessibility

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.companion.CompanionKnowledgeWrite
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject

/** Private to entrust executors. Secondary displays require an active navigation lease. A ref is valid for one complete snapshot only. */
internal object FormSurface {
    fun access(service: DeepSeekAccessibilityService, operation: String, args: JSONObject): DeviceCommandResult {
        if (!args.has("display")) return inspect(service,operation,args) { true }
        val display = args.getInt("display")
        require(display > 0 && android.os.Build.VERSION.SDK_INT >= 30)
        val virtual = checkNotNull(io.deepseekharness.mobile.virtualscreen.VirtualScreenService.current)
        return virtual.navigationStep(args.getString("session"),display,args.getString("packageName"),
            args.getLong("revision")) { valid,_ -> inspect(service,operation,args,valid) }
    }

    private fun inspect(service: DeepSeekAccessibilityService, operation: String, args: JSONObject,
                        valid: () -> Boolean): DeviceCommandResult {
        fun denied() = DeviceCommandResult(false,1,"页面已变化或无法核实目标",false,"FORM_STALE")
        val pkg = args.getString("packageName")
        fun root(): AccessibilityNodeInfo? {
            if (service.isLockedOrScreenOff() || pkg == service.packageName ||
                pkg == AccessibilityAutomationPolicy.SELF_PACKAGE || !AccessibilityAutomationPolicy.validPackage(pkg) ||
                pkg !in AccessibilityAutomationStore.allowedPackages(service)) return null
            val display = args.optInt("display")
            if (!valid()) return null
            val node = (if (display == 0) service.rootInActiveWindow else service.displayRootFor(display).root) ?: return null
            if (node.packageName?.toString() != pkg || service.containsSensitiveWindow(node)) return null
            if (android.os.Build.VERSION.SDK_INT >= 30 && node.window?.displayId != display) return null
            return node
        }
        val top = root() ?: return denied()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val items = JSONArray()
        var count = 0
        fun walk(n: AccessibilityNodeInfo, path: String, depth: Int) {
            require(++count <= 900 && depth <= 32 && n.childCount <= 150)
            if (n.windowId != top.windowId || n.packageName?.toString() != pkg || n.isPassword) return
            val bounds = Rect().also { n.getBoundsInScreen(it) }
            if (n.isVisibleToUser && !bounds.isEmpty) {
                val hint = if (android.os.Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else ""
                val value = if (android.os.Build.VERSION.SDK_INT >= 26 && n.isShowingHintText) "" else n.text?.toString().orEmpty()
                val desc = n.contentDescription?.toString().orEmpty()
                val id = n.viewIdResourceName.orEmpty()
                val kind = when {
                    n.isEditable && n.isEnabled && n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } -> "field"
                    n.isEnabled && n.isClickable && !n.isEditable && !n.isCheckable && (value.isNotBlank() || desc.isNotBlank()) -> "button"
                    value.isNotBlank() || desc.isNotBlank() -> "text"
                    else -> ""
                }
                if (kind.isNotEmpty()) {
                    require(items.length() < 120 && value.length <= 4096 &&
                        !AccessibilityAutomationPolicy.containsSensitiveText(listOf(id,hint,desc,value).joinToString(" ")))
                    items.put(JSONObject().put("ref",nodes.size).put("kind",kind).put("value",value)
                        .put("label",desc.ifBlank { hint }).put("id",id).put("path",path)
                        .put("bounds",bounds.flattenToString()).put("class",n.className?.toString()))
                    nodes.add(n)
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it,"$path/$i",depth+1) }
        }
        walk(top,"",0)
        if (items.length() == 0) return denied()
        val page = JSONObject().put("packageName",pkg).put("window",top.windowId).put("items",items)
        if (args.has("display")) page.put("display",args.getInt("display")).put("session",args.getString("session"))
        val seal = CompanionKnowledgeWrite.revision(page.toString())
        if (operation == "formRead") return DeviceCommandResult(true,0,page.put("seal",seal).toString(),false,null)
        if (seal != args.getString("seal")) return denied()
        val ref = args.getInt("ref")
        val node = nodes.getOrNull(ref) ?: return denied()
        val item = items.getJSONObject(ref)
        if (root()?.windowId != top.windowId || !node.refresh() || !node.isVisibleToUser ||
            node.isPassword || !node.isEnabled || node.windowId != top.windowId || node.packageName?.toString() != pkg ||
            node.contentDescription?.toString().orEmpty().ifBlank {
                if (android.os.Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""
            } != item.getString("label")) return denied()
        val current = if (android.os.Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) "" else node.text?.toString().orEmpty()
        if (current != item.getString("value")) return denied()
        if (!valid()) return denied()
        DeviceControlState.checkCurrent()
        val accepted = when (operation) {
            "formWrite" -> {
                val text = args.getString("text")
                if (item.getString("kind") != "field" || !node.isEditable ||
                    text.length !in 1..AccessibilityAutomationPolicy.MAX_INPUT_CHARS ||
                    AccessibilityAutomationPolicy.containsSensitiveText(text)) return denied()
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text)
                })
            }
            "formApprovedClick" -> {
                if (item.getString("kind") != "button" || !node.isClickable || node.isCheckable || node.isEditable) return denied()
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            else -> return denied()
        }
        return DeviceCommandResult(true,0,JSONObject().put("accepted",accepted).toString(),false,null)
    }
}
