package com.rudra.one.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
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
import com.rudra.one.MainActivity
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
        if (!ScreenTimeoutHelper.hasWriteSettingsPermission(this)) {
            Toast.makeText(
                this,
                getString(R.string.permission_write_settings_toast),
                Toast.LENGTH_LONG
            ).show()
            launchPermissionSettings()
            updateTileState()
            return
        }

        val wasActive = ScreenTimeoutHelper.isTileActive(this)
        // User tap = foreground interaction: starting the keep-awake FGS is allowed here.
        val newTimeout = ScreenTimeoutHelper.toggleTimeout(this, manageService = true)

        if (newTimeout != null) {
            updateTileState()
            val verbose = if (!wasActive) {
                ScreenTimeoutHelper.formatTimeoutVerbose(ScreenTimeoutHelper.getActualAppliedTimeout(this))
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
        val hasPermission = ScreenTimeoutHelper.hasWriteSettingsPermission(this)

        try {
            tile.icon = Icon.createWithResource(this, R.drawable.ic_screen_timeout)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set tile icon", e)
        }

        if (!hasPermission) {
            tile.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.label = getString(R.string.tile_screen_timeout_label)
                tile.subtitle = getString(R.string.tile_permission_needed)
            } else {
                tile.label = getString(R.string.tile_label_need_permission)
            }
            tile.contentDescription = getString(R.string.tile_permission_needed_desc)
        } else {
            val isActive = ScreenTimeoutHelper.isTileActive(this)
            val currentSystemTimeout = ScreenTimeoutHelper.getCurrentTimeout(this)

            if (isActive) {
                tile.state = Tile.STATE_ACTIVE
                // Show the actually-applied value (30m, or clamped 10m on restrictive OEMs),
                // never a hardcoded constant that might not match reality.
                val applied = ScreenTimeoutHelper.getActualAppliedTimeout(this)
                val subtitle = ScreenTimeoutHelper.formatTimeout(applied)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.label = getString(R.string.tile_screen_timeout_label)
                    tile.subtitle = subtitle
                } else {
                    tile.label = getString(R.string.tile_label_with_value, subtitle)
                }
                tile.contentDescription = getString(R.string.tile_content_desc, subtitle)

                // Ensure alarm is intact if the process was restarted (no FGS start here).
                ScreenTimeoutHelper.ensureActiveSession(this, allowServiceStart = false)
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
        }

        tile.updateTile()
    }

    private fun registerObserver() {
        if (timeoutObserver != null) return
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (!ScreenTimeoutHelper.isTileActive(this@ScreenTimeoutTileService)) {
                    val current = ScreenTimeoutHelper.getCurrentTimeout(this@ScreenTimeoutTileService)
                    if (current > 0 && !ScreenTimeoutHelper.isExtendedTimeout(current)) {
                        ScreenTimeoutHelper.saveOriginalTimeout(this@ScreenTimeoutTileService, current)
                    }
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

    private fun getBestWriteSettingsIntent(): Intent {
        val packageIntent = ScreenTimeoutHelper.getManageWriteSettingsIntent(this)
        if (packageIntent.resolveActivity(packageManager) != null) {
            return packageIntent
        }
        val fallbackIntent = ScreenTimeoutHelper.getFallbackWriteSettingsIntent()
        if (fallbackIntent.resolveActivity(packageManager) != null) {
            return fallbackIntent
        }
        return Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchPermissionSettings() {
        val intent = getBestWriteSettingsIntent()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch Settings directly, falling back to MainActivity", e)
            try {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pendingIntent = PendingIntent.getActivity(
                        this,
                        0,
                        mainIntent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pendingIntent)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(mainIntent)
                }
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to open fallback activity", e2)
            }
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutTile"
    }
}
