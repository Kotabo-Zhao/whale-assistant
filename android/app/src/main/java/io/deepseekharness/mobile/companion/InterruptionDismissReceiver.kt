package io.deepseekharness.mobile.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 通知被划掉且没有点开时记一笔，供设置页里的划掉率使用。 */
class InterruptionDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != InterruptionBroker.ACTION_DISMISS) return
        QuietMetricsStore.recordDismiss(context.applicationContext)
    }
}
