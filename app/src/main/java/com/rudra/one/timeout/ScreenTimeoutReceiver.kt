package com.rudra.one.timeout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver responsible for auto-expiring 30-minute screen timeout sessions
 * and restoring original timeout after expiration or handling device reboot.
 */
class ScreenTimeoutReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d(TAG, "onReceive: action=$action")

        when (action) {
            ACTION_TIMEOUT_EXPIRED -> {
                Log.i(TAG, "Screen timeout 30m duration reached; auto-deactivating and restoring original timeout")
                ScreenTimeoutHelper.deactivate(context)
                ScreenTimeoutHelper.notifyTileService(context)
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Log.i(TAG, "Device restarted or package replaced; ensuring active screen timeout state")
                ScreenTimeoutHelper.ensureActiveSession(context)
                ScreenTimeoutHelper.notifyTileService(context)
            }
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutReceiver"
        const val ACTION_TIMEOUT_EXPIRED = "com.rudra.one.timeout.ACTION_TIMEOUT_EXPIRED"
    }
}
