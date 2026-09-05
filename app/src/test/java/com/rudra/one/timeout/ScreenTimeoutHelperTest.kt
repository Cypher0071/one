package com.rudra.one.timeout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTimeoutHelperTest {

    @Test
    fun testPresetTimeouts_containsOnlyThreeValues() {
        assertEquals(3, ScreenTimeoutHelper.PRESET_TIMEOUTS.size)
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.PRESET_TIMEOUTS[0])
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.PRESET_TIMEOUTS[1])
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.PRESET_TIMEOUTS[2])
    }

    @Test
    fun testGetNextTimeout_cyclesStrictlyThrough15s30s30m() {
        // 15s -> 30s
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_15S))
        // 30s -> 30m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_30S))
        // 30m -> 15s (wraps around)
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_30M))
    }

    @Test
    fun testGetNextTimeout_handlesIntermediateAndBoundaryValues() {
        // Below 15s -> advances to 15s
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(5_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(10_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(14_999))

        // Between 15s and 30s -> advances to 30s
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(15_001))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(16_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(20_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(29_999))

        // Between 30s and 30m -> advances to 30m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(30_001))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(45_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(60_000)) // 1m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(120_000)) // 2m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(300_000)) // 5m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(600_000)) // 10m
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(1_799_999))

        // Equal to or greater than 30m -> wraps to 15s
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_30M))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(1_800_001))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(3_600_000)) // 1 hour
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(Int.MAX_VALUE))
    }

    @Test
    fun testGetNextTimeout_handlesNegativeAndZeroValues() {
        // OEM values like -1 for Never or 0 -> wrap to first preset (15s)
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(-1))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(0))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_15S, ScreenTimeoutHelper.getNextTimeout(-999))
    }

    @Test
    fun testGetNextTimeout_handlesEmptyPresets() {
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30S, ScreenTimeoutHelper.getNextTimeout(15_000, emptyList()))
    }

    @Test
    fun testFormatTimeout_conciseOutput() {
        assertEquals("15s", ScreenTimeoutHelper.formatTimeout(15_000))
        assertEquals("30s", ScreenTimeoutHelper.formatTimeout(30_000))
        assertEquals("30m", ScreenTimeoutHelper.formatTimeout(1_800_000))
        assertEquals("Always On", ScreenTimeoutHelper.formatTimeout(Int.MAX_VALUE))
        assertEquals("Always On", ScreenTimeoutHelper.formatTimeout(-1))
        assertEquals("Always On", ScreenTimeoutHelper.formatTimeout(0))
        assertEquals("Always On", ScreenTimeoutHelper.formatTimeout(86_400_000))
        assertEquals("1m", ScreenTimeoutHelper.formatTimeout(60_000))
        assertEquals("2m", ScreenTimeoutHelper.formatTimeout(120_000))
        assertEquals("1m 30s", ScreenTimeoutHelper.formatTimeout(90_000))
        assertEquals("5s", ScreenTimeoutHelper.formatTimeout(5_000))
    }

    @Test
    fun testFormatTimeoutVerbose() {
        assertEquals("15 seconds", ScreenTimeoutHelper.formatTimeoutVerbose(15_000))
        assertEquals("30 seconds", ScreenTimeoutHelper.formatTimeoutVerbose(30_000))
        assertEquals("30 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(1_800_000))
        assertEquals("Always On (Never sleep)", ScreenTimeoutHelper.formatTimeoutVerbose(Int.MAX_VALUE))
        assertEquals("Always On (Never sleep)", ScreenTimeoutHelper.formatTimeoutVerbose(-1))
        assertEquals("Always On (Never sleep)", ScreenTimeoutHelper.formatTimeoutVerbose(0))
        assertEquals("Always On (Never sleep)", ScreenTimeoutHelper.formatTimeoutVerbose(86_400_000))

        // Grammatical singular/plural checks
        assertEquals("1 second", ScreenTimeoutHelper.formatTimeoutVerbose(1_000))
        assertEquals("5 seconds", ScreenTimeoutHelper.formatTimeoutVerbose(5_000))
        assertEquals("1 minute", ScreenTimeoutHelper.formatTimeoutVerbose(60_000))
        assertEquals("2 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(120_000))
        assertEquals("1 min 1 sec", ScreenTimeoutHelper.formatTimeoutVerbose(61_000))
        assertEquals("2 mins 15 secs", ScreenTimeoutHelper.formatTimeoutVerbose(135_000))
    }

    @Test
    fun testIsExtendedTimeout() {
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(15_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(30_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(60_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(1_799_999))

        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(1_800_000)) // 30m
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(1_800_001))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(3_600_000)) // 1h
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(Int.MAX_VALUE)) // Always
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(-1))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(0))
    }
}
