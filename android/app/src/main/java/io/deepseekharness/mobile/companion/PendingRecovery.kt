package io.deepseekharness.mobile.companion

import android.content.Context

/** 后台拉起前台服务被系统拒绝时留下的恢复标记。下次打开应用再续跑，并只说一次。 */
internal object PendingRecovery {
    private const val PREFS = "whale_pending_recovery_v1"
    private const val KEY_REASON = "reason"
    private const val KEY_FAILS = "fails"
    private const val KEY_PROMPTED = "prompted"

    fun mark(context: Context, reason: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fails = prefs.getInt(KEY_FAILS, 0) + 1
        prefs.edit().putString(KEY_REASON, reason.take(80)).putInt(KEY_FAILS, fails).apply()
        QuietMetricsStore.bumpTasks(context, lost = 1)
        ActivityLogStore.append(
            context,
            ActivityLogPolicy.Entry(
                id = "recover-mark-$fails",
                at = System.currentTimeMillis(),
                actor = "agent",
                what = "系统没有允许在后台拉起前台服务（$reason）。任务会在下次打开时继续，没有静默丢掉。",
                interrupted = false,
            ),
        )
    }

    fun onAppForeground(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val reason = prefs.getString(KEY_REASON, null) ?: return
        val fails = prefs.getInt(KEY_FAILS, 1)
        val prompted = prefs.getBoolean(KEY_PROMPTED, false)
        prefs.edit().remove(KEY_REASON).putBoolean(KEY_PROMPTED, true).apply()
        WhaleBackgroundRecovery.kick(app, includeLongTasks = true)
        QuietMetricsStore.bumpTasks(app, recovered = 1)
        ActivityLogStore.append(
            app,
            ActivityLogPolicy.Entry(
                id = "recover-resume-${System.currentTimeMillis()}",
                at = System.currentTimeMillis(),
                actor = "agent",
                what = "打开应用后继续处理被系统打断的任务",
            ),
        )
        if (RecoveryHintPolicy.shouldPrompt(fails, prompted)) {
            InterruptionBroker.submit(
                app,
                InterruptionPolicy.Request(
                    source = "proactive",
                    dedupeKey = "recovery-hint",
                    urgency = InterruptionPolicy.Urgency.NORMAL,
                    eventValue = 78,
                    title = "有个任务被系统打断了",
                    body = "我在这次打开时接着处理。$reason",
                ),
            )
        }
    }
}
