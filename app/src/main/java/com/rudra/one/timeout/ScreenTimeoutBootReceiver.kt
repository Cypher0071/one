package com.rudra.one.timeout

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Boot-completed receiver for the screen-timeout session.
 *
 * Kept separate from [ScreenTimeoutReceiver] (which handles the app-private auto-expire
 * alarm with exported=false) because BOOT_COMPLETED is an implicit system broadcast and
 * requires an exported receiver.
 *
 * Never starts the foreground keep-awake service here: Android 12+ throws
 * ForegroundServiceStartNotAllowedException for background starts (and Android 15+
 * forbids most FGS launches from BOOT_COMPLETED outright). The system setting is
 * re-asserted and the alarm rescheduled; the service re-attaches on the next
 * user-visible entry point (tile listen, app open).
 */
class ScreenTimeoutBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                Log.i(TAG, "Boot/package event; repairing stay-awake session if active")
                ScreenTimeoutHelper.ensureActiveSession(context, allowServiceStart = false)
                ScreenTimeoutHelper.notifyTileService(context)
            }
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutBoot"
    }
}
