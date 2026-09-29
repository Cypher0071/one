package com.rudra.one.timeout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTimeoutHelperTest {

    @Test
    fun testPresets_only30mRemains() {
        assertEquals(1, ScreenTimeoutHelper.PRESET_TIMEOUTS.size)
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.PRESET_TIMEOUTS[0])
    }

    @Test
    fun testIs30mActive() {
        assertTrue(ScreenTimeoutHelper.is30mActive(ScreenTimeoutHelper.TIMEOUT_30M))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_800_000))

        assertFalse(ScreenTimeoutHelper.is30mActive(ScreenTimeoutHelper.TIMEOUT_15S))
        assertFalse(ScreenTimeoutHelper.is30mActive(ScreenTimeoutHelper.TIMEOUT_30S))
        assertFalse(ScreenTimeoutHelper.is30mActive(60_000))
        assertFalse(ScreenTimeoutHelper.is30mActive(120_000))
        assertFalse(ScreenTimeoutHelper.is30mActive(0))
        assertFalse(ScreenTimeoutHelper.is30mActive(-1))
    }

    @Test
    fun testIsExtendedTimeout_includes30mAnd10mFallback() {
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(ScreenTimeoutHelper.TIMEOUT_30M))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(1_800_000))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(1_805_000))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(ScreenTimeoutHelper.TIMEOUT_10M))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(600_000))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(595_000))

        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(ScreenTimeoutHelper.TIMEOUT_15S))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(ScreenTimeoutHelper.TIMEOUT_30S))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(60_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(120_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(300_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(0))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(-1))
    }

    @Test
    fun testGetNextToggleTimeout_whenInactive_togglesTo30m() {
        // Toggling ON from any non-30m timeout activates 30 minutes
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_15S, 15_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30S, 30_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(60_000, 60_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(120_000, 120_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(300_000, 300_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(600_000, 600_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(0, 30_000))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextToggleTimeout(-1, 30_000))
    }

    @Test
    fun testGetNextToggleTimeout_whenActive_revertsToOriginal() {
        // Toggling OFF from 30m restores user's original setting
        assertEquals(15_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 15_000))
        assertEquals(30_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 30_000))
        assertEquals(60_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 60_000))
        assertEquals(120_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 120_000))
        assertEquals(300_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 300_000))
        assertEquals(600_000, ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 600_000))
    }

    @Test
    fun testGetNextToggleTimeout_whenActive_andOriginalIsInvalidOr30m_fallsBackTo30s() {
        // Fallback to 30s when original was not captured, 0, negative, or equal to 30m
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.TIMEOUT_30M)
        )
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, 0)
        )
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M, -1)
        )
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(ScreenTimeoutHelper.TIMEOUT_30M)
        )
    }

    @Test
    fun testGetNextTimeout_aliasWorksAsToggle() {
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_15S))
        assertEquals(ScreenTimeoutHelper.TIMEOUT_30M, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_30S))
        assertEquals(ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT, ScreenTimeoutHelper.getNextTimeout(ScreenTimeoutHelper.TIMEOUT_30M))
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
        assertEquals("10 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(600_000))
        assertEquals("1 min 1 sec", ScreenTimeoutHelper.formatTimeoutVerbose(61_000))
        assertEquals("2 mins 15 secs", ScreenTimeoutHelper.formatTimeoutVerbose(135_000))
    }

    @Test
    fun testIs30mActive_withBoundaryTolerance() {
        assertTrue(ScreenTimeoutHelper.is30mActive(1_799_000))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_799_999))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_800_000))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_800_001))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_805_000))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_810_000))

        assertFalse(ScreenTimeoutHelper.is30mActive(1_780_000))
        assertFalse(ScreenTimeoutHelper.is30mActive(1_820_000))
    }

    @Test
    fun testConstants_definedProperly() {
        assertEquals(15_000, ScreenTimeoutHelper.TIMEOUT_15S)
        assertEquals(30_000, ScreenTimeoutHelper.TIMEOUT_30S)
        assertEquals(300_000, ScreenTimeoutHelper.TIMEOUT_5M)
        assertEquals(600_000, ScreenTimeoutHelper.TIMEOUT_10M)
        assertEquals(1_800_000, ScreenTimeoutHelper.TIMEOUT_30M)
        assertEquals("tile_is_active", ScreenTimeoutHelper.KEY_TILE_ACTIVE)
        assertEquals("tile_activated_at", ScreenTimeoutHelper.KEY_ACTIVATED_AT)
        assertEquals("tile_actual_timeout", ScreenTimeoutHelper.KEY_ACTUAL_TIMEOUT)
        assertEquals("tile_wakelock_only", ScreenTimeoutHelper.KEY_WAKELOCK_ONLY)
    }
}
