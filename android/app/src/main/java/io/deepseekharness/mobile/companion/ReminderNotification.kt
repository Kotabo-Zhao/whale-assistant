package io.deepseekharness.mobile.companion

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import io.deepseekharness.mobile.AppLanguage
import io.deepseekharness.mobile.R
import io.deepseekharness.mobile.WhaleShortcuts

/** Only a reference travels with the notification. The schedule reads the current row on open. */
internal class ReminderNotification private constructor(
    private val context: Context,
    private val manager: NotificationManager,
    private val recurring: Boolean,
    val title: String,
) {
    fun post(notificationId: Int, id: String?, body: String, linked: Boolean = false) {
        val open = PendingIntent.getActivity(
            context, notificationId, WhaleShortcuts.reminder(context, id, recurring, linked),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val message = NotificationCompat.Builder(context, CompanionReminderHealth.CHANNEL)
            .setSmallIcon(R.drawable.ic_overlay_ball)
            .setContentTitle(title).setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
        manager.notify(if (recurring) "whale-recurring:$id" else null, notificationId, message)
    }

    companion object {
        fun prepare(context: Context, recurring: Boolean): ReminderNotification? {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return null
            if (CompanionReminderHealth.read(context) != CompanionReminderHealth.State.READY) return null
            val strings = AppLanguage.localizedContext(context)
            manager.createNotificationChannel(NotificationChannel(
                CompanionReminderHealth.CHANNEL, strings.getString(R.string.whale_reminder_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ))
            val title = strings.getString(if (recurring) R.string.whale_reminder_repeat else R.string.whale_reminder_title)
            return ReminderNotification(context.applicationContext, manager, recurring, title)
        }
    }
}
