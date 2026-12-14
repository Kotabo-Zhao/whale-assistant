package io.deepseekharness.mobile.companion

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Only the reference is passed to Android. A revised or closed item invalidates pending work. */
internal object EntrustWork {
    private val live = ConcurrentHashMap<String,WhaleNativeAgentEngine.RunControl>()
    private fun records(context: Context) = context.getSharedPreferences("entrust_work",0)
    private fun key(row: JSONObject) = row.getString("id") + ":" + (row.optJSONArray("updates")?.length() ?: 0)
    private fun jobId(id: String) = 0x30000000 or (id.hashCode() and 0x0fffffff)

    fun attach(context: Context, row: JSONObject) {
        val id = row.getString("id")
        val record = records(context).getString(id,null)?.let { JSONObject(it) } ?: return
        if (record.has("materials") && !EntrustMaterials.enabled(context,record.getJSONArray("materials"))) return
        record.remove("materials")
        record.remove("evidence")
        record.remove("observations")
        if (record.optJSONObject("formState")?.has("sent") == true && !live.containsKey(record.optString("token"))) {
            record.put("state","uncertain").put("summary","点击结果待核实，请查看原应用。鲸鱼不会重复提交。")
        }
        record.remove("formState")
        if (record.optString("state") == "approval" &&
            WhaleApprovalGate.stateOf(context,record.getString("approvalId")) != "pending") {
            record.put("state","paused")
            record.remove("approvalId")
            record.remove("summary")
        }
        if (record.optString("version") == key(row)) row.put("work",record)
    }

    private fun current(context: Context, session: String, id: String): JSONObject? {
        val rows = JSONArray(context.getSharedPreferences("whale_entrust_v1",0).getString(session,"[]"))
        return (0 until rows.length()).map { rows.getJSONObject(it) }.singleOrNull {
            it.optString("state") == "open" && it.optString("id") == id
        }
    }

    @Synchronized fun schedule(context: Context, session: String, id: String, version: Int): JSONObject {
        val row = requireNotNull(current(context,session,id))
        require((row.optJSONArray("updates")?.length() ?: 0) == version)
        val prefs = records(context)
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val existing = prefs.getString(id,null)?.let { JSONObject(it) }
        if (existing?.optString("version") == key(row) && (existing.optString("state") == "ready" ||
            (existing.optString("state") == "pending" && scheduler.getPendingJob(jobId(id)) != null))) return existing
        if (existing?.optString("version") == key(row)) {
            require(existing.optString("state") != "uncertain")
            if (existing.optString("state") == "approval") {
                require(WhaleApprovalGate.stateOf(context,existing.getString("approvalId")) != "pending")
            }
        }
        val token = UUID.randomUUID().toString()
        val work = JSONObject().put("token",token).put("version",key(row)).put("state","pending")
        row.optJSONArray("lookups")?.let { work.put("materials",it) }
        val channel = row.optString("research")
        if (channel in EntrustResearch.channels) work.put("research",channel)
        if (channel == "web" && existing?.optString("version") == key(row) &&
            existing.optString("state") in setOf("paused","failed","pending")) {
            existing.optJSONArray("evidence")?.let { work.put("evidence",it) }
        }
        if (existing?.optString("version") == key(row) && row.has("operations")) {
            existing.optJSONObject("formState")?.let {
                require(!it.has("sent"))
                it.remove("approved")
                work.put("formState",it)
            }
            existing.optJSONArray("observations")?.let { work.put("observations",it).put("completed",it.length()) }
        }
        val at = EntrustTimeline.reviewAt(row)
        val delay = (at - System.currentTimeMillis()).coerceAtLeast(0L)
        if (delay > 0) work.put("scheduledAt",at)
        check(prefs.edit().putString(id,work.toString()).commit())
        return enqueue(context,row,session,work,delay)
    }

