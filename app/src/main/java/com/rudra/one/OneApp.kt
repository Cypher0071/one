package com.rudra.one

import android.app.Application
import com.rudra.one.timeout.ScreenTimeoutHelper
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
        if (ScreenTimeoutHelper.isTileActive(this)) {
            ScreenTimeoutHelper.ensureActiveWakeLock(this)
        }
    }
}
