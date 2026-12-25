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
    /** After a failed fetch, wait this long before trying again (offline / no location). */
    const val WEATHER_RETRY_MS = 2 * 60 * 1000L
    /** A real reading older than this is no longer shown; "--°" is more honest. */
    const val WEATHER_MAX_DISPLAY_AGE_MS = 3 * 60 * 60 * 1000L

    @Volatile var memoryWeather: WeatherInfo? = null
    @Volatile var memoryWeatherAt: Long = 0L
    @Volatile var lastWeatherAttemptAt: Long = 0L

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

    /** True when a weather reading recorded at [atMs] is recent enough to display at [nowMs]. Pure — unit-tested. */
    fun isDisplayableWeatherAge(atMs: Long, nowMs: Long): Boolean =
        nowMs - atMs in 0 until WEATHER_MAX_DISPLAY_AGE_MS

    /**
     * Last REAL reading (memory, else disk), shown up to [WEATHER_MAX_DISPLAY_AGE_MS]
     * old. Before any reading exists it is [WeatherInfo.UNKNOWN], never a made-up value.
     * Disk stores the WMO weather code, not a drawable id: resource ids change between
     * builds, so a persisted id could point at the wrong icon after an update.
     */
    fun weather(context: Context, now: Long = System.currentTimeMillis()): WeatherInfo {
        memoryWeather?.let { cached ->
            if (isDisplayableWeatherAge(memoryWeatherAt, now)) return cached
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong("weather_at", 0L)
        val temp = prefs.getString("weather_temp", null)
        val code = prefs.getInt("weather_code", -1)
        if (temp != null && code >= 0 && isDisplayableWeatherAge(at, now)) {
            val isDay = prefs.getBoolean("weather_is_day", true)
            return WeatherInfo(temp, WeatherHelper.getWeatherDrawableRes(code, isDay), code, isDay).also {
                memoryWeather = it
                memoryWeatherAt = at
            }
        }
        return WeatherInfo.UNKNOWN
    }

    /**
     * True when no fetch is needed now: a successful reading within the TTL, or a
     * failed attempt within [WEATHER_RETRY_MS] (so offline does not retry every minute).
     */
    fun weatherFresh(now: Long = System.currentTimeMillis()): Boolean {
        val mem = memoryWeather
        if (mem != null && now - memoryWeatherAt in 0 until WEATHER_TTL_MS) return true
        return now - lastWeatherAttemptAt in 0 until WEATHER_RETRY_MS
    }

    fun markWeatherAttempt(now: Long = System.currentTimeMillis()) {
        lastWeatherAttemptAt = now
    }

    /** Something that can change the result just happened (e.g. location granted). */
    fun resetWeatherBackoff() {
        lastWeatherAttemptAt = 0L
    }

    fun putWeather(context: Context, info: WeatherInfo) {
        val now = System.currentTimeMillis()
        memoryWeather = info
        memoryWeatherAt = now
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("weather_temp", info.temperature)
            .putInt("weather_code", info.code)
            .putBoolean("weather_is_day", info.isDay)
            .putLong("weather_at", now)
            .remove("weather_icon")
            .apply()
    }

    fun shouldRefreshCalendar(now: Long = System.currentTimeMillis()): Boolean {
        if (memoryCalendarFetchedAt == 0L || now < memoryCalendarFetchedAt) return true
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
            expireEndedEvent()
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

    /**
     * Drops the ended event and resets the fetch clock so [shouldRefreshCalendar] is
     * true right away. Without the reset the "no event" 5-minute back-off applied and
     * the next event could appear up to 5 minutes late.
     */
    fun expireEndedEvent() {
        memoryEvent = null
        memoryCalendarFetchedAt = 0L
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