    private fun enqueue(context: Context,row: JSONObject,session: String,work: JSONObject,delay: Long): JSONObject {
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val prefs = records(context)
        val id = row.getString("id")
        val token = work.getString("token")
        val extras = PersistableBundle().apply {
            putString("session",session)
            putString("id",id)
            putString("token",token)
        }
        val job = JobInfo.Builder(jobId(id),ComponentName(context,EntrustJobService::class.java))
            .apply { if (delay > 0L) setMinimumLatency(delay) }.setExtras(extras)
            .setRequiresCharging(row.optBoolean("charging"))
            .setRequiredNetworkType(when {
                EntrustDispatch.offline(row) -> JobInfo.NETWORK_TYPE_NONE
                row.optBoolean("unmetered") -> JobInfo.NETWORK_TYPE_UNMETERED
                else -> JobInfo.NETWORK_TYPE_ANY
            })
            .setBackoffCriteria(30000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).setPersisted(true).build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            work.put("state","failed")
            prefs.edit().putString(id,work.toString()).apply()
        }
        return work
    }

    fun conditions(context: Context) = EntrustQueue.Conditions(
        context.getSystemService(android.os.BatteryManager::class.java)?.isCharging == true,
        context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == false)

    fun attachProgress(context: Context,row: JSONObject) {
        attach(context,row)
        val work = row.optJSONObject("work")
        if (work?.optString("state") == "pending" && row.has("operations"))
            row.put("blockedBy",EntrustDispatch.blocked(context,EntrustDispatch.next(row,work)))
        val run = row.optJSONObject("execution") ?: return
        if (run.optString("state") == "approval" && run.has("formApproval") &&
            WhaleApprovalGate.stateOf(context,run.getString("formApproval")) != "pending") run.put("state","waiting")
    }

    private fun queue(context: Context): List<EntrustQueue.Turn> {
        val items = mutableListOf<JSONObject>()
        for ((session,raw) in context.getSharedPreferences("whale_entrust_v1",0).all) {
            val rows = runCatching { JSONArray(raw as String) }.getOrNull() ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i).put("session",session)
                attachProgress(context,row)
                items.add(row)
            }
        }
        runCatching { EntrustLinks.attach(context,items) }
        return EntrustQueue.order(items,System.currentTimeMillis(),conditions(context))
    }

    fun available(context: Context,row: JSONObject): Boolean {
        if (!row.has("requires") && !row.has("charging") && !row.has("unmetered")) return true
        return queue(context).any { it.row.getString("id") == row.getString("id") && it.wait == null }
    }

    private fun candidate(context: Context, turns: List<EntrustQueue.Turn>, dispatched: String? = null): EntrustQueue.Turn? {
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        val online = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        return turns.firstOrNull {
            val row = it.row
            val id = row.getString("id")
            val work = row.optJSONObject("work")
            it.wait == null && work?.optString("state") == "pending" && !EntrustExecution.running(id) &&
                (online || EntrustDispatch.offline(row)) &&
                (id == dispatched || work.optBoolean("parked") || scheduler.getPendingJob(jobId(id))?.extras?.getString("token") == work.optString("token"))
        }
    }

    @Volatile private var waitingForWindow = false
    fun windowChanged(context: Context) {
        if (waitingForWindow) signal(context)
    }

    private val checking = java.util.concurrent.atomic.AtomicBoolean()
    fun signal(context: Context) {
        val app = context.applicationContext
        if (!checking.compareAndSet(false,true)) return
        Thread {
            try { runCatching { wake(app) } } finally { checking.set(false) }
        }.start()
    }

    // Persisted Android retries are the process-death fallback. On progress, bypass their backoff.
    @Synchronized fun wake(context: Context) {
        if (live.isNotEmpty()) return
        if (records(context).all.values.none {
            it is String && runCatching { JSONObject(it).optBoolean("parked") }.getOrDefault(false)
        }) {
            waitingForWindow = false
            return
        }
        val turns = queue(context)
        waitingForWindow = turns.any { it.row.has("blockedBy") && it.row.optJSONObject("work")?.optBoolean("parked") == true }
        val row = candidate(context,turns)?.row ?: return
        val id = row.getString("id")
        val prefs = records(context)
        val work = JSONObject(prefs.getString(id,null) ?: return)
        if (!work.optBoolean("parked")) return
        work.remove("parked")
        check(prefs.edit().putString(id,work.toString()).commit())
        enqueue(context,row,row.getString("session"),work,0)
    }

    @Synchronized fun acknowledge(context: Context, id: String, token: String): JSONObject {
        val prefs = records(context)
        val record = JSONObject(prefs.getString(id,null) ?: "{}")
        require(record.optString("state") == "ready" && record.getString("token") == token)
        return JSONObject().put("ok",prefs.edit().putString(id,record.put("unread",false).toString()).commit())
    }

    @Synchronized fun pause(context: Context, id: String, token: String): JSONObject {
        val prefs = records(context)
        val job = JSONObject(prefs.getString(id,null) ?: "{}")
        require(job.optString("state") == "pending" && job.getString("token") == token)
        check(job.optJSONObject("formState")?.has("sent") != true)
        check(prefs.edit().putString(id,job.put("state","paused").toString()).commit())
        live.remove(token)?.cancel()
        context.getSystemService(JobScheduler::class.java)?.cancel(jobId(id))
        wake(context)
        return job
    }

    @Synchronized fun clear(context: Context, id: String) {
        records(context).getString(id,null)?.let {
            val record = JSONObject(it)
            live.remove(record.optString("token"))?.cancel()
            if (record.has("approvalId")) WhaleApprovalGate.close(context,record.getString("approvalId"),"cancelled")
        }
        records(context).edit().remove(id).commit()
        context.getSystemService(JobScheduler::class.java)?.cancel(jobId(id))
    }

    @Synchronized fun authorize(context: Context,pending: WhaleApprovalGate.Pending): WhaleNativeToolRegistry.ToolOutcome {
        val accepted = runCatching {
            val command = JSONObject(pending.argsJson)
            val id = command.getString("queuedTask")
            val row = current(context,pending.sessionId,id) ?: return@runCatching false
            val prefs = records(context)
            val work = JSONObject(prefs.getString(id,null) ?: return@runCatching false)
            require(work.getString("version") == key(row) && work.getString("state") == "approval" &&
                work.getString("approvalId") == pending.id && work.getString("token") == command.getString("token") &&
                work.optInt("completed") == command.getInt("step"))
            val state = work.getJSONObject("formState")
            check(!state.has("sent"))
            state.put("approved",command.put("created",pending.createdAtMs))
            work.remove("approvalId")
            work.remove("summary")
            work.put("state","pending")
            check(prefs.edit().putString(id,work.toString()).commit())
            enqueue(context,row,pending.sessionId,work,0).optString("state") == "pending"
        }.getOrDefault(false)
        return WhaleNativeToolRegistry.ToolOutcome(EntrustForms.TOOL,
            if (accepted) "已确认，核对原页面后继续办理。" else "原任务已变化，未执行。",
            accepted,JSONObject().put("dispatched",false).toString())
    }

    /** A background refresh uses only the original goal and its own scope. Never pass linked facts to search. */
    fun research(context: Context, row: JSONObject, token: String, control: WhaleNativeAgentEngine.RunControl,
                 evidence: JSONArray? = null, progress: (EntrustResearch,Int,Int) -> Unit): String? {
        lateinit var research: EntrustResearch
        research = EntrustResearch(row.getString("research")) { calls,hits -> progress(research,calls,hits) }
        check(research.enabled(context))
        research.restore(evidence)
        control.research = research
        val request = JSONObject().put("goal",row.getString("source"))
            .put("plan",row.getString("checklist")).put("changes",row.optJSONArray("updates") ?: JSONArray())
        if (research.snapshot().length() > 0) request.put("previousEvidence",research.snapshot())
        val result = WhaleNativeAgentEngine(context).send(request.toString(),sessionId="whale-worker-entrust-$token",
            control=control,isInternalWakeup=true)
        if (result.cancelled || result.hitRoundLimit || result.budgetPaused || !research.enabled(context)) return null
        return research.delivery(result.reply)
    }

    fun run(context: Context, extras: PersistableBundle, control: WhaleNativeAgentEngine.RunControl): Boolean {
        val session = requireNotNull(extras.getString("session"))
        val id = requireNotNull(extras.getString("id"))
        val prefs = records(context)
        val row = current(context,session,id) ?: return false
        val token = requireNotNull(extras.getString("token"))
        fun pending(): JSONObject? = prefs.getString(id,null)?.let { JSONObject(it) }?.takeIf {
            it.optString("token") == token && it.optString("version") == key(row) &&
                it.optString("state") == "pending" && current(context,session,id)?.let(::key) == key(row)
        }
        val turn: EntrustQueue.Turn
        val job = synchronized(this) {
            val entry = pending() ?: return false
            if (live.containsKey(token)) return false
            val next = candidate(context,queue(context),id)
            if (live.isNotEmpty() || next == null || next.row.getString("id") != id) {
                prefs.edit().putString(id,entry.put("parked",true).toString()).apply()
                return true
            }
            turn = next
            live[token] = control
            entry.remove("parked")
            prefs.edit().putString(id,entry.toString()).apply()
            entry
        }
        try {
            if (EntrustExecution.running(id)) return true
            var operation = EntrustDispatch.next(row,job)
            val draft = runCatching {
                while (operation != null) {
                    val step = checkNotNull(operation)
                    val index = job.optInt("completed")
                    fun valid() = !control.cancelled.get() && pending() != null && !EntrustExecution.running(id)
                    val result = if (step.has("form")) {
                        fun save(proof: JSONObject? = null,summary: String = "") = synchronized(this) {
                            check(valid())
                            val snapshot = queue(context).single { it.row.getString("id") == id }
                            check(snapshot.versions.toString() == turn.versions.toString() &&
                                snapshot.inputs.length() == (row.optJSONArray("requires")?.length() ?: 0))
                            if (proof != null) {
                                proof.put("queuedTask",id).put("token",token).put("step",index)
                                val approval = WhaleApprovalGate.park(context,session,EntrustForms.TOOL,proof.toString(),summary)
                                job.put("state","approval").put("approvalId",approval).put("summary",summary)
                            }
                            check(prefs.edit().putString(id,job.toString()).commit())
                        }
                        EntrustQueuedForm.run(context,step,job,control,::valid,{ save() },::save)
                            ?: return false
                    } else EntrustDispatch.execute(context,step,control,::valid)
                    synchronized(this) {
                        if (!valid()) return false
                        EntrustDispatch.checkpoint(job,index,result)
                        job.remove("formState")
                        check(prefs.edit().putString(id,job.toString()).commit())
                        operation = EntrustDispatch.next(row,job)
                        // Re-rank after each verified step, including before final synthesis.
                        val turns = queue(context)
                        val next = candidate(context,turns,id)
                        if (next == null || next.row.getString("id") != id || next.versions.toString() != turn.versions.toString()) {
                            prefs.edit().putString(id,job.put("parked",true).toString()).apply()
                            return true
                        }
                    }
                }
                if (EntrustDispatch.direct(row)) EntrustDispatch.delivery(row,job)
                else if (!job.has("research")) {
                    val review = JSONObject(row.toString())
                    job.optJSONArray("observations")?.let { verified ->
                        require(verified.length() == row.getJSONArray("operations").length())
                        review.put("observations",verified)
                    }
                    if (turn.inputs.length() > 0) review.put("dependencies",turn.inputs)
                    val requests = row.optJSONArray("lookups")
                    if (requests != null) {
                        fun guard() {
                            check(pending() != null && !control.cancelled.get() &&
                                !EntrustExecution.running(id) && EntrustMaterials.enabled(context,requests))
                        }
                        val results = EntrustMaterials.collect(context,requests,EntrustExperience.forRow(context,row),::guard)
                        guard()
                        check(EntrustMaterials.values(results).isNotEmpty())
                        review.put("collected",results)
                    }
                    WhaleNativeAgentEngine(context).prepareEntrust(review,control)
                }
                else research(context,row,token,control,job.optJSONArray("evidence")) { research,calls,hits ->
                    synchronized(this) {
                        val latest = checkNotNull(pending())
                        latest.put("queries",calls).put("hits",hits)
                        if (research.channel == "web") latest.put("evidence",research.snapshot())
                        check(prefs.edit().putString(id,latest.toString()).commit())
                    }
                }
            }.getOrNull()
            return synchronized(this) {
                if (control.cancelled.get()) return false
                val latest = pending() ?: return false
                val formState = latest.optJSONObject("formState")
                if (formState?.has("sent") == true) {
                    latest.put("state","uncertain").put("summary","已尝试点击，未能核实结果。请查看原应用，鲸鱼不会重复提交。")
                    check(prefs.edit().putString(id,latest.toString()).commit())
                    return false
                }
                if (formState?.has("approved") == true) {
                    formState.remove("approved")
                    latest.put("state","paused").put("summary","原页面已变化或确认已过期，未点击。")
                    check(prefs.edit().putString(id,latest.toString()).commit())
                    return false
                }
                if (EntrustExecution.running(id)) return true
                if (row.has("requires") || row.has("operations")) {
                    val check = queue(context).firstOrNull { it.row.getString("id") == id } ?: return false
                    if (check.wait != null || turn.versions.toString() != check.versions.toString()) {
                        prefs.edit().putString(id,latest.put("parked",true).toString()).apply()
                        return true
                    }
                }
                latest.remove("retryAt")
                val attempts = latest.optInt("attempts")+1
                latest.put("attempts",attempts)
                if (draft != null) {
                    latest.remove("evidence")
                    latest.optJSONArray("observations")?.let { observations ->
                        val receipt = JSONArray()
                        for (i in 0 until observations.length()) {
                            val result = observations.getJSONObject(i)
                            receipt.put(JSONObject().put("checkedAt",result.getLong("checkedAt")).put("apps",result.optInt("apps")))
                        }
                        latest.put("receipt",receipt)
                        latest.remove("observations")
                    }
                }
                if (draft != null) latest.put("state","ready").put("text",draft).put("unread",true)
                    .put("finishedAt",System.currentTimeMillis())
                else if (attempts >= 3 || (latest.has("research") && latest.has("queries"))) latest.put("state","failed")
                if (latest.optString("state") == "pending") latest.put("retryAt",System.currentTimeMillis() + (30000L shl (attempts-1)))
                check(prefs.edit().putString(id,latest.toString()).commit())
                if (draft != null) runCatching { EntrustLinks.workReady(context,id) }
                if (draft != null && latest.optString("research") == "web") {
                    runCatching { EntrustLinks.signal(context,"result",listOf(id)) }
                }
                latest.optString("state") == "pending"
            }
        } finally { live.remove(token,control) }
    }
}

class EntrustJobService : JobService() {
    private val running = ConcurrentHashMap<Int,WhaleNativeAgentEngine.RunControl>()
    override fun onStartJob(params: JobParameters): Boolean {
        val control = WhaleNativeAgentEngine.RunControl()
        running[params.jobId] = control
        Thread {
            val token = params.extras.getString("links")
            val retry = runCatching {
                if (params.extras.containsKey("replan")) EntrustReplan.run(applicationContext,params.extras,control)
                else if (token != null) EntrustLinks.run(applicationContext,token) { control.cancelled.get() }
                else EntrustWork.run(applicationContext,params.extras,control)
            }.getOrDefault(false)
            if (running.remove(params.jobId,control)) jobFinished(params,retry)
            if (params.extras.containsKey("id")) runCatching { EntrustWork.wake(applicationContext) }
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }
}
