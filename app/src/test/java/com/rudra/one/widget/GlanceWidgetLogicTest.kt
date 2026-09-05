package com.rudra.one.widget

import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.WeatherInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
