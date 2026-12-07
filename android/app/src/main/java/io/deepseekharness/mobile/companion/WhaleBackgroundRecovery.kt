package io.deepseekharness.mobile.companion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.deepseekharness.mobile.HarnessKeepAliveService

/**
 * 后台任务在进程被杀之后的恢复入口。
 *
 * 不承诺 Doze 和国产系统下的准时唤醒：进行中拉起前台服务，另外用
 * setAndAllowWhileIdle 排一个恢复闹钟。用户不发下一条消息也会尝试续跑。
 */
internal object WhaleBackgroundRecovery {
    const val ACTION_RECOVER = "io.deepseekharness.mobile.ACTION_WHALE_BG_RECOVER"
    private const val REQUEST_CODE = 42091

    fun onWorkerArmed(context: Context) {
        val app = context.applicationContext
        val outcome = HarnessKeepAliveService.start(app)
        if (outcome != ForegroundStartPolicy.Outcome.STARTED) {
            ActivityLogStore.append(
                app,
                ActivityLogPolicy.Entry(
                    id = "fgs-${outcome.name}-${System.currentTimeMillis()}",
                    at = System.currentTimeMillis(),
                    actor = "agent",
                    what = "前台服务没有拉起来（${outcome.name}）。任务仍在，打开应用后会继续。",
                ),
            )
        }
        arm(app)
    }

    fun kick(context: Context, includeLongTasks: Boolean) {
        val app = context.applicationContext
        val outcome = HarnessKeepAliveService.start(app)
        if (outcome == ForegroundStartPolicy.Outcome.BLOCKED_FROM_BACKGROUND) {
            ActivityLogStore.append(
                app,
                ActivityLogPolicy.Entry(
                    id = "fgs-kick-${System.currentTimeMillis()}",
                    at = System.currentTimeMillis(),
                    actor = "agent",
                    what = "这次仍不能从后台拉起前台服务，等回到前台再续。",
                ),
            )
        }
        Thread({
            runCatching { WhaleSuperagentRelay.resumeInterruptedIfNeeded(app) }
            if (includeLongTasks) {
                runCatching { WorkerRuntimeWake.resumeInterrupted(app) }
            }
            if (runCatching { WhaleSuperagentRelay.hasPersistedWorkers(app) }.getOrDefault(false)) {
                arm(app)
            }
        }, "whale-bg-recover").apply { isDaemon = true }.start()
    }

    fun arm(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = System.currentTimeMillis() + 90_000L
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending(app))
        }.onFailure {
            runCatching { am.set(AlarmManager.RTC_WAKEUP, triggerAt, pending(app)) }
        }
    }

    fun disarm(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pending(app)) }
    }

    private fun pending(app: Context): PendingIntent {
        val intent = Intent(app, WhaleScheduledTaskReceiver::class.java).apply {
            action = ACTION_RECOVER
        }
        return PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
