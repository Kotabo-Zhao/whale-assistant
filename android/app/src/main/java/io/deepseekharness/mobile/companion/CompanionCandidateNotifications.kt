package io.deepseekharness.mobile.companion

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.deepseekharness.mobile.R

/** Sends only generic text; candidate content remains in the local record store. */
internal object CompanionCandidateNotifications {
    private const val CHANNEL = "companion_candidates"
    private const val INTERVAL = 30L * 60 * 1000
    private val lock = Any()
    fun due(now: Long, previous: Long): Boolean = now > 0 && (previous <= 0 || (previous <= now && now - previous >= INTERVAL))
    /** A clock rollback starts a fresh cooldown instead of suppressing alerts until the old wall time. */
    fun rebaseAfterClockRollback(now: Long, previous: Long): Long =
        if (now > 0 && previous > now) now else previous
    fun show(context: Context, quiet: Boolean) = synchronized(lock) {
        if (quiet || !CompanionStore(context).candidateNotifications) return@synchronized
        val permission = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@synchronized
        if (!permission || !manager.areNotificationsEnabled()) return@synchronized
        val prefs = context.getSharedPreferences("companion_candidate_alert_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val previous = prefs.getLong("last_sent", 0)
        val rebased = rebaseAfterClockRollback(now, previous)
        if (rebased != previous) prefs.edit().putLong("last_sent", rebased).apply()
        if (!due(now, rebased)) return@synchronized
        val decision = InterruptionBroker.submit(
            context,
            InterruptionPolicy.Request(
                source = "candidate",
                dedupeKey = "candidate:${now / INTERVAL}",
                urgency = InterruptionPolicy.Urgency.NORMAL,
                eventValue = 48,
                title = "鲸鱼娘助手",
                body = "可能有待处理事项，点击查看。",
            ),
        ) { gate ->
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "鲸鱼娘候选事项", NotificationManager.IMPORTANCE_DEFAULT))
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return@submit
            val intent = Intent(context, CompanionActivity::class.java).putExtra("open_notification_candidates", true)
            val open = PendingIntent.getActivity(context, gate.notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val note = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_overlay_ball)
                .setContentTitle("鲸鱼娘助手").setContentText("可能有待处理事项，点击查看。")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
            manager.notify(gate.notificationId, note)
        }
        if (decision.kind != InterruptionPolicy.Kind.DROP) prefs.edit().putLong("last_sent", now).apply()
    }
}
