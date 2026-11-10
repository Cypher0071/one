package com.rudra.one

import android.app.Application
import com.rudra.one.timeout.KeepAwake
import com.rudra.one.widget.GlanceRenderer
import com.rudra.one.widget.NiagaraGlanceService
import com.rudra.one.widget.NiagaraGlanceWidgetReceiver

class OneApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GlanceRenderer.preloadFonts(this)
        NiagaraGlanceWidgetReceiver.ensureMonitor(this)
        NiagaraGlanceWidgetReceiver.pushFast(this, force = true)
        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(this)
        NiagaraGlanceService.startIfWidgetsExist(this)
        // Ends an expired session / retries an owed restore. Background-safe: a refused
        // service start is caught and the expiry alarm still ends the session.
        KeepAwake.reconcile(this)
    }
}
