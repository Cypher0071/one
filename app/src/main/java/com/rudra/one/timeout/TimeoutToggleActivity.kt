package com.rudra.one.timeout

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.rudra.one.R

/**
 * Foreground trampoline for the Quick Settings tile.
 *
 * ColorOS/Realme ignore [android.provider.Settings.System] writes and block
 * [android.app.ForegroundServiceStartNotAllowedException] when those calls come from a
 * SystemUI-bound [android.service.quicksettings.TileService]. An Activity that is
 * actually resumed is the supported path: write Auto screen off, start the keep-awake
 * service, toast, then finish.
 */
class TimeoutToggleActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setTurnScreenOn(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (handled) return
        handled = true
        runToggle()
    }

    private fun runToggle() {
        try {
            if (!ScreenTimeoutHelper.hasWriteSettingsPermission(this)) {
                Log.i(TAG, "WRITE_SETTINGS not granted; opening system toggle")
                Toast.makeText(
                    applicationContext,
                    getString(R.string.permission_write_settings_toast),
                    Toast.LENGTH_LONG
                ).show()
                ScreenTimeoutHelper.openWriteSettings(this)
                finish()
                return
            }

            val wasActive = ScreenTimeoutHelper.isTileActive(this)
            val result = ScreenTimeoutHelper.toggleTimeout(this, manageService = true)
            val message = if (result == null) {
                getString(R.string.screen_timeout_failed_toast)
            } else if (wasActive) {
                getString(
                    R.string.screen_timeout_set_toast,
                    ScreenTimeoutHelper.formatTimeoutVerbose(result)
                )
            } else {
                getString(
                    R.string.screen_timeout_set_toast,
                    ScreenTimeoutHelper.formatTimeoutVerbose(ScreenTimeoutHelper.TIMEOUT_30M)
                )
            }
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            ScreenTimeoutHelper.notifyTileService(this)
        } catch (e: Exception) {
            Log.e(TAG, "Tile trampoline toggle failed", e)
            Toast.makeText(
                applicationContext,
                getString(R.string.screen_timeout_failed_toast),
                Toast.LENGTH_LONG
            ).show()
        }
        // Stay resumed briefly so ColorOS actually commits the Settings write
        // before this transparent activity disappears.
        handler.postDelayed({ finish() }, FINISH_DELAY_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TimeoutToggleAct"
        private const val FINISH_DELAY_MS = 250L

        fun intent(context: Context): Intent {
            return Intent(context, TimeoutToggleActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
        }
    }
}
