package com.rudra.one.timeout

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.rudra.one.R

/**
 * Invisible trampoline for the Quick Settings tile. A resumed Activity is the one context
 * where Android 12+ (and ColorOS) always allow a foreground-service start and a Settings
 * write, so the tile hands its click to this and it finishes immediately.
 */
class TimeoutToggleActivity : Activity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean(KEY_HANDLED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HANDLED, handled)
    }

    override fun onResume() {
        super.onResume()
        if (!handled) {
            handled = true
            try {
                toast(toggle(this))
            } catch (e: Exception) {
                Log.e(TAG, "Toggle failed", e)
                toast(getString(R.string.keep_awake_failed_toast))
            }
        }
        finish()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG = "TimeoutToggleAct"
        private const val KEY_HANDLED = "handled"

        fun intent(context: Context): Intent = Intent(context, TimeoutToggleActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        )

        /**
         * Shared toggle used by the tile trampoline and the in-app button. Must run in a
         * resumed Activity. Returns the message to show.
         */
        fun toggle(context: Context): String {
            return if (KeepAwake.isActive(context)) {
                when (val r = KeepAwake.stop(context)) {
                    is KeepAwakeEngine.RestoreResult.Restored -> context.getString(
                        R.string.keep_awake_off_restored_toast,
                        KeepAwake.formatTimeoutVerbose(r.timeoutMs),
                    )
                    is KeepAwakeEngine.RestoreResult.Failed -> context.getString(
                        R.string.keep_awake_off_restore_failed_toast,
                        KeepAwake.formatTimeoutVerbose(r.originalMs),
                    )
                    KeepAwakeEngine.RestoreResult.NotOwed -> context.getString(R.string.keep_awake_off_toast)
                }
            } else {
                val started = KeepAwake.start(context)
                when {
                    !started -> context.getString(R.string.keep_awake_failed_toast)
                    !KeepAwake.canDrawOverlays(context) && !KeepAwake.canWriteSettings(context) ->
                        context.getString(R.string.keep_awake_on_weak_toast, KeepAwake.formatEndTime(context))
                    else -> context.getString(R.string.keep_awake_on_toast, KeepAwake.formatEndTime(context))
                }
            }
        }
    }
}
