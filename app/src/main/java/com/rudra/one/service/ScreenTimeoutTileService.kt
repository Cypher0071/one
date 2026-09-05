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
        ScreenTimeoutHelper.ensureActiveSession(this)
        updateTileState()
        registerObserver()
    }

    override fun onStopListening() {
        super.onStopListening()
        unregisterObserver()
    }

    override fun onClick() {
        super.onClick()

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
        val newTimeout = ScreenTimeoutHelper.toggleTimeout(this)

        if (newTimeout != null) {
            updateTileState()
            val message = if (!wasActive) {
                val verbose = ScreenTimeoutHelper.formatTimeoutVerbose(ScreenTimeoutHelper.TIMEOUT_30M)
                getString(R.string.screen_timeout_set_toast, verbose)
            } else {
                val verbose = ScreenTimeoutHelper.formatTimeoutVerbose(newTimeout)
                getString(R.string.screen_timeout_set_toast, verbose)
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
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
                val subtitle = ScreenTimeoutHelper.formatTimeout(ScreenTimeoutHelper.TIMEOUT_30M)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.label = getString(R.string.tile_screen_timeout_label)
                    tile.subtitle = subtitle
                } else {
                    tile.label = getString(R.string.tile_label_with_value, subtitle)
                }
                tile.contentDescription = getString(R.string.tile_content_desc, subtitle)

                // Ensure hardware WakeLock and alarm are intact if process was restarted
                ScreenTimeoutHelper.ensureActiveSession(this)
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
                    // Tile is active: check if OEM power manager reverted system timeout while listening
                    val current = ScreenTimeoutHelper.getCurrentTimeout(this@ScreenTimeoutTileService)
                    if (!ScreenTimeoutHelper.isExtendedTimeout(current)) {
                        val applied = ScreenTimeoutHelper.getActualAppliedTimeout(this@ScreenTimeoutTileService)
                        Log.i(TAG, "OEM reverted SCREEN_OFF_TIMEOUT to $current ms during active session; restoring $applied ms")
                        ScreenTimeoutHelper.setTimeout(this@ScreenTimeoutTileService, applied)
                    }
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
