package io.deepseekharness.mobile.companion

/** 电量低或省电模式时暂停非紧急监控；需要模型理解页面时等充电并且连着 Wi-Fi。 */
internal object HeavyWorkPolicy {
    fun monitorPaused(batteryPercent: Int, powerSave: Boolean): Boolean =
        powerSave || batteryPercent in 0..19

    fun modelAllowed(charging: Boolean, wifi: Boolean): Boolean = charging && wifi
}
