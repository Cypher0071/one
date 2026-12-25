package com.rudra.one.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import com.rudra.one.R
import com.rudra.one.timeout.KeepAwake
import com.rudra.one.timeout.TimeoutToggleActivity

/**
 * Quick Settings tile for the 30-minute keep-awake session.
 *
 * The class name is kept stable: renaming it would silently remove the tile from the
 * user's Quick Settings panel. Clicks never do the work here (a SystemUI-bound service
 * cannot reliably start a foreground service or write Settings); they launch
 * [TimeoutToggleActivity] instead.
 */
class ScreenTimeoutTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        render()
    }

    override fun onStartListening() {
        super.onStartListening()
        // Pulling down QS is the most frequent entry point: use it to repair state.
        KeepAwake.reconcile(this)
        render()
    }

    override fun onClick() {
        super.onClick()
        // API 34+ normally launches activityLaunchForClick directly; this path covers
        // older versions and OEMs that still deliver onClick.
        if (isLocked) unlockAndRun { launchTrampoline() } else launchTrampoline()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchTrampoline() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(trampolinePendingIntent())
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(TimeoutToggleActivity.intent(this))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not launch trampoline", e)
            Toast.makeText(applicationContext, getString(R.string.keep_awake_failed_toast), Toast.LENGTH_LONG).show()
        }
    }

    private fun trampolinePendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        7101,
        TimeoutToggleActivity.intent(this),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun render() {
        val tile = qsTile ?: return
        try {
            val active = KeepAwake.isActive(this)
            val subtitle = if (active) {
                getString(R.string.tile_subtitle_until, KeepAwake.formatEndTime(this))
            } else {
                getString(R.string.tile_subtitle_off)
            }
            tile.icon = Icon.createWithResource(this, R.drawable.ic_screen_timeout)
            tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = getString(R.string.tile_screen_timeout_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
            tile.contentDescription = "${tile.label}, $subtitle"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // While locked, clear activityLaunchForClick so taps fall through to
                // onClick() -> unlockAndRun { launchTrampoline() }, consistent across API levels.
                tile.activityLaunchForClick = if (isLocked) null else trampolinePendingIntent()
            }
            tile.updateTile()
        } catch (e: Exception) {
            Log.w(TAG, "Tile render failed", e)
        }
    }

    companion object {
        private const val TAG = "ScreenTimeoutTile"
    }
}
