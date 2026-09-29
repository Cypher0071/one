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

    @Test
    fun isTimeoutVerified_validatesStrictly() {
        // 30m requested
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 1_800_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 1_805_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 600_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 30_000))

        // 10m requested
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(600_000, 600_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(600_000, 595_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(600_000, 605_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(600_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(600_000, 1_800_000))

        // Standard timeouts requested (15s, 30s, 60s)
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(15_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(15_000, 30_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(30_000, 30_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(30_000, 15_000))
    }

    @Test
    fun resolveAppliedTimeout_handlesOemBehaviorsCorrectly() {
        // 1. 30m succeeds directly
        assertEquals(
            1_800_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 1_800_000,
                success10m = false,
                readBack10m = 15_000
            )
        )

        // 2. 30m rounded by OEM (e.g. 1,805,000)
        assertEquals(
            1_805_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 1_805_000,
                success10m = false,
                readBack10m = 15_000
            )
        )

        // 3. ColorOS clamp: 30m write not flagged success, but read-back is 10m.
        // This is a successful OEM clamp, not a permission failure. The old strict-null
        // path showed "Check permissions" on the QS tile for this exact case.
        assertEquals(
            600_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 600_000,
                success10m = false,
                readBack10m = 15_000
            )
        )

        // 4. OEM rejected 30m (readBack 15s), but accepted 10m fallback
        assertEquals(
            600_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 15_000,
                success10m = true,
                readBack10m = 600_000
            )
        )

        // 5. Defect 1 core regression: OEM rejected 30m AND 10m (system stayed at 15s)
        // Must return null, NEVER 1_800_000 (false positive) and NEVER 15_000!
        val failedResult = ScreenTimeoutHelper.resolveAppliedTimeout(
            success30m = false,
            readBack30m = 15_000,
            success10m = false,
            readBack10m = 15_000
        )
        assertEquals(null, failedResult)

        // 6. Battery Saver scenario: putSuccess is false (or readback stays 15s)
        assertEquals(
            null,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 15_000,
                success10m = false,
                readBack10m = 30_000
            )
        )

        // 7. Commit 33061b4 defect prevention: even if success booleans are mistakenly true,
        // non-extended readBack values (15s) MUST strictly return null (no false positive UI)!
        assertEquals(
            null,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 15_000,
                success10m = true,
                readBack10m = 15_000
            )
        )
    }

    @Test
    fun calculateRemainingTime_monotonicAndRebootLogic() {
        // Within active monotonic duration
        val remaining = ScreenTimeoutHelper.calculateRemainingTime(
            nowElapsed = 100_000L,
            activatedAtElapsed = 40_000L
        )
        assertEquals(1_800_000L - 60_000L, remaining)

        // Exactly at start
        assertEquals(
            1_800_000L,
            ScreenTimeoutHelper.calculateRemainingTime(nowElapsed = 50_000L, activatedAtElapsed = 50_000L)
        )

        // Monotonic expired (> 30m elapsed)
        assertEquals(
            0L,
            ScreenTimeoutHelper.calculateRemainingTime(nowElapsed = 2_000_000L, activatedAtElapsed = 100_000L)
        )

        // Uninitialized (activatedAt <= 0)
        assertEquals(
            0L,
            ScreenTimeoutHelper.calculateRemainingTime(nowElapsed = 100_000L, activatedAtElapsed = 0L)
        )

        // Device reboot: monotonic elapsed is negative (elapsedRealtime reset to near 0)
        // Wall clock shows 5 minutes elapsed (300_000 ms)
        val afterRebootRemaining = ScreenTimeoutHelper.calculateRemainingTime(
            nowElapsed = 5_000L,
            activatedAtElapsed = 500_000L,
            nowWall = 1_300_000L,
            activatedAtWall = 1_000_000L
        )
        assertEquals(1_800_000L - 300_000L, afterRebootRemaining)

        // Device reboot: wall clock shows > 30m elapsed
        val rebootExpiredRemaining = ScreenTimeoutHelper.calculateRemainingTime(
            nowElapsed = 5_000L,
            activatedAtElapsed = 500_000L,
            nowWall = 3_000_000L,
            activatedAtWall = 1_000_000L
        )
        assertEquals(0L, rebootExpiredRemaining)
    }

    @Test
    fun getReassertDebounceMs_exponentialBackoffWithCap() {
        assertEquals(3_000L, ScreenTimeoutHelper.getReassertDebounceMs(0))
        assertEquals(6_000L, ScreenTimeoutHelper.getReassertDebounceMs(1))
        assertEquals(12_000L, ScreenTimeoutHelper.getReassertDebounceMs(2))
        assertEquals(24_000L, ScreenTimeoutHelper.getReassertDebounceMs(3))
        assertEquals(48_000L, ScreenTimeoutHelper.getReassertDebounceMs(4))
        assertEquals(48_000L, ScreenTimeoutHelper.getReassertDebounceMs(5))
        assertEquals(48_000L, ScreenTimeoutHelper.getReassertDebounceMs(100))
    }

    @Test
    fun resolveAppliedTimeout_requiresSuccessFlag() {
        // (true,30m,true,30m)->30m: direct success on both attempts still resolves 30m.
        assertEquals(
            1_800_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 1_800_000,
                success10m = true,
                readBack10m = 1_800_000
            )
        )

        // (false,15s,false,15s)->null: both writes failed, system stayed at 15s.
        assertEquals(
            null,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 15_000,
                success10m = false,
                readBack10m = 15_000
            )
        )

        // Even if flags are mistakenly true, non-extended readBack (15s) must still be null.
        assertEquals(
            null,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 15_000,
                success10m = true,
                readBack10m = 15_000
            )
        )

        // (false,15s,true,10m)->10m: 30m rejected, 10m fallback verified via success flag.
        assertEquals(
            600_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 15_000,
                success10m = true,
                readBack10m = 600_000
            )
        )

        // (false,10m,false,10m)->10m: OEM clamp / pre-existing 10m is an accepted
        // Settings state. WakeLock still runs the 30m session; Settings is 10m.
        assertEquals(
            600_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 600_000,
                success10m = false,
                readBack10m = 600_000
            )
        )

        // (true,30m with OEM tolerance 1795s)->accepted: 1_795_000 is within 1790k..1810k.
        assertEquals(
            1_795_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = true,
                readBack30m = 1_795_000,
                success10m = false,
                readBack10m = 15_000
            )
        )
    }

    @Test
    fun calculateRemainingTime_migrationV35WallValueExpiresCleanly() {
        // v35 prefs stored wall-clock millis in KEY_ACTIVATED_AT (no KEY_ACTIVATED_AT_WALL
        // / no elapsed semantics). After upgrade, activatedAtElapsed is huge (wall) while
        // nowElapsed is small monotonic elapsedRealtime. Must clean-expire to 0, no crash.
        assertEquals(
            0L,
            ScreenTimeoutHelper.calculateRemainingTime(
                nowElapsed = 500_000L,
                activatedAtElapsed = 1_757_000_000_000L
            )
        )

        // Same with explicit missing wall key (v35 lacking KEY_ACTIVATED_AT_WALL).
        assertEquals(
            0L,
            ScreenTimeoutHelper.calculateRemainingTime(
                nowElapsed = 600_000L,
                activatedAtElapsed = 1_757_000_000_000L,
                nowWall = 1_757_001_000_000L,
                activatedAtWall = 0L
            )
        )

        // Reboot wall fallback still works when both wall timestamps are present.
        assertEquals(
            1_800_000L - 300_000L,
            ScreenTimeoutHelper.calculateRemainingTime(
                nowElapsed = 5_000L,
                activatedAtElapsed = 500_000L,
                nowWall = 1_000_300_000L,
                activatedAtWall = 1_000_000_000L
            )
        )
    }

    @Test
    fun getReassertDebounceMs_capsAt48s() {
        assertEquals(3_000L, ScreenTimeoutHelper.getReassertDebounceMs(0))
        assertEquals(6_000L, ScreenTimeoutHelper.getReassertDebounceMs(1))
        assertEquals(48_000L, ScreenTimeoutHelper.getReassertDebounceMs(4))
        assertEquals(48_000L, ScreenTimeoutHelper.getReassertDebounceMs(10))
    }

    @Test
    fun isTimeoutVerified_toleranceExactAndMismatch() {
        // 30m tolerance (OEM rounding near 1790k..1810k).
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 1_795_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 1_805_000))
        // 10m tolerance (590k..610k).
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(600_000, 595_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(600_000, 605_000))
        // Exact matches.
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(15_000, 15_000))
        assertTrue(ScreenTimeoutHelper.isTimeoutVerified(30_000, 30_000))
        // Mismatches.
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(1_800_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(600_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isTimeoutVerified(15_000, 30_000))
    }

    @Test
    fun shouldReverifyWrite_tileFalseNegativeScenario() {
        // THE reported bug: QS tile tap wrote 30m (landed), the immediate verify raced a
        // stale read, but the fresh read-back already proves 30m -> must re-verify, not fail.
        assertTrue(ScreenTimeoutHelper.shouldReverifyWrite(false, 1_800_000, 1_800_000))
        // OEM rounding near 30m still counts as the target holding.
        assertTrue(ScreenTimeoutHelper.shouldReverifyWrite(false, 1_795_000, 1_800_000))
        // Already-successful writes never re-verify.
        assertFalse(ScreenTimeoutHelper.shouldReverifyWrite(true, 1_800_000, 1_800_000))
        // Genuinely rejected 30m (system still at 30s) -> 10m-fallback path, not re-verify.
        assertFalse(ScreenTimeoutHelper.shouldReverifyWrite(false, 30_000, 1_800_000))
        // 10m read-back after a 30m write is an OEM clamp: re-verify once.
        assertTrue(ScreenTimeoutHelper.shouldReverifyWrite(false, 600_000, 1_800_000))
        // 10m fallback leg: landed-but-raced 10m re-verifies; truly missing 10m does not.
        assertTrue(ScreenTimeoutHelper.shouldReverifyWrite(false, 600_000, 600_000))
        assertFalse(ScreenTimeoutHelper.shouldReverifyWrite(false, 30_000, 600_000))
        assertFalse(ScreenTimeoutHelper.shouldReverifyWrite(true, 600_000, 600_000))
    }

    @Test
    fun shouldAttempt10mFallback_gating() {
        assertFalse(ScreenTimeoutHelper.shouldAttempt10mFallback(true, 1_800_000))
        assertFalse(ScreenTimeoutHelper.shouldAttempt10mFallback(true, 30_000))
        // Landed (or pre-existing) 30m visible -> no fallback; re-verify path owns it.
        assertFalse(ScreenTimeoutHelper.shouldAttempt10mFallback(false, 1_800_000))
        // Already sitting on 10m -> strict null path (locked behavior), never a 10m write.
        assertFalse(ScreenTimeoutHelper.shouldAttempt10mFallback(false, 600_000))
        assertFalse(ScreenTimeoutHelper.shouldAttempt10mFallback(false, 605_000))
        // Genuinely rejected 30m (system at 15s/30s) -> fallback allowed.
        assertTrue(ScreenTimeoutHelper.shouldAttempt10mFallback(false, 30_000))
        assertTrue(ScreenTimeoutHelper.shouldAttempt10mFallback(false, 15_000))
    }

    @Test
    fun isOemClampOf_coloros30mTo10mOr5m() {
        assertTrue(ScreenTimeoutHelper.isOemClampOf(1_800_000, 600_000))
        assertTrue(ScreenTimeoutHelper.isOemClampOf(1_800_000, 595_000))
        assertTrue(ScreenTimeoutHelper.isOemClampOf(1_800_000, 300_000))
        assertTrue(ScreenTimeoutHelper.isOemClampOf(600_000, 300_000))
        assertFalse(ScreenTimeoutHelper.isOemClampOf(1_800_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isOemClampOf(1_800_000, 30_000))
        assertFalse(ScreenTimeoutHelper.isOemClampOf(1_800_000, 1_800_000))
        assertFalse(ScreenTimeoutHelper.isOemClampOf(30_000, 15_000))
    }

    @Test
    fun isWriteAccepted_exactOrClamp() {
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 1_800_000))
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 1_805_000))
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 600_000))
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 300_000))
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(600_000, 600_000))
        assertTrue(ScreenTimeoutHelper.isWriteAccepted(600_000, 300_000))
        assertFalse(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 15_000))
        assertFalse(ScreenTimeoutHelper.isWriteAccepted(1_800_000, 30_000))
        assertFalse(ScreenTimeoutHelper.isWriteAccepted(15_000, 30_000))
    }

    @Test
    fun resolveAppliedTimeout_5mClampAfter30m() {
        assertEquals(
            300_000,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 300_000,
                success10m = false,
                readBack10m = 300_000
            )
        )
    }

    @Test
    fun tilePermissionFalseNegative_15sStaysNullThenWakeLockFallback() {
        // Genuine Settings rejection (stays at 15s) still returns null from Settings
        // resolution. activate() then starts a WakeLock-only 30m session instead of
        // toasting "Check permissions."
        assertEquals(
            null,
            ScreenTimeoutHelper.resolveAppliedTimeout(
                success30m = false,
                readBack30m = 15_000,
                success10m = false,
                readBack10m = 15_000
            )
        )
    }
}
