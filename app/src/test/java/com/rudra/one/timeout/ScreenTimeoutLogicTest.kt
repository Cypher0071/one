package com.rudra.one.timeout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic regression tests for the screen-timeout toggle.
 * These cover the functions that decide what the tile shows and what value gets
 * written, so OEM-tolerance and restore bugs can't silently regress.
 */
class ScreenTimeoutLogicTest {

    @Test
    fun is30mActive_exactAndRounded() {
        assertTrue(ScreenTimeoutHelper.is30mActive(1_800_000))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_795_000))
        assertTrue(ScreenTimeoutHelper.is30mActive(1_805_000))
        assertFalse(ScreenTimeoutHelper.is30mActive(600_000))
        assertFalse(ScreenTimeoutHelper.is30mActive(30_000))
    }

    @Test
    fun isExtendedTimeout_coversClamped10m() {
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(1_800_000))
        assertTrue(ScreenTimeoutHelper.isExtendedTimeout(600_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(15_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(30_000))
        assertFalse(ScreenTimeoutHelper.isExtendedTimeout(120_000))
    }

    @Test
    fun getNextToggleTimeout_restoresOriginal() {
        assertEquals(30_000, ScreenTimeoutHelper.getNextToggleTimeout(1_800_000, 30_000))
        assertEquals(1_800_000, ScreenTimeoutHelper.getNextToggleTimeout(30_000, 30_000))
    }

    @Test
    fun getNextToggleTimeout_neverRestores30mItself() {
        // Restoring 30m onto 30m would be a no-op that strands the user; fall back to 30s.
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(1_800_000, 1_800_000)
        )
        assertEquals(
            ScreenTimeoutHelper.DEFAULT_FALLBACK_TIMEOUT,
            ScreenTimeoutHelper.getNextToggleTimeout(1_800_000, -1)
        )
    }

    @Test
    fun formatTimeout_shortForms() {
        assertEquals("15s", ScreenTimeoutHelper.formatTimeout(15_000))
        assertEquals("30s", ScreenTimeoutHelper.formatTimeout(30_000))
        assertEquals("30m", ScreenTimeoutHelper.formatTimeout(1_800_000))
        assertEquals("10m", ScreenTimeoutHelper.formatTimeout(600_000))
    }

    @Test
    fun formatTimeoutVerbose_realmeLadder() {
        assertEquals("15 seconds", ScreenTimeoutHelper.formatTimeoutVerbose(15_000))
        assertEquals("30 seconds", ScreenTimeoutHelper.formatTimeoutVerbose(30_000))
        assertEquals("10 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(600_000))
        assertEquals("30 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(1_800_000))
        // OEM rounding near 30m still reads as 30 minutes.
        assertEquals("30 minutes", ScreenTimeoutHelper.formatTimeoutVerbose(1_799_999))
    }

    @Test
    fun isExtendedTimeout_rejectsAllStandardNonExtendedTimeouts() {
        val nonExtended = listOf(1_000, 5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 0, -1)
        for (timeout in nonExtended) {
            assertFalse("Timeout $timeout ms should NOT be considered extended", ScreenTimeoutHelper.isExtendedTimeout(timeout))
        }

        // Clamped 10m range (590k..610k) and 30m range (1790k..1810k) must be extended
        val extended = listOf(590_000, 595_000, 600_000, 605_000, 610_000, 1_790_000, 1_800_000, 1_810_000)
        for (timeout in extended) {
            assertTrue("Timeout $timeout ms SHOULD be considered extended", ScreenTimeoutHelper.isExtendedTimeout(timeout))
        }
    }
}
