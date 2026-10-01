package com.rudra.one.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.rudra.one.R
import com.rudra.one.timeout.ScreenTimeoutHelper
import com.rudra.one.timeout.TimeoutToggleActivity

/**
 * Quick Settings Tile that toggles a 30-minute keep-awake session.
 *
 * Clicks never write Settings or start the FGS from this service. ColorOS ignores
 * both from a SystemUI-bound TileService. The click collapses QS and launches
 * [TimeoutToggleActivity], which does the work while resumed.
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
        bindClickToTrampoline()
        updateTileState()
        registerObserver()
    }

    override fun onStopListening() {
        super.onStopListening()
        unregisterObserver()
    }

    override fun onClick() {
        super.onClick()
        // API 34+ uses activityLaunchForClick so SystemUI never delivers onClick.
        // Older ColorOS still lands here: collapse the panel into the trampoline.
        if (isLocked) {
            unlockAndRun { launchTrampoline() }
            return
        }
        launchTrampoline()
    }

    private fun bindClickToTrampoline() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val tile = qsTile ?: return
        try {
            tile.activityLaunchForClick = trampolinePendingIntent()
            tile.updateTile()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to bind tile click to trampoline", e)
        }
    }

    private fun trampolinePendingIntent(): PendingIntent {
        return PendingIntent.getActivity(
            this,
            7101,
            TimeoutToggleActivity.intent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchTrampoline() {
        val intent = TimeoutToggleActivity.intent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(trampolinePendingIntent())
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch timeout trampoline from tile", e)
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
