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
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                // Credential-encrypted storage is still locked; prefs/Settings are
                // unavailable. Defer repair to BOOT_COMPLETED after unlock.
                // Never starts FGS here.
                Log.i(TAG, "Locked boot; deferring session repair until unlock")
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                Log.i(TAG, "Boot/package event; repairing stay-awake session if active")
                try {
                    // allowServiceStart=false: re-assert setting + alarm only, never
                    // start FGS from background (Android 12+ restriction).
                    ScreenTimeoutHelper.ensureActiveSession(context, allowServiceStart = false)
                    ScreenTimeoutHelper.notifyTileService(context)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to repair stay-awake session after boot", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutBoot"
    }
}
