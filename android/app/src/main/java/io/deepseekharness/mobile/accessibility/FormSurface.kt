package io.deepseekharness.mobile.accessibility

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.shizuku.DeviceCommandResult
import org.json.JSONArray
import org.json.JSONObject

/** Private to entrust executors. Secondary displays require an active navigation lease. A ref is valid for one complete snapshot only. */
internal object FormSurface {
    private class FormTooLarge : Exception()
    private class RestrictedField : Exception()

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
        var refusal: DeviceCommandResult? = null
        fun stop(code: String): AccessibilityNodeInfo? {
            refusal = DeviceCommandResult(false,1,"无法读取表单",false,code)
            return null
        }
        val pkg = args.getString("packageName")
        fun root(): AccessibilityNodeInfo? {
            if (service.isLockedOrScreenOff()) return stop("FORM_LOCKED")
            if (pkg == service.packageName ||
                pkg == AccessibilityAutomationPolicy.SELF_PACKAGE || !AccessibilityAutomationPolicy.validPackage(pkg) ||
                pkg !in AccessibilityAutomationStore.allowedPackages(service)) return stop("FORM_APP_DENIED")
            val display = args.optInt("display")
            if (!valid()) return null
            val node = (if (display == 0) service.rootInActiveWindow else service.displayRootFor(display).root) ?: return null
            if (node.packageName?.toString() != pkg) return stop("FORM_FOREGROUND")
            val inspection = service.inspectWindow(node)
            if (inspection != WindowInspection.SAFE) return stop(inspection.code)
            if (android.os.Build.VERSION.SDK_INT >= 30 && node.window?.displayId != display) return null
            return node
        }
        val top = root() ?: return refusal ?: denied()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val items = JSONArray()
        val omitted = JSONArray()
        var count = 0
        fun walk(n: AccessibilityNodeInfo, path: String, depth: Int) {
            if (++count > 900 || depth > 32 || n.childCount > 150) throw FormTooLarge()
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
                    if (items.length() >= 120 || value.length > 4096) throw FormTooLarge()
                    val combined = listOf(id,hint,desc,value).joinToString(" ")
                    if (AccessibilityAutomationPolicy.containsOtherSensitiveText(combined)) throw RestrictedField()
                    // A mention previously cleared by the guarded window scan is not an actionable form
                    // item. Keep the surrounding controls available without exposing this label.
                    if (!AccessibilityAutomationPolicy.containsSensitiveText(combined)) {
                        items.put(JSONObject().put("ref",nodes.size).put("kind",kind).put("value",value)
                            .put("label",desc.ifBlank { hint }).put("id",id).put("path",path)
                            .put("interactive",n.isClickable || n.isLongClickable || n.isCheckable || n.isEditable)
                            .put("bounds",bounds.flattenToString()).put("class",n.className?.toString()))
                        nodes.add(n)
                    } else {
                        if (n.isEditable || listOf(id,hint,desc,value).none { "支付" in it }) throw RestrictedField()
                        omitted.put(JSONArray().put(path).put(kind).put(id).put(hint).put(desc).put(value)
                            .put(bounds.flattenToString()))
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it,"$path/$i",depth+1) }
        }
        try {
            walk(top,"",0)
        } catch (_: FormTooLarge) {
            return DeviceCommandResult(false,1,"请先进入具体表单页面",false,"FORM_TOO_LARGE")
        } catch (_: RestrictedField) {
            return DeviceCommandResult(false,1,"表单含受保护的内容",false,"FORM_RESTRICTED")
        }
        if (items.length() == 0) return denied()
        val page = JSONObject().put("packageName",pkg).put("window",top.windowId).put("items",items)
        if (omitted.length() > 0) page.put("excludedRevision",
            io.deepseekharness.mobile.companion.CompanionKnowledgeWrite.revision(omitted.toString()))
        if (args.has("display")) page.put("display",args.getInt("display")).put("session",args.getString("session"))
        PageContinuity.inspect(page)
        if (operation == "formRead") return DeviceCommandResult(true,0,page.toString(),false,null)
        if (!PageContinuity.accepts(page,args,operation)) return denied()
        val ref = args.getInt("ref")
        val node = nodes.getOrNull(ref) ?: return denied()
        val item = items.getJSONObject(ref)
        if (root()?.windowId != top.windowId || !node.refresh() || !node.isVisibleToUser ||
            WindowContent.sensitiveTarget(node) || !node.isEnabled || node.windowId != top.windowId || node.packageName?.toString() != pkg ||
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
