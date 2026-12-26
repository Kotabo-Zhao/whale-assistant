package io.deepseekharness.mobile.companion

import android.app.AlarmManager
import android.app.PendingIntent
import android.os.Handler
import android.os.Looper

/**
 * Keep the durable wake-up alarm even if the app gets reclaimed. While the process is
 * awake a local callback can deliver sooner than an inexact alarm batch. Both paths
 * send the same immutable broadcast; the receiver must claim the current occurrence.
 * No wake lock, polling loop or additional permission.
 */
internal object ReminderClock {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val callbacks = mutableMapOf<PendingIntent, Tick>()

    private class Tick(val operation: PendingIntent, val at: Long) : Runnable {
        override fun run() {
            synchronized(ReminderClock) {
                if (callbacks[operation] !== this) return
                callbacks.remove(operation)
                if (at > System.currentTimeMillis()) {
                    arm(operation, at)
                    return
                }
            }
            // The receiver also checks the time. A concurrent edit or remove wins.
            runCatching { operation.send() }
        }
    }

    @Synchronized
    fun arm(operation: PendingIntent, at: Long) {
        disarm(operation)
        val delay = (at - System.currentTimeMillis()).coerceAtLeast(0)
        val tick = Tick(operation, at)
        if (handler.postDelayed(tick, delay)) callbacks[operation] = tick
    }

    @Synchronized
    private fun disarm(operation: PendingIntent) {
        callbacks.remove(operation)?.let { handler.removeCallbacks(it) }
    }

    fun schedule(manager: AlarmManager, operation: PendingIntent, at: Long, personal: Boolean = true) {
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        if (personal) arm(operation, at)
    }

    fun cancel(manager: AlarmManager?, operation: PendingIntent) {
        disarm(operation)
        manager?.cancel(operation)
    }
}
