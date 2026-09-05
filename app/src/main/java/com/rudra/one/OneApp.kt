package com.rudra.one

import android.app.Application
import com.rudra.one.widget.NiagaraGlanceWidgetReceiver

class OneApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NiagaraGlanceWidgetReceiver.ensureMonitor(this)
        NiagaraGlanceWidgetReceiver.pushFast(this)
        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(this)
    }
}
