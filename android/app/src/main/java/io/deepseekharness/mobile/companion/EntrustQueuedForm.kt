package io.deepseekharness.mobile.companion

import android.content.Context
import io.deepseekharness.mobile.DeviceControlState
import io.deepseekharness.mobile.accessibility.DeepSeekAccessibilityService
import org.json.JSONArray
import org.json.JSONObject

/** A write-ahead marker survives cancellation, process death and job replacement. */
internal object EntrustQueuedForm {
    fun freeze(input: JSONObject, quote: String, prior: JSONArray): JSONObject {
        fun literal(o: JSONObject,key: String,max: Int = 80) = o.getString(key).also {
            require(it.isNotBlank() && it.length <= max && quote.contains(it))
        }
        val form = JSONObject().put("app",literal(input,"appQuote",60))
        val fields = input.getJSONArray("fields")
        require(fields.length() in 1..16)
        val names = mutableSetOf<String>()
        val frozen = JSONArray()
        for (i in 0 until fields.length()) {
            val field = fields.getJSONObject(i)
            val label = literal(field,"fieldQuote")
            val mode = field.getString("mode")
            require(names.add(label) && mode in setOf("fill","replace","append"))
            val entry = JSONObject().put("label",label).put("mode",mode)
            require(field.has("valueQuote") xor field.has("observation"))
            if (field.has("observation")) {
                literal(field,"transferQuote",500)
                val ref = field.get("observation") as Int
                require(ref in 0 until prior.length() && !prior.getJSONObject(ref).has("form"))
                entry.put("observation",ref)
            } else entry.put("value",literal(field,"valueQuote",4096))
            frozen.put(entry)
        }
        if (input.has("commitQuote")) form.put("commit",literal(input,"commitQuote"))
        return form.put("fields",frozen)
    }

    private fun locate(page: JSONObject,kind: String,label: String): Int {
        val items = page.getJSONArray("items")
        return (0 until items.length()).single { i ->
            val item = items.getJSONObject(i)
            item.getString("kind") == kind && (item.optString("label") == label ||
                (kind == "button" && item.optString("value") == label))
        }
    }

    fun target(page: JSONObject,field: JSONObject,job: JSONObject): Pair<Int,String> {
        val index = locate(page,"field",field.getString("label"))
        val old = page.getJSONArray("items").getJSONObject(index).getString("value")
        val value = if (field.has("observation")) job.getJSONArray("observations")
            .getJSONObject(field.getInt("observation")).getString("report") else field.getString("value")
        val mode = field.getString("mode")
        require(mode != "fill" || old.isEmpty() || old == value)
        val targets = EntrustForms.targets(page,JSONArray().put(JSONObject().put("ref",index)),mode == "append") { value }
        return index to targets.getValue(index)
    }

    fun run(app: Context,op: JSONObject,job: JSONObject,control: WhaleNativeAgentEngine.RunControl,
            valid: () -> Boolean,persist: () -> Unit,park: (JSONObject,String) -> Unit): JSONObject? {
        val form = op.getJSONObject("form")
        val name = form.getString("app")
        val pkg = op.getJSONObject("watch").getJSONObject("packages").getString(name)
        val ticket = DeviceControlState.admissionVersion()
        val service = checkNotNull(DeepSeekAccessibilityService.current())
        fun guard() {
            DeviceControlState.checkRoute(ticket)
            check(valid() && !control.cancelled.get() && !service.isLockedOrScreenOff() &&
                !CompanionStore(app).inQuietHours() && EntrustDispatch.resolve(app,name) == pkg)
        }
        guard()
        return WhaleNativeAgentEngine(app).navigator(control,valid).withQueuedTarget(pkg) { binding ->
            fun command(action: String,args: JSONObject): JSONObject {
                guard()
                args.put("packageName",pkg).put("display",binding.getInt("displayId"))
                    .put("session",binding.getString("sessionId")).put("revision",binding.getLong("revision"))
                val result = service.fastControl(action,args.toString())
                check(result.ok)
                return JSONObject(result.text)
            }
            fun stable(): JSONObject {
                var previous = ""
                repeat(10) {
                    Thread.sleep(145)
                    val page = command("formRead",JSONObject())
                    if (page.getString("seal") == previous) return page
                    previous = page.getString("seal")
                }
                error("Unstable form")
            }
            perform(form,job,binding.getLong("revision"),::stable,::command,persist,park)
        }
    }

