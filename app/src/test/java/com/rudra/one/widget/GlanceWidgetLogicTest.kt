package com.rudra.one.widget

import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GlanceWidgetLogicTest {

    @Test
    fun testGlanceSnapshotEquality() {
        val weather1 = WeatherInfo("25°", 101)
        val weather2 = WeatherInfo("25°", 101)
        val weather3 = WeatherInfo("26°", 101)

        val agenda1 = AgendaItem("Birthday", "tomorrow", 0)
        val agenda2 = AgendaItem("Birthday", "tomorrow", 0)

        val snap1 = GlanceSnapshot("9:48", "Sat, 5 Sept", 61, true, weather1, agenda1)
        val snap2 = GlanceSnapshot("9:48", "Sat, 5 Sept", 61, true, weather2, agenda2)
        val snapDiffTime = GlanceSnapshot("9:49", "Sat, 5 Sept", 61, true, weather1, agenda1)
        val snapDiffWeather = GlanceSnapshot("9:48", "Sat, 5 Sept", 61, true, weather3, agenda1)
        val snapDiffCharging = GlanceSnapshot("9:48", "Sat, 5 Sept", 61, false, weather1, agenda1)

        // Equal snapshots should match (debounces redundant minute render)
        assertEquals("Identical snapshots must be equal to avoid redundant renders", snap1, snap2)

        // Any change must produce inequality
        assertNotEquals("Minute change must trigger new render", snap1, snapDiffTime)
        assertNotEquals("Weather change must trigger new render", snap1, snapDiffWeather)
        assertNotEquals("Charge state change must trigger new render", snap1, snapDiffCharging)
    }

    @Test
    fun testTimerJitterRoundingAcrossMinuteBoundary() {
        // Base time: 10:00:00.000
        val baseMs = 1757066400000L // arbitrary top of minute
        val timeFmt = SimpleDateFormat("H:mm", Locale.US)

        // Exact top of minute
        val exactMs = ((baseMs + 500L) / 1000L) * 1000L
        val expectedMinute = timeFmt.format(Date(exactMs))

        // Timer fires 30ms early (:59.970) due to timer jitter
        val earlyJitterMs = baseMs - 30L
        val roundedEarly = ((earlyJitterMs + 500L) / 1000L) * 1000L
        val formattedEarly = timeFmt.format(Date(roundedEarly))
        assertEquals("30ms early alarm jitter must round to the target minute", expectedMinute, formattedEarly)

        // Timer fires 80ms early (:59.920)
        val early80Ms = baseMs - 80L
        val roundedEarly80 = ((early80Ms + 500L) / 1000L) * 1000L
        val formattedEarly80 = timeFmt.format(Date(roundedEarly80))
        assertEquals("80ms early alarm jitter must round to the target minute", expectedMinute, formattedEarly80)

        // Timer fires 40ms late (:00.040)
        val lateJitterMs = baseMs + 40L
        val roundedLate = ((lateJitterMs + 500L) / 1000L) * 1000L
        val formattedLate = timeFmt.format(Date(roundedLate))
        assertEquals("40ms late trigger must remain on target minute", expectedMinute, formattedLate)
    }

    @Test
    fun testBatteryParsingNullIntent() {
        val info = BatteryHelper.parseBatteryIntent(null)
        assertEquals(100, info.percentage)
        assertEquals(false, info.isCharging)
    }

    @Test
    fun testAgendaItemCount() {
        val agendaNone = AgendaItem("Meeting", "today", 0)
        val agendaExtra = AgendaItem("Meeting", "today", 2)
        assertEquals(0, agendaNone.additionalCount)
        assertEquals(2, agendaExtra.additionalCount)
    }

    @Test
    fun testPrecisionTickerBoundaryCalculation() {
        // Test various times within a minute targeting +10ms offset
        val baseMs = 1757066400000L // arbitrary 10:00:00.000
        val targetNextMs = baseMs + 60_000L + 10L // 10:01:00.010

        // At exactly :00.000
        val nextAtTop = ((baseMs / 60_000L) + 1L) * 60_000L + 10L
        assertEquals(targetNextMs, nextAtTop)

        // At :15.500
        val at15s = baseMs + 15_500L
        val nextAt15s = ((at15s / 60_000L) + 1L) * 60_000L + 10L
        assertEquals(targetNextMs, nextAt15s)
        val delay15s = (nextAt15s - at15s).coerceAtLeast(10L)
        assertEquals(44_510L, delay15s)

        // At :59.980 (20ms before minute change)
        val at59s = baseMs + 59_980L
        val nextAt59s = ((at59s / 60_000L) + 1L) * 60_000L + 10L
        assertEquals(targetNextMs, nextAt59s)
        val delay59s = (nextAt59s - at59s).coerceAtLeast(10L)
        assertEquals(30L, delay59s)
    }

    @Test
    fun testMinuteRolloverAtTargetTick() {
        val baseMs = 1757066400000L // 10:00:00.000
        val timeFmt = SimpleDateFormat("H:mm", Locale.US)

        // At ticker wake-up: 10:01:00.010
        val tickMs = baseMs + 60_000L + 10L
        val roundedMs = ((tickMs + 500L) / 1000L) * 1000L
        val formatted = timeFmt.format(Date(roundedMs))
        val expected = timeFmt.format(Date(baseMs + 60_000L))
        assertEquals("Target tick at :00.010 must format the new minute", expected, formatted)
    }

    @Test
    fun testPreRenderNextMinuteCalculation() {
        val baseMs = 1757066400000L // 10:00:00.000
        val timeFmt = SimpleDateFormat("h:mm", Locale.US)

        // Pre-rendering targeting 10:01:00.010
        val nextTargetMs = baseMs + 60_000L + 10L
        val roundedMs = ((nextTargetMs + 500L) / 1000L) * 1000L
        val preRenderedTime = timeFmt.format(Date(roundedMs))
        val expected = timeFmt.format(Date(baseMs + 60_000L))
        assertEquals("Pre-rendered minute must format 10:01", expected, preRenderedTime)
    }

    @Test
    fun testEventIgnoredWhenMoreThan24HoursAhead() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val baseCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 7, 19, 23, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = baseCal.timeInMillis

        // 1. Ganesh Chaturthi 7 days ahead (Monday, 14 Sept 2026 UTC midnight)
        val ganeshUtcCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 14, 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val rawBegin = ganeshUtcCal.timeInMillis
        val rawEnd = rawBegin + (24 * 3600 * 1000L)

        val ganeshEvent = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Ganesh Chaturthi",
            begin = rawBegin,
            end = rawEnd,
            isAllDay = true
        )

        val result7Days = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            listOf(ganeshEvent),
            nowMs,
            timeZone
        )
        assertEquals("Event 7 days in advance must NOT be displayed", null, result7Days)

        // 2. Timed event 25 hours ahead
        val event25h = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Team Meeting",
            begin = nowMs + (25 * 3600 * 1000L),
            end = nowMs + (26 * 3600 * 1000L),
            isAllDay = false
        )
        val result25h = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            listOf(event25h),
            nowMs,
            timeZone
        )
        assertEquals("Timed event 25 hours ahead must NOT be displayed", null, result25h)
    }

    @Test
    fun testEventStartsShowingWithin24Hours() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val baseCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 7, 19, 23, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = baseCal.timeInMillis

        // Timed event 23 hours ahead
        val event23h = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Interview",
            begin = nowMs + (23 * 3600 * 1000L),
            end = nowMs + (24 * 3600 * 1000L),
            isAllDay = false
        )
        val result23h = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            listOf(event23h),
            nowMs,
            timeZone
        )
        org.junit.Assert.assertNotNull("Event within 24h must be displayed", result23h)
        assertEquals("Interview", result23h!!.title)
    }

    @Test
    fun testTimedEventLifecycleCountdownsAndDisappearance() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val startCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 8, 15, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startMs = startCal.timeInMillis // Target meeting start: 3:00 PM
        val endMs = startMs + (3600 * 1000L) // 1 hr duration: 4:00 PM

        // 1. More than 24h before
        assertEquals(false, com.rudra.one.widget.data.CalendarHelper.isEventActive(startMs, endMs, startMs - (25 * 3600 * 1000L)))

        // 2. Exactly 24h before
        assertEquals(true, com.rudra.one.widget.data.CalendarHelper.isEventActive(startMs, endMs, startMs - (24 * 3600 * 1000L)))

        // 3. 45 minutes before start -> "in 45m"
        val rel45m = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            startMs, endMs, isAllDay = false, nowMs = startMs - (45 * 60 * 1000L), is24Hour = false, timeZone = timeZone
        )
        assertEquals("in 45m", rel45m)

        // 4. 1 minute before start -> "in 1m"
        val rel1m = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            startMs, endMs, isAllDay = false, nowMs = startMs - (60 * 1000L), is24Hour = false, timeZone = timeZone
        )
        assertEquals("in 1m", rel1m)

        // 5. Ongoing (start <= now < end) -> "now"
        val relOngoing = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            startMs, endMs, isAllDay = false, nowMs = startMs + (10 * 60 * 1000L), is24Hour = false, timeZone = timeZone
        )
        assertEquals("now", relOngoing)

        // 6. At event end -> must disappear
        assertEquals("Event must not be active once end is reached", false, com.rudra.one.widget.data.CalendarHelper.isEventActive(startMs, endMs, endMs))

        // 7. After event end -> must disappear
        assertEquals("Event must not be active after end", false, com.rudra.one.widget.data.CalendarHelper.isEventActive(startMs, endMs, endMs + 1000L))
    }

    @Test
    fun testAllDayEventLifecycleAndDisappearance() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")

        // All-day event for 2026-09-14 (Ganesh Chaturthi)
        val ganeshUtcCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 14, 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val rawBegin = ganeshUtcCal.timeInMillis
        val rawEnd = rawBegin + (24 * 3600 * 1000L)

        val (localStart, localEnd) = com.rudra.one.widget.data.CalendarHelper.resolveLocalWindow(
            rawBegin, rawEnd, isAllDay = true, timeZone = timeZone
        )

        // Sept 14 00:00 IST to Sept 15 00:00 IST
        val localCal = java.util.Calendar.getInstance(timeZone).apply { timeInMillis = localStart }
        assertEquals(2026, localCal.get(java.util.Calendar.YEAR))
        assertEquals(java.util.Calendar.SEPTEMBER, localCal.get(java.util.Calendar.MONTH))
        assertEquals(14, localCal.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(0, localCal.get(java.util.Calendar.HOUR_OF_DAY))

        // 24h before start is Sept 13 00:00 IST
        val showStart = localStart - (24 * 3600 * 1000L)

        // On Sept 12 (2 days before) -> not active
        val sept12Ms = showStart - (10 * 3600 * 1000L)
        assertEquals(false, com.rudra.one.widget.data.CalendarHelper.isEventActive(localStart, localEnd, sept12Ms))

        // On Sept 13 (day before, within 24h) -> active, relative is "tomorrow"
        val sept13Ms = showStart + (10 * 3600 * 1000L)
        assertEquals(true, com.rudra.one.widget.data.CalendarHelper.isEventActive(localStart, localEnd, sept13Ms))
        val relSept13 = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            localStart, localEnd, isAllDay = true, nowMs = sept13Ms, is24Hour = false, timeZone = timeZone
        )
        assertEquals("tomorrow", relSept13)

        // On Sept 14 (day of event) -> active, relative is "today"
        val sept14Ms = localStart + (12 * 3600 * 1000L)
        assertEquals(true, com.rudra.one.widget.data.CalendarHelper.isEventActive(localStart, localEnd, sept14Ms))
        val relSept14 = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            localStart, localEnd, isAllDay = true, nowMs = sept14Ms, is24Hour = false, timeZone = timeZone
        )
        assertEquals("today", relSept14)

        // At midnight entering Sept 15 -> disappears!
        assertEquals("All-day event must disappear when the day ends", false, com.rudra.one.widget.data.CalendarHelper.isEventActive(localStart, localEnd, localEnd))

        // On Sept 15 (next day) -> not active
        val sept15Ms = localEnd + (5 * 3600 * 1000L)
        assertEquals(false, com.rudra.one.widget.data.CalendarHelper.isEventActive(localStart, localEnd, sept15Ms))
    }

    @Test
    fun testMultipleEventsSameDayCounts() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val baseCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 7, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = baseCal.timeInMillis

        // 10:00 AM now; events at 12:00 PM, 2:00 PM, and 4:00 PM on the same day
        val event1 = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Standup",
            begin = nowMs + (2 * 3600 * 1000L),
            end = nowMs + (3 * 3600 * 1000L),
            isAllDay = false
        )
        val event2 = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Design Sync",
            begin = nowMs + (4 * 3600 * 1000L),
            end = nowMs + (5 * 3600 * 1000L),
            isAllDay = false
        )
        val event3 = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Wrap-up",
            begin = nowMs + (6 * 3600 * 1000L),
            end = nowMs + (7 * 3600 * 1000L),
            isAllDay = false
        )

        val result = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            listOf(event1, event2, event3),
            nowMs,
            timeZone
        )

        org.junit.Assert.assertNotNull(result)
        assertEquals("Standup", result!!.title)
        assertEquals(2, result.additionalCount)
    }

    @Test
    fun testDuplicateHolidayInstancesDoNotInflateCount() {
        // Oct 2 Gandhi Jayanti copied across holiday calendars: four identical
        // all-day rows must show as one event with no +N.
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val nowCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.OCTOBER, 1, 13, 36, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis
        val utcBegin = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(2026, java.util.Calendar.OCTOBER, 2, 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val utcEnd = utcBegin + (24 * 3600 * 1000L)

        val copies = (1..4).map {
            com.rudra.one.widget.data.RawCalendarEvent(
                title = "Mahatma Gandhi Jayanti",
                begin = utcBegin,
                end = utcEnd,
                isAllDay = true
            )
        }
        val padded = com.rudra.one.widget.data.RawCalendarEvent(
            title = "  Mahatma   Gandhi Jayanti ",
            begin = utcBegin,
            end = utcEnd,
            isAllDay = true
        )

        val result = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            copies + padded,
            nowMs,
            timeZone
        )
        org.junit.Assert.assertNotNull(result)
        assertEquals("Mahatma Gandhi Jayanti", result!!.title)
        assertEquals(0, result.additionalCount)
        val rel = com.rudra.one.widget.data.CalendarHelper.formatRelativeTime(
            result.startMs, result.endMs, isAllDay = true, nowMs = nowMs,
            is24Hour = false, timeZone = timeZone
        )
        assertEquals("tomorrow", rel)
    }

    @Test
    fun testSameTitleDifferentStartTimesStillCounts() {
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val nowCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 7, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis
        val morning = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Standup",
            begin = nowMs + (2 * 3600 * 1000L),
            end = nowMs + (3 * 3600 * 1000L),
            isAllDay = false
        )
        val afternoon = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Standup",
            begin = nowMs + (6 * 3600 * 1000L),
            end = nowMs + (7 * 3600 * 1000L),
            isAllDay = false
        )
        val result = com.rudra.one.widget.data.CalendarHelper.filterEligibleEvents(
            listOf(morning, afternoon),
            nowMs,
            timeZone
        )
        org.junit.Assert.assertNotNull(result)
        assertEquals("Standup", result!!.title)
        assertEquals(1, result.additionalCount)
    }

    @Test
    fun testGlanceCacheRefreshDecisionLogic() {
        val nowMs = 1757250000000L
        try {
            // 1. Initial state (never fetched)
            GlanceCache.memoryEvent = null
            GlanceCache.memoryCalendarFetchedAt = 0L
            assertEquals(true, GlanceCache.shouldRefreshCalendar(nowMs))

            // 2. Active event within window, freshly fetched
            val activeEvent = com.rudra.one.widget.data.CalendarEventDetails(
                title = "Standup",
                startMs = nowMs + (10 * 60 * 1000L),
                endMs = nowMs + (40 * 60 * 1000L),
                isAllDay = false,
                additionalCount = 0
            )
            GlanceCache.memoryEvent = activeEvent
            GlanceCache.memoryCalendarFetchedAt = nowMs
            assertEquals("Recently fetched active event should not require immediate refresh", false, GlanceCache.shouldRefreshCalendar(nowMs + 60_000L))

            // 3. Current event just finished (now >= endMs) -> must refresh immediately!
            assertEquals("When current event ends, shouldRefreshCalendar must return true to fetch next event", true, GlanceCache.shouldRefreshCalendar(activeEvent.endMs))

            // 4. Empty agenda (no event) after 5 minutes -> should re-check
            GlanceCache.memoryEvent = null
            GlanceCache.memoryCalendarFetchedAt = nowMs
            assertEquals("Empty calendar should re-check after 5 minutes", true, GlanceCache.shouldRefreshCalendar(nowMs + (5 * 60 * 1000L) + 10L))
        } finally {
            GlanceCache.memoryEvent = null
            GlanceCache.memoryCalendarFetchedAt = 0L
        }
    }

    @Test
    fun testInstanceSelectionKeepsNullStatusEvents() {
        // Regression: `STATUS != ?` drops NULL rows (plain guest-less "Play" event).
        val (selection, args) = CalendarHelper.buildInstanceSelection()
        assertTrue(
            "Selection must allow NULL status so guest-less events are kept: $selection",
            selection.contains("IS NULL")
        )
        // Both canceled + declined placeholders still present
        assertEquals(2, args.size)
        // Canceled + declined values still filtered
        assertEquals(
            android.provider.CalendarContract.Instances.STATUS_CANCELED.toString(),
            args[0]
        )
        assertEquals(
            android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString(),
            args[1]
        )
    }

    @Test
    fun testPlayAllDayEventShowsTodayAt137amIST() {
        // Exact user scenario: all-day "Play" on Wed 9 Sept, widget at 1:37am IST.
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val nowCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 9, 1, 37, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis

        // All-day Sept 9 stored as UTC midnight -> UTC midnight next day.
        val utcBegin = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 9, 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val utcEnd = utcBegin + (24 * 3600 * 1000L)

        val play = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Play",
            begin = utcBegin,
            end = utcEnd,
            isAllDay = true
        )
        val result = CalendarHelper.filterEligibleEvents(listOf(play), nowMs, timeZone)
        org.junit.Assert.assertNotNull("Play all-day event must be visible at 1:37am IST", result)
        assertEquals("Play", result!!.title)
        val rel = CalendarHelper.formatRelativeTime(
            result.startMs, result.endMs, isAllDay = true, nowMs = nowMs,
            is24Hour = false, timeZone = timeZone
        )
        assertEquals("today", rel)
    }

    @Test
    fun testPlayTimedEventLaterTodayShows() {
        // Timed "Play" at 6pm today, seen at 1:37am: must show (within 24h window).
        val timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        val nowCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 9, 1, 37, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis
        val startCal = java.util.Calendar.getInstance(timeZone).apply {
            set(2026, java.util.Calendar.SEPTEMBER, 9, 18, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startMs = startCal.timeInMillis
        val endMs = startMs + (2 * 3600 * 1000L)

        val play = com.rudra.one.widget.data.RawCalendarEvent(
            title = "Play", begin = startMs, end = endMs, isAllDay = false
        )
        val result = CalendarHelper.filterEligibleEvents(listOf(play), nowMs, timeZone)
        org.junit.Assert.assertNotNull("Play timed event later today must be visible", result)
        assertEquals("Play", result!!.title)
        assertTrue(CalendarHelper.isEventActive(startMs, endMs, nowMs))
    }

    @Test
    fun testWidgetProviderXmlConfiguration() {
        val file = java.io.File("src/main/res/xml/niagara_glance_widget_info.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/xml/niagara_glance_widget_info.xml")
        }
        assertTrue("niagara_glance_widget_info.xml must exist", file.exists())
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(file)
        val root = doc.documentElement
        assertEquals("appwidget-provider", root.nodeName)
        assertEquals("4", root.getAttribute("android:targetCellWidth"))
        assertEquals("1", root.getAttribute("android:targetCellHeight"))
        assertEquals("180dp", root.getAttribute("android:minWidth"))
        assertEquals("48dp", root.getAttribute("android:minHeight"))
        assertEquals("140dp", root.getAttribute("android:minResizeWidth"))
        assertEquals("40dp", root.getAttribute("android:minResizeHeight"))
        assertEquals("@layout/widget_niagara_glance_initial", root.getAttribute("android:initialLayout"))
        assertEquals("@drawable/widget_preview", root.getAttribute("android:previewImage"))
        assertEquals("@layout/widget_niagara_glance_preview", root.getAttribute("android:previewLayout"))
        assertEquals("home_screen", root.getAttribute("android:widgetCategory"))
        assertEquals("@string/widget_description", root.getAttribute("android:description"))
    }

    @Test
    fun testWidgetLayoutZeroPaddingConfiguration() {
        val file = java.io.File("src/main/res/layout/widget_niagara_glance.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance.xml")
        }
        assertTrue("widget_niagara_glance.xml must exist", file.exists())
        val xml = file.readText()
        assertTrue("Root paddingTop must be 0dp for minimal vertical padding", xml.contains("android:paddingTop=\"0dp\""))
        assertTrue("Root paddingBottom must be 0dp for minimal vertical padding", xml.contains("android:paddingBottom=\"0dp\""))
        assertTrue("glance_agenda marginTop must be 4.6dp for compact nesting", xml.contains("android:layout_marginTop=\"4.6dp\""))
    }

    @Test
    fun testWidgetPreviewLayoutUsesImageNotRawTextViews() {
        val file = java.io.File("src/main/res/layout/widget_niagara_glance_preview.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance_preview.xml")
        }
        assertTrue("widget_niagara_glance_preview.xml must exist", file.exists())
        val xml = file.readText()
        assertTrue("Preview layout must use ImageView for cross-process font fidelity", xml.contains("<ImageView"))
        assertTrue("Preview layout must reference widget_preview drawable", xml.contains("@drawable/widget_preview"))
        assertTrue("Preview layout must NOT use raw TextViews that drop custom font", !xml.contains("<TextView"))
    }

    @Test
    fun testWidgetPreviewPngExistsAndValid() {
        val file = java.io.File("src/main/res/drawable-nodpi/widget_preview.png").let {
            if (it.exists()) it else java.io.File("app/src/main/res/drawable-nodpi/widget_preview.png")
        }
        assertTrue("widget_preview.png must exist in drawable-nodpi", file.exists())
        assertTrue("widget_preview.png must not be empty", file.length() > 5000L)
    }

    @Test
    fun testResolveClockSpWithoutAgenda() {
        assertEquals(68f, GlanceRenderer.resolveClockSp(0, hasAgenda = false))
        assertEquals(68f, GlanceRenderer.resolveClockSp(70, hasAgenda = false))
        assertEquals(68f, GlanceRenderer.resolveClockSp(55, hasAgenda = false))
        assertEquals(51.7f, GlanceRenderer.resolveClockSp(50, hasAgenda = false))
        assertEquals(51.7f, GlanceRenderer.resolveClockSp(40, hasAgenda = false))
    }

    @Test
    fun testResolveClockSpWithAgenda() {
        // Agenda mode steps down from 68sp to 60sp (not 1x 50sp): the 3-row
        // stack intentionally grows into the cell's dead space.
        assertEquals(60f, GlanceRenderer.resolveClockSp(0, hasAgenda = true))
        assertEquals(60f, GlanceRenderer.resolveClockSp(70, hasAgenda = true))
        assertEquals(60f, GlanceRenderer.resolveClockSp(65, hasAgenda = true))
        // Ultra-tight manual resize (<= 61dp) uses 40.8sp
        assertEquals(40.8f, GlanceRenderer.resolveClockSp(60, hasAgenda = true))
        assertEquals(40.8f, GlanceRenderer.resolveClockSp(50, hasAgenda = true))
        // Host reports CELL height (>= 80dp), not content height: agenda must
        // still use the stepped-down 60sp so the 3-row stack fills the cell.
        assertEquals(60f, GlanceRenderer.resolveClockSp(80, hasAgenda = true))
        assertEquals(60f, GlanceRenderer.resolveClockSp(120, hasAgenda = true))
        assertEquals(60f, GlanceRenderer.resolveClockSp(95, hasAgenda = true))
    }

    @Test
    fun testResolveRowSpStepsDownWithAgenda() {
        assertEquals(18.4f, GlanceRenderer.resolveRowSp(false))
        assertEquals(18f, GlanceRenderer.resolveRowSp(true))
    }

    @Test
    fun testAgendaDateTopMarginFillsDeadSpace() {
        assertEquals(16f, GlanceRenderer.resolveDateTopMarginDp(false))
        assertEquals(13f, GlanceRenderer.resolveDateTopMarginDp(true))
    }

    @Test
    fun testEllipsizeAgendaKeepsShortTitleUntouched() {
        val measure: (String) -> Float = { it.length.toFloat() * 10f }
        assertEquals("Play · today", GlanceRenderer.ellipsizeAgendaText("Play", " · today", 500f, measure))
        // Exact-fit boundary must not truncate (ceil-equal counts as fits)
        assertEquals("Play · today", GlanceRenderer.ellipsizeAgendaText("Play", " · today", 120f, measure))
    }

    @Test
    fun testEllipsizeAgendaClipsTitleKeepsSuffixVisible() {
        val measure: (String) -> Float = { it.length.toFloat() * 10f }
        // Budget 200px: suffix " · 11:30 pm" is 110px, "…" is 10px -> 8 title chars survive
        assertEquals(
            "Cancel G… · 11:30 pm",
            GlanceRenderer.ellipsizeAgendaText("Cancel Google one subscription", " · 11:30 pm", 200f, measure)
        )
        // Extra-count suffix stays intact too
        assertEquals(
            "Cancel G… · 11:30 pm +2",
            GlanceRenderer.ellipsizeAgendaText("Cancel Google one subscription", " · 11:30 pm +2", 230f, measure)
        )
    }

    @Test
    fun testEllipsizeAgendaDegenerateWidths() {
        val measure: (String) -> Float = { it.length.toFloat() * 10f }
        // Empty title with fitting suffix passes through
        assertEquals(" · today", GlanceRenderer.ellipsizeAgendaText("", " · today", 500f, measure))
        // Absurdly narrow: title gives way entirely but suffix survives with ellipsis
        assertEquals("… · today", GlanceRenderer.ellipsizeAgendaText("Long event title here", " · today", 90f, measure))
    }

    @Test
    fun testEllipsizeToWidthGeneric() {
        val measure: (String) -> Float = { it.length.toFloat() * 10f }
        assertEquals("abc", GlanceRenderer.ellipsizeToWidth("abc", 30f, measure))
        assertEquals("a…", GlanceRenderer.ellipsizeToWidth("abc", 29f, measure))
        assertEquals("ab…", GlanceRenderer.ellipsizeToWidth("abcdef", 39f, measure))
        assertEquals("", GlanceRenderer.ellipsizeToWidth("", 100f, measure))
        assertEquals("…", GlanceRenderer.ellipsizeToWidth("abc", 0f, measure))
    }

    @Test
    fun testEffectiveWidgetWidthCalculation() {
        // Both minW and maxW equal
        assertEquals(360, GlanceRenderer.resolveEffectiveWidth(360, 360))

        // maxW is landscape width (> 600dp), minW is actual portrait width
        assertEquals(360, GlanceRenderer.resolveEffectiveWidth(360, 800))

        // Only minW set (maxW = 0)
        assertEquals(320, GlanceRenderer.resolveEffectiveWidth(320, 0))

        // Only maxW set (minW = 0)
        assertEquals(340, GlanceRenderer.resolveEffectiveWidth(0, 340))

        // Neither set
        assertEquals(0, GlanceRenderer.resolveEffectiveWidth(0, 0))
    }

    @Test
    fun testPickLargestPortraitWidthIgnoresXmlMinAndLandscape() {
        // XML minWidth (180) + real 4-wide cell: use the real cell, not the min.
        assertEquals(360, GlanceRenderer.pickLargestPortraitWidthDp(listOf(180f, 360f)))
        // Landscape dump (~800dp) must not win over portrait.
        assertEquals(320, GlanceRenderer.pickLargestPortraitWidthDp(listOf(320f, 800f)))
        // Empty / nonsense
        assertEquals(0, GlanceRenderer.pickLargestPortraitWidthDp(emptyList()))
        assertEquals(0, GlanceRenderer.pickLargestPortraitWidthDp(listOf(0f, 900f)))
    }

    @Test
    fun testResolveAgendaWidgetWidthUsesScreenWhenHostUnderReports() {
        // Niagara often reports 0 or a ~290dp worst-case; the glance cell is
        // the portrait screen. Use the larger so the title fills the right side.
        assertEquals(360f, GlanceRenderer.resolveAgendaWidgetWidthDp(0, 360f), 0.01f)
        assertEquals(360f, GlanceRenderer.resolveAgendaWidgetWidthDp(290, 360f), 0.01f)
        assertEquals(360f, GlanceRenderer.resolveAgendaWidgetWidthDp(0, 0f), 0.01f)
        // Host-reported larger than screen (e.g. a wide cell) is kept, capped.
        assertEquals(400f, GlanceRenderer.resolveAgendaWidgetWidthDp(400, 360f), 0.01f)
        assertEquals(600f, GlanceRenderer.resolveAgendaWidgetWidthDp(800, 360f), 0.01f)
    }

    @Test
    fun testPickFreshProviderPrefersNetwork() {
        // Network first: fast, indoor, suits coarse accuracy
        assertEquals("network", com.rudra.one.widget.data.WeatherHelper.pickFreshProvider(true, true))
        assertEquals("network", com.rudra.one.widget.data.WeatherHelper.pickFreshProvider(true, false))
        // GPS only when network is off
        assertEquals("gps", com.rudra.one.widget.data.WeatherHelper.pickFreshProvider(false, true))
        // Nothing enabled -> caller falls back to last-known chain
        assertEquals(null, com.rudra.one.widget.data.WeatherHelper.pickFreshProvider(false, false))
    }

    @Test
    fun testCalendarQueryGenerationLatestWins() {
        val first = GlanceCache.claimCalendarQuery()
        assertEquals(true, GlanceCache.isLatestCalendarQuery(first))
        val second = GlanceCache.claimCalendarQuery()
        assertEquals(true, second > first)
        // Older overlapping query must not publish over the newer one
        assertEquals(false, GlanceCache.isLatestCalendarQuery(first))
        assertEquals(true, GlanceCache.isLatestCalendarQuery(second))
    }

    @Test
    fun testFixReuseBoundary() {
        // 10-min reuse window: fresh inside, stale at the boundary
        assertEquals(true, com.rudra.one.widget.data.WeatherHelper.isFixReusable(0L, 599_999L))
        assertEquals(false, com.rudra.one.widget.data.WeatherHelper.isFixReusable(0L, 600_000L))
        assertEquals(false, com.rudra.one.widget.data.WeatherHelper.isFixReusable(0L, 3_600_000L))
    }

    @Test
    fun testEllipsizeAgendaTrimsTrailingSpaces() {
        val measure: (String) -> Float = { it.length.toFloat() * 10f }
        assertEquals("Dentist · 6 pm", GlanceRenderer.ellipsizeAgendaText("Dentist   ", " · 6 pm", 500f, measure))
    }

    @Test
    fun testWidgetPaddingEndMatchesAgendaWidthBudget() {
        val file = java.io.File("src/main/res/layout/widget_niagara_glance.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance.xml")
        }
        assertTrue("widget_niagara_glance.xml must exist", file.exists())
        val xml = file.readText()
        // Locks the WIDGET_PADDING_END_DP budget constant used for agenda truncation
        assertTrue("glance layout paddingEnd must be 20dp", xml.contains("android:paddingEnd=\"20dp\""))
    }

    @Test
    fun testEffectiveWidgetHeightCalculation() {
        // Both minH and maxH equal
        assertEquals(65, GlanceRenderer.resolveEffectiveHeight(65, 65))

        // maxH is screen height (> 350dp), minH is actual widget height
        assertEquals(60, GlanceRenderer.resolveEffectiveHeight(60, 850))

        // Only minH set (maxH = 0)
        assertEquals(72, GlanceRenderer.resolveEffectiveHeight(72, 0))

        // Only maxH set (minH = 0)
        assertEquals(68, GlanceRenderer.resolveEffectiveHeight(0, 68))

        // Neither set
        assertEquals(0, GlanceRenderer.resolveEffectiveHeight(0, 0))
    }

    @Test
    fun testPreviewLayoutNoArtificialPadding() {
        val file = java.io.File("src/main/res/layout/widget_niagara_glance_preview.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance_preview.xml")
        }
        assertTrue("widget_niagara_glance_preview.xml must exist", file.exists())
        val xml = file.readText()
        assertTrue("Preview layout must not have padding attribute", !xml.contains("android:padding=\""))
        assertTrue("Preview layout ImageView must match parent width", xml.contains("android:layout_width=\"match_parent\""))
    }

    @Test
    fun testManifestAppWidgetUpdateIntentFilterHasNoDataConstraints() {
        val file = java.io.File("src/main/AndroidManifest.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/AndroidManifest.xml")
        }
        assertTrue("AndroidManifest.xml must exist", file.exists())

        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(file)

        val receivers = doc.getElementsByTagName("receiver")
        var widgetReceiverElem: org.w3c.dom.Element? = null
        for (i in 0 until receivers.length) {
            val elem = receivers.item(i) as org.w3c.dom.Element
            if (elem.getAttribute("android:name") == ".widget.NiagaraGlanceWidgetReceiver") {
                widgetReceiverElem = elem
                break
            }
        }
        assertTrue("NiagaraGlanceWidgetReceiver must be declared in AndroidManifest", widgetReceiverElem != null)
        val receiver = widgetReceiverElem!!

        // Verify meta-data for AppWidget provider
        val metaDataList = receiver.getElementsByTagName("meta-data")
        var hasProviderMeta = false
        for (i in 0 until metaDataList.length) {
            val meta = metaDataList.item(i) as org.w3c.dom.Element
            if (meta.getAttribute("android:name") == "android.appwidget.provider" &&
                meta.getAttribute("android:resource") == "@xml/niagara_glance_widget_info") {
                hasProviderMeta = true
                break
            }
        }
        assertTrue("Receiver must declare android.appwidget.provider meta-data", hasProviderMeta)

        // Find all intent-filters that are direct children of the receiver
        val intentFilters = mutableListOf<org.w3c.dom.Element>()
        val children = receiver.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is org.w3c.dom.Element && node.nodeName == "intent-filter") {
                intentFilters.add(node)
            }
        }
        assertTrue("Receiver must have at least one intent-filter", intentFilters.isNotEmpty())

        // Verify receiver is exported so AppWidgetService can deliver broadcasts
        assertEquals("true", receiver.getAttribute("android:exported"))

        // Verify general system broadcasts filter has NO data tags either
        val generalFilters = intentFilters.filter { filter ->
            val actions = filter.getElementsByTagName("action")
            (0 until actions.length).any {
                (actions.item(it) as org.w3c.dom.Element).getAttribute("android:name") == "com.rudra.one.widget.ACTION_FORCE_UPDATE"
            }
        }
        assertEquals("General broadcast filter must exist", 1, generalFilters.size)
        assertEquals(
            "General broadcast filter MUST NOT contain <data> tags (all carry null data URI)",
            0,
            generalFilters[0].getElementsByTagName("data").length
        )

        // Find filter containing APPWIDGET_UPDATE
        val appWidgetFilters = intentFilters.filter { filter ->
            val actions = filter.getElementsByTagName("action")
            (0 until actions.length).any {
                (actions.item(it) as org.w3c.dom.Element).getAttribute("android:name") == "android.appwidget.action.APPWIDGET_UPDATE"
            }
        }
        assertEquals("There should be exactly one intent-filter for APPWIDGET_UPDATE", 1, appWidgetFilters.size)
        val appWidgetFilter = appWidgetFilters[0]

        // CRITICAL INVARIANT: APPWIDGET_UPDATE intent-filter MUST NOT have any <data> tags!
        // Android IntentFilter data test: an Intent with no data URI only matches a filter
        // if the filter specifies no URIs. If <data> is present, AppWidgetService / PackageManager
        // fails intent matching and Niagara Launcher / widget pickers cannot discover the widget!
        val appWidgetDataElements = appWidgetFilter.getElementsByTagName("data")
        assertEquals(
            "APPWIDGET_UPDATE intent-filter MUST NOT contain any <data> tags! Having <data> breaks widget discovery across all launchers",
            0,
            appWidgetDataElements.length
        )

        // Verify provider changed is isolated in its own filter with calendar data URI
        val providerChangedFilters = intentFilters.filter { filter ->
            val actions = filter.getElementsByTagName("action")
            (0 until actions.length).any {
                (actions.item(it) as org.w3c.dom.Element).getAttribute("android:name") == "android.intent.action.PROVIDER_CHANGED"
            }
        }
        assertEquals("PROVIDER_CHANGED must have its own intent-filter", 1, providerChangedFilters.size)
        val pcDataElements = providerChangedFilters[0].getElementsByTagName("data")
        assertTrue("PROVIDER_CHANGED intent-filter must specify data URI", pcDataElements.length > 0)
        val pcData = pcDataElements.item(0) as org.w3c.dom.Element
        assertEquals("content", pcData.getAttribute("android:scheme"))
        assertEquals("com.android.calendar", pcData.getAttribute("android:host"))
    }

    @Test
    fun testKeepXmlPreservesWidgetPreviewResources() {
        val file = java.io.File("src/main/res/xml/keep.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/xml/keep.xml")
        }
        assertTrue("keep.xml must exist", file.exists())
        val xml = file.readText()
        assertTrue("keep.xml must preserve widget_niagara_glance", xml.contains("@layout/widget_niagara_glance"))
        assertTrue("keep.xml must preserve widget_niagara_glance_initial", xml.contains("@layout/widget_niagara_glance_initial"))
        assertTrue("keep.xml must preserve widget_niagara_glance_preview", xml.contains("@layout/widget_niagara_glance_preview"))
        assertTrue("keep.xml must preserve widget_preview", xml.contains("@drawable/widget_preview"))
        assertTrue("keep.xml must preserve weather icons", xml.contains("@drawable/ic_weather_*"))
        assertTrue("keep.xml must preserve charging icon", xml.contains("@drawable/ic_glance_charging"))
        assertTrue("keep.xml must preserve fonts", xml.contains("@font/*"))
    }

    @Test
    fun testWidgetPaddingStartAlignsWithAppList() {
        val glanceFile = java.io.File("src/main/res/layout/widget_niagara_glance.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance.xml")
        }
        assertTrue("widget_niagara_glance.xml must exist", glanceFile.exists())
        val glanceXml = glanceFile.readText()
        assertTrue("glance layout paddingStart must be 45dp to align with app list", glanceXml.contains("android:paddingStart=\"45dp\""))

        val initialFile = java.io.File("src/main/res/layout/widget_niagara_glance_initial.xml").let {
            if (it.exists()) it else java.io.File("app/src/main/res/layout/widget_niagara_glance_initial.xml")
        }
        assertTrue("widget_niagara_glance_initial.xml must exist", initialFile.exists())
        val initialXml = initialFile.readText()
        assertTrue("initial layout paddingStart must be 45dp to prevent drop shift", initialXml.contains("android:paddingStart=\"45dp\""))
    }

    @Test
    fun testClockRenderingUsesFontMetricsAndCropClockInk() {
        val rendererFile = java.io.File("src/main/java/com/rudra/one/widget/GlanceRenderer.kt").let {
            if (it.exists()) it else java.io.File("app/src/main/java/com/rudra/one/widget/GlanceRenderer.kt")
        }
        assertTrue("GlanceRenderer.kt must exist", rendererFile.exists())
        val code = rendererFile.readText()

        // renderText preserves natural font metrics (descent - ascent) so row text descenders never clip
        assertTrue("renderText must calculate height using font metrics descent - ascent",
            code.contains("val fm = paint.fontMetrics") &&
            code.contains("val height = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(1)") &&
            code.contains("Canvas(bmp).drawText(text, 0f, -fm.ascent, paint)"))

        // Clock vertical whitespace is trimmed safely by pixel scan in cropClockInk,
        // not via getTextBounds or the removed tightVertical flag
        assertTrue("GlanceRenderer must trim clock whitespace via cropClockInk",
            code.contains("private fun cropClockInk(bmp: Bitmap): Bitmap") &&
            code.contains("cropClockInk(renderText("))
        assertTrue("GlanceRenderer must not use tightVertical", !code.contains("tightVertical"))
        assertTrue("GlanceRenderer must not strip clock descent via getTextBounds", !code.contains("getTextBounds"))
    }

    @Test
    fun testShouldShowWeatherIcon() {
        assertEquals(false, GlanceRenderer.shouldShowWeatherIcon(0))
        assertEquals(true, GlanceRenderer.shouldShowWeatherIcon(123))
    }

    @Test
    fun testGlanceRendererThreadSafetyAndWeatherIconVisibilityGuards() {
        val rendererFile = java.io.File("src/main/java/com/rudra/one/widget/GlanceRenderer.kt").let {
            if (it.exists()) it else java.io.File("app/src/main/java/com/rudra/one/widget/GlanceRenderer.kt")
        }
        assertTrue("GlanceRenderer.kt must exist", rendererFile.exists())
        val code = rendererFile.readText()

        assertTrue("GlanceRenderer must declare cacheLock", code.contains("private val cacheLock = Any()"))
        val syncCount = Regex("""synchronized\s*\(\s*cacheLock\s*\)""").findAll(code).count()
        assertTrue("GlanceRenderer must guard cache operations with synchronized(cacheLock)", syncCount >= 6)

        val forbiddenUnwraps = listOf(
            "cachedDateBmp!!",
            "cachedBatteryBmp!!",
            "cachedWeatherBmp!!",
            "cachedWeatherIconBmp!!",
            "cachedAgendaBmp!!",
            "agenda!!"
        )
        for (expr in forbiddenUnwraps) {
            assertTrue("GlanceRenderer must not force-unwrap $expr", !code.contains(expr))
        }

        assertTrue(
            "GlanceRenderer must gate weather icon rendering with shouldShowWeatherIcon(iconRes)",
            code.contains("if (shouldShowWeatherIcon(iconRes))")
        )
        assertTrue(
            "GlanceRenderer must toggle glance_weather_icon visibility between VISIBLE and GONE",
            code.contains("views.setViewVisibility(R.id.glance_weather_icon, View.VISIBLE)") &&
            code.contains("views.setViewVisibility(R.id.glance_weather_icon, View.GONE)")
        )
    }
}

