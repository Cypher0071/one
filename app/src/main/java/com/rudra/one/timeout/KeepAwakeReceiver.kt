package com.rudra.one.timeout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Expiry alarm + boot/update repair. Every action does the same idempotent thing:
 * [KeepAwake.reconcile]. It only ends a session that really has expired (or was cut by a
 * reboot), so a spoofed broadcast to this exported receiver cannot cut a session short.
 */
class KeepAwakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Log.i("KeepAwakeReceiver", "onReceive ${intent?.action}")
        KeepAwake.reconcile(context)
    }
}
