package com.rudra.one.timeout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Non-exported receiver for the ongoing notification's "Turn off" action.
 * Using a broadcast avoids spinning up a foreground service just to stop it on Android 12–16.
 */
class KeepAwakeStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == KeepAwakeService.ACTION_STOP) {
            KeepAwake.stop(context)
        }
    }
}
