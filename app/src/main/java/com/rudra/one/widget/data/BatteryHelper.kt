package com.rudra.one.widget.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class BatteryInfo(
    val percentage: Int,
    val isCharging: Boolean
)

object BatteryHelper {
    fun getBatteryInfo(context: Context): BatteryInfo {
        val bm = context.getSystemService(BatteryManager::class.java)
        val sticky: Intent? = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        val fromSticky = parseBatteryIntent(sticky)

        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: Int.MIN_VALUE
        val percentage = if (cap in 0..100) cap else fromSticky.percentage
        // Prefer EXTRA_PLUGGED from the sticky broadcast so unplug matches Niagara.
        val charging = if (sticky != null) fromSticky.isCharging else (bm?.isCharging ?: false)
        return BatteryInfo(percentage = percentage, isCharging = charging)
    }

    fun parseBatteryIntent(batteryStatus: Intent?): BatteryInfo {
        val level: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percentage = if (level >= 0 && scale > 0) {
            (level * 100 / scale.toFloat()).toInt()
        } else {
            100
        }

        val plugged: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        // Bolt tracks the cable, not BATTERY_STATUS_*: on ColorOS the status extra
        // can stay CHARGING for a second after unplug, which is why the bolt stuck.
        val isCharging = plugged != 0

        return BatteryInfo(percentage = percentage, isCharging = isCharging)
    }

    fun getBatteryPercentage(context: Context): Int {
        return getBatteryInfo(context).percentage
    }
}
