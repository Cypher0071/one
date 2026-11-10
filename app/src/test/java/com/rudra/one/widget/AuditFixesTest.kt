package com.rudra.one.widget

import com.rudra.one.widget.data.CalendarEventDetails
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
import com.rudra.one.widget.data.WeatherInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression tests for the audit fixes (weather honesty, calendar, cache, manifest). */
class AuditFixesTest {

    @After
    fun resetCache() {
        GlanceCache.memoryWeather = null
        GlanceCache.memoryWeatherAt = 0L
        GlanceCache.lastWeatherAttemptAt = 0L
        GlanceCache.memoryEvent = null
        GlanceCache.memoryCalendarFetchedAt = 0L
    }

    private fun src(path: String): File =
        File("src/main/$path").let { if (it.exists()) it else File("app/src/main/$path") }

    // ---- Weather ----

    @Test
    fun temperatureIsRoundedNotTruncated() {
        assertEquals("27°", WeatherHelper.formatTemperature(26.6))
        assertEquals("26°", WeatherHelper.formatTemperature(26.4))
        assertEquals("27°", WeatherHelper.formatTemperature(26.5))
        assertEquals("-3°", WeatherHelper.formatTemperature(-2.6))
        assertEquals("0°", WeatherHelper.formatTemperature(-0.4))
        assertEquals("0°", WeatherHelper.formatTemperature(0.0))
    }

    @Test
    fun unknownWeatherIsNotAFakeReading() {
        assertEquals(0, WeatherInfo.UNKNOWN.iconRes)
        assertFalse(WeatherInfo.UNKNOWN.temperature.any { it.isDigit() })
    }

    @Test
    fun weatherFresh_successWithinTtl() {
        val now = 10_000_000L
        GlanceCache.memoryWeather = WeatherInfo("27°", 1, 0, true)
        GlanceCache.memoryWeatherAt = now
        assertTrue(GlanceCache.weatherFresh(now + 9 * 60_000L))
        assertFalse(GlanceCache.weatherFresh(now + 11 * 60_000L))
    }

    @Test
    fun weatherFresh_failedAttemptBacksOffThenRetries() {
        val now = 10_000_000L
        assertFalse("never fetched -> fetch", GlanceCache.weatherFresh(now))
        GlanceCache.markWeatherAttempt(now)
        assertTrue("just failed -> back off", GlanceCache.weatherFresh(now + 60_000L))
        assertFalse("back-off over -> retry", GlanceCache.weatherFresh(now + GlanceCache.WEATHER_RETRY_MS))
    }

    @Test
    fun weatherFresh_clockGoingBackwardsDoesNotFreezeRefresh() {
        val now = 10_000_000L
        GlanceCache.memoryWeather = WeatherInfo("27°", 1, 0, true)
        GlanceCache.memoryWeatherAt = now
        GlanceCache.markWeatherAttempt(now)
        assertFalse(GlanceCache.weatherFresh(now - 60 * 60_000L))
    }

    // ---- Calendar ----

    @Test
    fun selectionOnlyIncludesVisibleCalendars() {
        val (selection, args) = CalendarHelper.buildInstanceSelection()
        assertTrue(selection, selection.contains("visible = 1"))
        assertEquals(2, args.size)
    }

    @Test
    fun endedEventForcesImmediateRefresh() {
        val now = 50_000_000L
        GlanceCache.memoryEvent = CalendarEventDetails("Play", now - 3_600_000L, now, false, 0)
        // Fetched 1 minute ago: the 5-minute empty back-off would otherwise apply.
        GlanceCache.memoryCalendarFetchedAt = now - 60_000L
        GlanceCache.expireEndedEvent()
        assertTrue(GlanceCache.shouldRefreshCalendar(now))
    }

    // ---- Manifest / backup ----

    @Test
    fun manifestDropsBroadcastsThatNeverReachManifestReceivers() {
        val manifest = src("AndroidManifest.xml").readText()
        for (dead in listOf(
            "android.intent.action.ACTION_POWER_CONNECTED",
            "android.intent.action.ACTION_POWER_DISCONNECTED",
            "android.intent.action.USER_PRESENT",
            "android.intent.action.DATE_CHANGED"
        )) {
            assertFalse("$dead is never delivered to a manifest receiver", manifest.contains("\"$dead\""))
        }
    }

    @Test
    fun keepAwakeStateIsExcludedFromBackups() {
        val manifest = src("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        val modern = src("res/xml/data_extraction_rules.xml").readText()
        val legacy = src("res/xml/backup_rules.xml").readText()
        for (rules in listOf(modern, legacy)) {
            assertTrue(rules.contains("keep_awake_session.xml"))
            assertTrue(rules.contains("screen_timeout_prefs.xml"))
        }
        // Both cloud backup and device transfer.
        assertEquals(2, Regex("keep_awake_session\\.xml").findAll(modern).count())
    }

    @Test
    fun minuteAlarmDoesNotWakeTheDevice() {
        val receiver = src("java/com/rudra/one/widget/NiagaraGlanceWidgetReceiver.kt").readText()
        assertFalse("Minute tick must not use a wakeup alarm", receiver.contains("AlarmManager.RTC_WAKEUP"))
    }
}
