package com.rudra.one.widget

import android.content.Context
import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.WeatherHelper
import com.rudra.one.widget.data.WeatherInfo

/**
 * Process-death-safe cache so plug/unplug never waits on the network or
 * calendar provider. Weather is reused for 10 minutes; agenda for 5.
 */
internal object GlanceCache {
    private const val PREFS = "glance_cache"
    private const val WEATHER_TTL_MS = 10 * 60 * 1000L
    private const val AGENDA_TTL_MS = 5 * 60 * 1000L

    @Volatile var memoryWeather: WeatherInfo? = null
    @Volatile var memoryWeatherAt: Long = 0L
    @Volatile var memoryAgenda: AgendaItem? = null
    @Volatile var memoryAgendaAt: Long = 0L

    fun weather(context: Context, now: Long = System.currentTimeMillis()): WeatherInfo {
        memoryWeather?.let { cached ->
            if (now - memoryWeatherAt < WEATHER_TTL_MS) return cached
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong("weather_at", 0L)
        val temp = prefs.getString("weather_temp", null)
        val icon = prefs.getInt("weather_icon", 0)
        if (temp != null && icon != 0 && now - at < WEATHER_TTL_MS) {
            return WeatherInfo(temp, icon).also {
                memoryWeather = it
                memoryWeatherAt = at
            }
        }
        return memoryWeather ?: WeatherHelper.cachedWeather
    }

    fun weatherFresh(now: Long = System.currentTimeMillis()): Boolean {
        val mem = memoryWeather
        return mem != null && now - memoryWeatherAt < WEATHER_TTL_MS
    }

    fun putWeather(context: Context, info: WeatherInfo) {
        val now = System.currentTimeMillis()
        memoryWeather = info
        memoryWeatherAt = now
        WeatherHelper.cachedWeather = info
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("weather_temp", info.temperature)
            .putInt("weather_icon", info.iconRes)
            .putLong("weather_at", now)
            .apply()
    }

    fun agenda(context: Context, now: Long = System.currentTimeMillis()): AgendaItem? {
        memoryAgenda?.let { cached ->
            if (now - memoryAgendaAt < AGENDA_TTL_MS) return cached
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong("agenda_at", 0L)
        val title = prefs.getString("agenda_title", null)
        if (title.isNullOrEmpty() || now - at >= AGENDA_TTL_MS) return memoryAgenda
        val item = AgendaItem(
            title = title,
            relativeTime = prefs.getString("agenda_when", "") ?: "",
            additionalCount = prefs.getInt("agenda_extra", 0)
        )
        memoryAgenda = item
        memoryAgendaAt = at
        return item
    }

    fun putAgenda(context: Context, item: AgendaItem?) {
        val now = System.currentTimeMillis()
        memoryAgenda = item
        memoryAgendaAt = now
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("agenda_at", now)
        if (item == null) {
            editor.remove("agenda_title").remove("agenda_when").remove("agenda_extra")
        } else {
            editor.putString("agenda_title", item.title)
                .putString("agenda_when", item.relativeTime)
                .putInt("agenda_extra", item.additionalCount)
        }
        editor.apply()
    }
}
