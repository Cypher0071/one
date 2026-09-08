package com.rudra.one.timeout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver for the app-private auto-expire alarm.
 *
 * Declared exported=false: the AlarmManager PendingIntent is an explicit intent created
 * by this app, which is still delivered to non-exported receivers. Keeping it
 * non-exported stops any other app from broadcasting ACTION_TIMEOUT_EXPIRED to kill
 * the user's session. Boot events live in [ScreenTimeoutBootReceiver] instead.
 */
class ScreenTimeoutReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d(TAG, "onReceive: action=$action")

        if (action == ACTION_TIMEOUT_EXPIRED) {
            Log.i(TAG, "Screen timeout 30m duration reached; auto-deactivating and restoring original timeout")
            ScreenTimeoutHelper.deactivate(context)
            ScreenTimeoutHelper.notifyTileService(context)
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutReceiver"
        const val ACTION_TIMEOUT_EXPIRED = "com.rudra.one.timeout.ACTION_TIMEOUT_EXPIRED"
    }
}