    fun perform(form: JSONObject,job: JSONObject,revision: Long,read: () -> JSONObject,
                command: (String,JSONObject) -> JSONObject,persist: () -> Unit,
                park: (JSONObject,String) -> Unit): JSONObject? {
        val state = job.optJSONObject("formState") ?: JSONObject().also { job.put("formState",it) }
        check(!state.has("sent"))
        val marks = state.optJSONArray("verified") ?: JSONArray().also { state.put("verified",it) }
        val fields = form.getJSONArray("fields")
        val app = form.getString("app")
        var page = read()
        val identity = JSONArray().put(page.getString("packageName")).put(page.getString("session"))
            .put(page.getInt("display")).put(page.getInt("window")).toString()
        if (state.has("surface")) check(state.getString("surface") == identity)
        else state.put("surface",identity)
        fun verify() {
            check(JSONArray().put(page.getString("packageName")).put(page.getString("session"))
                .put(page.getInt("display")).put(page.getInt("window")).toString() == identity)
            for (i in 0 until marks.length()) check(EntrustRecovery.observed(page,marks.getJSONObject(i)) != null)
        }
        verify()
        state.optJSONObject("writing")?.let { mark ->
            check(EntrustRecovery.observed(page,mark) != null)
            marks.put(mark)
            state.remove("writing")
            persist()
        }
        while (marks.length() < fields.length()) {
            val field = fields.getJSONObject(marks.length())
            val (index,value) = target(page,field,job)
            val mark = EntrustRecovery.mark(page,index,value,app)
            if (page.getJSONArray("items").getJSONObject(index).getString("value") != value) {
                val seal = page.getString("seal")
                for (attempt in 0..1) {
                    state.put("writing",mark)
                    persist()
                    val result = command("formWrite",JSONObject().put("ref",index).put("seal",seal).put("text",value))
                    page = read()
                    if (EntrustRecovery.observed(page,mark) != null) break
                    if (result.getBoolean("accepted") || page.getString("seal") != seal) error("Unverified edit")
                    state.remove("writing")
                    persist()
                }
            }
            check(EntrustRecovery.observed(page,mark) != null)
            marks.put(mark)
            verify()
            state.remove("writing")
            persist()
        }
        fun receipt(text: String) = JSONObject().put("report",text).put("apps",1)
            .put("checkedAt",System.currentTimeMillis())
        if (!form.has("commit")) return receipt("已填写并读回核对 ${marks.length()} 项，未点击提交。")
        val button = form.getString("commit")
        val ref = locate(page,"button",button)
        val seal = page.getString("seal")
        val proof = JSONObject().put("seal",seal).put("ref",ref).put("revision",revision)
            .put("packageName",page.getString("packageName")).put("session",page.getString("session"))
            .put("display",page.getInt("display"))
        val approved = state.optJSONObject("approved")
        if (approved == null) {
            val items = page.getJSONArray("items")
            val preview = (0 until items.length()).map { items.getJSONObject(it) }
                .filter { it.getString("kind") == "field" && it.getString("value").isNotBlank() }
                .joinToString(" · ") { it.optString("label")+" "+it.getString("value").take(80) }
            park(proof,"在「$app」点击「$button」 · ${preview.take(240)}")
            return null
        }
        check(proof.keys().asSequence().all { approved.get(it).toString() == proof.get(it).toString() })
        check(ApprovalLifecycle.pendingState(approved.getLong("created"),System.currentTimeMillis()) == "pending")
        state.remove("approved")
        state.put("sent",seal)
        persist()
        val response = command("formApprovedClick",proof)
        check(response.getBoolean("accepted"))
        repeat(3) {
            if (EntrustForms.reflected(page,read())) return receipt("已按确认点击「$button」，结果页已显示填写内容。")
        }
        error("No visible receipt")
    }
}
