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
    /** Reads the current sticky battery state. */
    fun getBatteryInfo(context: Context): BatteryInfo {
        val batteryStatus: Intent? = IntentFilter(Intent.ACTION_BATTERY_CHANGED).let { ifilter ->
            context.registerReceiver(null, ifilter)
        }
        return parseBatteryIntent(batteryStatus)
    }

    /** Parses a (possibly sticky/broadcast) ACTION_BATTERY_CHANGED intent. Shared by the
     *  live battery monitor so polling and push paths compute identical results. */
    fun parseBatteryIntent(batteryStatus: Intent?): BatteryInfo {
        val level: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percentage = if (level >= 0 && scale > 0) {
            (level * 100 / scale.toFloat()).toInt()
        } else {
            100
        }

        val status: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: 0
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                plugged != 0

        return BatteryInfo(percentage = percentage, isCharging = isCharging)
    }

    fun getBatteryPercentage(context: Context): Int {
        return getBatteryInfo(context).percentage
    }
}
