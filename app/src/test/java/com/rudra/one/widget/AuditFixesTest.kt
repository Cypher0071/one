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

    // ---- Clock rollback ----

    @Test
    fun weatherDisplayAgeRejectsClockRollbackAndExpiry() {
        val at = 10_000_000L
        assertTrue(GlanceCache.isDisplayableWeatherAge(at, at))
        assertTrue(GlanceCache.isDisplayableWeatherAge(at, at + GlanceCache.WEATHER_MAX_DISPLAY_AGE_MS - 1L))
        assertFalse(GlanceCache.isDisplayableWeatherAge(at, at + GlanceCache.WEATHER_MAX_DISPLAY_AGE_MS))
        assertFalse("Clock rollback must not keep stale memory weather", GlanceCache.isDisplayableWeatherAge(at, at - 1L))
    }

    @Test
    fun isFixReusableRejectsClockRollback() {
        val fixAt = 10_000_000L
        assertTrue(WeatherHelper.isFixReusable(fixAt, fixAt))
        assertTrue(WeatherHelper.isFixReusable(fixAt, fixAt + 9 * 60_000L))
        assertFalse(WeatherHelper.isFixReusable(fixAt, fixAt + 10 * 60_000L))
        assertFalse("Clock rollback must not reuse a future-dated fix", WeatherHelper.isFixReusable(fixAt, fixAt - 60_000L))
    }

    @Test
    fun shouldRefreshCalendarTriggersOnClockRollback() {
        val fetchedAt = 50_000_000L
        GlanceCache.memoryEvent = null
        GlanceCache.memoryCalendarFetchedAt = fetchedAt
        assertTrue(GlanceCache.shouldRefreshCalendar(fetchedAt - 1_000L))

        GlanceCache.memoryEvent = CalendarEventDetails("Standup", fetchedAt + 3_600_000L, fetchedAt + 7_200_000L, false, 0)
        assertTrue(GlanceCache.shouldRefreshCalendar(fetchedAt - 1_000L))
    }

    // ---- PendingResult timeout guard ----

    @Test
    fun pendingResultGuardFinishesOnceWhenCompletedBeforeTimeout() {
        var finishes = 0
        var cancelled: Runnable? = null
        var scheduled: Runnable? = null
        val guard = PendingResultGuard(
            finishAction = { finishes += 1 },
            timeoutMs = 6_000L,
            scheduleTimeout = { r, _ -> scheduled = r },
            cancelTimeout = { r -> cancelled = r }
        )
        guard.finish()
        assertEquals(1, finishes)
        assertEquals(scheduled, cancelled)
        // Racing timeout firing after completion must be ignored.
        scheduled?.run()
        guard.finish()
        assertEquals(1, finishes)
    }

    @Test
    fun pendingResultGuardFinishesOnceWhenTimeoutWins() {
        var finishes = 0
        var scheduled: Runnable? = null
        val guard = PendingResultGuard(
            finishAction = { finishes += 1 },
            timeoutMs = 6_000L,
            scheduleTimeout = { r, _ -> scheduled = r },
            cancelTimeout = { }
        )
        scheduled?.run()
        assertEquals(1, finishes)
        // Late normal completion must not call finish() again.
        guard.finish()
        assertEquals(1, finishes)
    }

    // ---- Weather location privacy ----

    @Test
    fun savedCoordsNotReusedAfterPermissionRevocation() {
        assertFalse(WeatherHelper.shouldUseSavedCoords(hasPermission = false))
        assertTrue(WeatherHelper.shouldUseSavedCoords(hasPermission = true))
        val helper = src("java/com/rudra/one/widget/data/WeatherHelper.kt").readText()
        assertTrue(helper.contains("shouldUseSavedCoords(hasLocationPermission(context))"))
        assertTrue(helper.contains(".remove(\"lat\").remove(\"lon\")"))
        assertTrue(helper.contains("lastFix = null"))
        assertTrue(helper.contains("lastFixAt = 0L"))
    }

    // ---- Notification icon & service guards ----

    @Test
    fun glanceNotificationIconIsTransparentRing() {
        val iconFile = src("res/drawable/ic_glance_notif.xml")
        assertTrue("ic_glance_notif.xml must exist", iconFile.exists())
        val xml = iconFile.readText()
        assertTrue(xml.contains("android:width=\"24dp\""))
        assertTrue(xml.contains("android:height=\"24dp\""))
        assertFalse("Notification icon must not draw a full-bleed background rect", Regex("M0,0\\s*[hH]24").containsMatchIn(xml))
        assertFalse("Notification icon must not use an opaque fillColor", xml.contains("android:fillColor=\"#FF", ignoreCase = true))
        assertTrue("Notification icon must stroke a white ring", xml.contains("android:strokeColor=\"#FFFFFFFF\""))

        val service = src("java/com/rudra/one/widget/NiagaraGlanceService.kt").readText()
        assertTrue(service.contains("setSmallIcon(R.drawable.ic_glance_notif)"))
        assertFalse(service.contains("R.drawable.ic_launcher"))
    }

    @Test
    fun glanceServiceSkipsDuplicateStartAndGuardsForegroundFailure() {
        val service = src("java/com/rudra/one/widget/NiagaraGlanceService.kt").readText()
        val startIfBlock = service.substringAfter("fun startIfWidgetsExist(")
        assertTrue(startIfBlock.contains("if (isRunning)"))
        assertTrue(startIfBlock.contains("activeInstance?.ensureCalendarObserver()"))
        assertTrue(startIfBlock.indexOf("if (isRunning)") < startIfBlock.indexOf("startForegroundService(intent)"))

        val onStartBlock = service.substringAfter("override fun onStartCommand(").substringBefore("override fun onDestroy(")
        assertTrue(onStartBlock.contains("if (!foregroundStarted)"))
        assertTrue(onStartBlock.contains("return START_NOT_STICKY"))

        val registerObserverBlock = service.substringAfter("private fun registerCalendarObserver(").substringBefore("private fun unregisterCalendarObserver(")
        assertFalse("registerCalendarObserver should reuse mainHandler", registerObserverBlock.contains("Handler(Looper.getMainLooper())"))
        val unregisterObserverBlock = service.substringAfter("private fun unregisterCalendarObserver(").substringBefore("companion object")
        assertFalse("unregisterCalendarObserver should reuse mainHandler", unregisterObserverBlock.contains("Handler(Looper.getMainLooper())"))
    }

    @Test
    fun providerChangedRefreshesCalendarWithoutSlowWeatherFetch() {
        val receiver = src("java/com/rudra/one/widget/NiagaraGlanceWidgetReceiver.kt").readText()
        val providerBranch = receiver
            .substringAfter("Intent.ACTION_PROVIDER_CHANGED ->")
            .substringBefore("Intent.ACTION_TIME_CHANGED,")
        assertTrue(providerBranch.contains("refreshCalendarAsync(context, guard)"))
        assertFalse("ACTION_PROVIDER_CHANGED must not trigger pushFull/weather fetch", providerBranch.contains("pushFull("))
        assertTrue("goAsync timeout must stay well below 10s", receiver.contains("GO_ASYNC_TIMEOUT_MS = 6_000L"))
        assertTrue("lastForceUpdateAt sentinel 0L must not debounce first boot tick", receiver.contains("lastForceUpdateAt != 0L &&"))
    }

    @Test
    fun calendarObserverUsesMonotonicDebounceAndSafeTeardownOrder() {
        val service = src("java/com/rudra/one/widget/NiagaraGlanceService.kt").readText()
        val observerBlock = service
            .substringAfter("private fun registerCalendarObserver(")
            .substringBefore("private fun unregisterCalendarObserver(")
        assertTrue(observerBlock.contains("SystemClock.elapsedRealtime()"))
        assertTrue(observerBlock.contains("lastCalendarRefreshMs != 0L && elapsed in 0 until 1000L"))
        assertFalse(observerBlock.contains("System.currentTimeMillis()"))

        val onDestroyBlock = service
            .substringAfter("override fun onDestroy(")
            .substringBefore("private fun startForegroundWithNotification(")
        assertTrue(onDestroyBlock.indexOf("isRunning = false") in 0 until onDestroyBlock.indexOf("activeInstance = null"))

        val receiver = src("java/com/rudra/one/widget/NiagaraGlanceWidgetReceiver.kt").readText()
        val forceBranch = receiver
            .substringAfter("ACTION_FORCE_UPDATE ->")
            .substringBefore("Intent.ACTION_PROVIDER_CHANGED ->")
        assertTrue(forceBranch.contains("val app = context.applicationContext"))
        val launchBody = forceBranch.substringAfter("ioScope.launch {").substringBefore("finally {")
        assertFalse("ACTION_FORCE_UPDATE coroutine must not capture broadcast context", Regex("\\bcontext\\b").containsMatchIn(launchBody))
    }
}
