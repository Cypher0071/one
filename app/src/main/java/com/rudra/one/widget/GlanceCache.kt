package com.rudra.one.widget

import android.content.Context
import android.text.format.DateFormat
import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.CalendarEventDetails
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
import com.rudra.one.widget.data.WeatherInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-death-safe cache so plug/unplug never waits on the network or
 * calendar provider. Weather is reused for 10 minutes; calendar event timing
 * is evaluated dynamically against the 24hr pre-window and exact end boundary.
 */
internal object GlanceCache {
    private const val PREFS = "glance_cache"
    private const val WEATHER_TTL_MS = 10 * 60 * 1000L
    private const val CALENDAR_EMPTY_REFRESH_MS = 5 * 60 * 1000L
    private const val CALENDAR_STALE_REFRESH_MS = 15 * 60 * 1000L

    @Volatile var memoryWeather: WeatherInfo? = null
    @Volatile var memoryWeatherAt: Long = 0L

    @Volatile var memoryEvent: CalendarEventDetails? = null
    @Volatile var memoryCalendarFetchedAt: Long = 0L

    /**
     * Monotonic calendar-query ids. Overlapping queries (observer burst +
     * periodic refresh) can finish out of order; only the latest claim may
     * publish via putEvent, so an older read can never resurrect stale data.
     * A dropped publish leaves fetchedAt untouched, so the next trigger
     * retries — drops self-heal instead of going stale.
     */
    private val calendarQuerySeq = AtomicLong(0L)

    /** Claim an id for an outgoing calendar query. Atomic — safe across threads. */
    fun claimCalendarQuery(): Long = calendarQuerySeq.incrementAndGet()

    /** True if [gen] is still the latest outstanding calendar query. */
    fun isLatestCalendarQuery(gen: Long): Boolean = gen == calendarQuerySeq.get()

    /**
     * Publish a calendar query result only if [gen] is still the latest
     * outstanding query. Synchronized so the check and the write are atomic:
     * a preempted older query can neither interleave nor resurrect stale data.
     */
    fun publishCalendarResult(context: Context, gen: Long, details: CalendarEventDetails?) {
        synchronized(this) {
            if (gen != calendarQuerySeq.get()) return
            putEvent(context, details)
        }
    }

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

    fun shouldRefreshCalendar(now: Long = System.currentTimeMillis()): Boolean {
        if (memoryCalendarFetchedAt == 0L) return true
        val event = memoryEvent
        if (event == null) {
            return (now - memoryCalendarFetchedAt) >= CALENDAR_EMPTY_REFRESH_MS
        }
        // If event just ended, trigger immediate refresh for the next upcoming event
        if (now >= event.endMs) return true
        return (now - memoryCalendarFetchedAt) >= CALENDAR_STALE_REFRESH_MS
    }

    fun agenda(context: Context, now: Long = System.currentTimeMillis()): AgendaItem? {
        var event = memoryEvent
        if (event == null && memoryCalendarFetchedAt == 0L) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val title = prefs.getString("agenda_title", null)
            val endMs = prefs.getLong("agenda_end", 0L)
            if (!title.isNullOrEmpty() && endMs > now) {
                event = CalendarEventDetails(
                    title = title,
                    startMs = prefs.getLong("agenda_start", 0L),
                    endMs = endMs,
                    isAllDay = prefs.getBoolean("agenda_allday", false),
                    additionalCount = prefs.getInt("agenda_extra", 0)
                )
                memoryEvent = event
                memoryCalendarFetchedAt = prefs.getLong("agenda_fetched_at", now)
            }
        }

        if (event == null) return null

        // 1. If event has ended, disappear immediately
        if (now >= event.endMs) {
            memoryEvent = null
            clearPrefsAgenda(context)
            return null
        }

        // 2. If event starts > 24hr ahead, do not show yet
        val showStartMs = event.startMs - CalendarHelper.PRE_EVENT_WINDOW_MS
        if (now < showStartMs) {
            return null
        }

        // 3. Dynamically evaluate relative time so countdown ticks fresh every minute
        val is24 = try {
            DateFormat.is24HourFormat(context)
        } catch (_: Exception) {
            false
        }
        val relTime = CalendarHelper.formatRelativeTime(
            startMs = event.startMs,
            endMs = event.endMs,
            isAllDay = event.isAllDay,
            nowMs = now,
            is24Hour = is24
        )

        return AgendaItem(
            title = event.title,
            relativeTime = relTime,
            additionalCount = event.additionalCount
        )
    }

    private fun putEvent(context: Context, details: CalendarEventDetails?) {
        val now = System.currentTimeMillis()
        memoryEvent = details
        memoryCalendarFetchedAt = now
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("agenda_fetched_at", now)
        if (details == null) {
            editor.remove("agenda_title")
                .remove("agenda_start")
                .remove("agenda_end")
                .remove("agenda_allday")
                .remove("agenda_extra")
        } else {
            editor.putString("agenda_title", details.title)
                .putLong("agenda_start", details.startMs)
                .putLong("agenda_end", details.endMs)
                .putBoolean("agenda_allday", details.isAllDay)
                .putInt("agenda_extra", details.additionalCount)
        }
        editor.apply()
    }

    private fun clearPrefsAgenda(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("agenda_title")
            .remove("agenda_start")
            .remove("agenda_end")
            .remove("agenda_allday")
            .remove("agenda_extra")
            .apply()
    }
}
