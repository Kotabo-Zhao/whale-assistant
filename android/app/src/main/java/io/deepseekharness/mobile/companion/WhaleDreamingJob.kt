package io.deepseekharness.mobile.companion

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors

/**
 * 夜间充电 + 设备空闲态自动触发的「做梦（Dreaming）」周期任务，零前台耗时、零日间电量消耗。
 */
internal object WhaleDreamingJob {
    private const val JOB_ID = 780499
    private const val PERIOD_MS = 24L * 60L * 60_000L

    fun schedule(context: Context) {
        val app = context.applicationContext
        if (!WhaleDreamingEngine.isAutoDreamEnabled(app)) return
        runCatching {
            val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(app, WhaleDreamingJobService::class.java))
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            scheduler.schedule(info)
        }
    }

    fun cancel(context: Context) {
        runCatching {
            context.applicationContext.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }
}

class WhaleDreamingJobService : JobService() {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "whale-dreaming-job").apply { isDaemon = true }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        if (!WhaleDreamingEngine.isAutoDreamEnabled(app)) {
            jobFinished(params, false)
            return false
        }
        executor.execute {
            val lockFile = java.io.File(app.noBackupFilesDir, "whale-dream/.consolidate-lock")
            val handle = WhaleDreamLock.tryAcquire(lockFile)
            if (handle != null) {
                val ok = runCatching {
                    WhaleDreamingEngine.run(app, trigger = "nightly_idle")
                }.isSuccess
                if (ok) WhaleDreamLock.releaseSuccess(handle) else WhaleDreamLock.restoreAfterFailure(handle)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
