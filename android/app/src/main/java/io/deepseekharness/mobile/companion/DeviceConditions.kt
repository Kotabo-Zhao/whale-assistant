package io.deepseekharness.mobile.companion

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager

internal object DeviceConditions {
    data class Snapshot(
        val batteryPercent: Int,
        val charging: Boolean,
        val powerSave: Boolean,
        val online: Boolean,
        val wifi: Boolean,
    )

    fun read(context: Context): Snapshot = runCatching {
        val app = context.applicationContext
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val powerSave = app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        Snapshot(percent, charging, powerSave, online, wifi)
    }.getOrDefault(Snapshot(100, false, false, true, false))

    fun isOnline(context: Context): Boolean = read(context).online
}
