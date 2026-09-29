package com.rudra.one.service

import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import com.rudra.one.R
import com.rudra.one.timeout.ScreenTimeoutHelper

/**
 * Quick Settings Tile service that toggles 30-minute screen timeout on click.
 *
 * Realme UI 7 note: the Auto screen off ladder tops out at 30 minutes, so the tile
 * toggles between the user's previous value and 30m. The physical keep-awake WakeLock
 * is owned by the foreground [com.rudra.one.timeout.ScreenStayAwakeService], never here:
 * this service is SystemUI-bound and dies with the QS panel.
 */
class ScreenTimeoutTileService : TileService() {

    private val handler = Handler(Looper.getMainLooper())
    private var timeoutObserver: ContentObserver? = null

    override fun onTileAdded() {
        super.onTileAdded()
        updateTileState()
    }

    override fun onStartListening() {
        super.onStartListening()
        // Background context: re-assert setting + alarm, but never start the FGS here
        // (ForegroundServiceStartNotAllowedException on Android 12+).
        ScreenTimeoutHelper.ensureActiveSession(this, allowServiceStart = false)
        updateTileState()
        registerObserver()
    }

    override fun onStopListening() {
        super.onStopListening()
        unregisterObserver()
    }

    override fun onClick() {
        super.onClick()
        // QS tiles are commonly tapped from the lock screen. Writing system settings and
        // collapsing into Settings both misbehave behind the keyguard, so route through
        // the system unlock challenge first (per TileService docs: isLocked/unlockAndRun).
        if (isLocked) {
            unlockAndRun { handleClick() }
            return
        }
        handleClick()
    }

    private fun handleClick() {
        val wasActive = ScreenTimeoutHelper.isTileActive(this)
        if (!wasActive && ScreenTimeoutHelper.isPowerSaveMode(this)) {
            Toast.makeText(
                this,
                getString(R.string.screen_timeout_power_save_toast),
                Toast.LENGTH_LONG
            ).show()
            updateTileState()
            return
        }

        // User tap = foreground interaction: starting the keep-awake FGS is allowed here.
        // WRITE_SETTINGS is best-effort; the WakeLock session starts either way.
        val newTimeout = ScreenTimeoutHelper.toggleTimeout(this, manageService = true)

        if (newTimeout != null) {
            updateTileState(if (wasActive) newTimeout else null)
            val verbose = if (!wasActive) {
                ScreenTimeoutHelper.formatTimeoutVerbose(ScreenTimeoutHelper.TIMEOUT_30M)
            } else {
                ScreenTimeoutHelper.formatTimeoutVerbose(newTimeout)
            }
            Toast.makeText(
                this,
                getString(R.string.screen_timeout_set_toast, verbose),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                this,
                getString(R.string.screen_timeout_failed_toast),
                Toast.LENGTH_SHORT
            ).show()
            updateTileState()
        }
    }

    private fun updateTileState(overrideTimeout: Int? = null) {
        val tile = qsTile ?: return

        try {
            tile.icon = Icon.createWithResource(this, R.drawable.ic_screen_timeout)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set tile icon", e)
        }

        val isActive = ScreenTimeoutHelper.isTileActive(this)
        val currentSystemTimeout = ScreenTimeoutHelper.getCurrentTimeout(this)

        if (isActive) {
            tile.state = Tile.STATE_ACTIVE
            val remaining = ScreenTimeoutHelper.getRemainingTimeMs(this)
            val mins = ((remaining + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            val subtitle = "${mins}m"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.label = getString(R.string.tile_screen_timeout_label)
                tile.subtitle = subtitle
            } else {
                tile.label = getString(R.string.tile_label_with_value, subtitle)
            }
            tile.contentDescription = getString(R.string.tile_content_desc, subtitle)
        } else {
            tile.state = Tile.STATE_INACTIVE
            val timeout = overrideTimeout ?: currentSystemTimeout
            val formatted = ScreenTimeoutHelper.formatTimeout(timeout)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.label = getString(R.string.tile_screen_timeout_label)
                tile.subtitle = formatted
            } else {
                tile.label = getString(R.string.tile_label_with_value, formatted)
            }
            tile.contentDescription = getString(R.string.tile_content_desc, formatted)
        }

        tile.updateTile()
    }

    private fun registerObserver() {
        if (timeoutObserver != null) return
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (!ScreenTimeoutHelper.isTileActive(this@ScreenTimeoutTileService)) {
                    updateTileState()
                } else {
                    // Active session: let the throttled repair path decide whether the OEM
                    // reverted the setting (avoids observe->write feedback storms).
                    ScreenTimeoutHelper.ensureActiveSession(
                        this@ScreenTimeoutTileService,
                        allowServiceStart = false
                    )
                    updateTileState()
                }
            }
        }
        try {
            val uri = Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT) ?: return
            contentResolver.registerContentObserver(uri, false, observer)
            timeoutObserver = observer
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register ContentObserver for SCREEN_OFF_TIMEOUT", e)
        }
    }

    private fun unregisterObserver() {
        timeoutObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister ContentObserver", e)
            }
            timeoutObserver = null
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutTile"
    }
}
