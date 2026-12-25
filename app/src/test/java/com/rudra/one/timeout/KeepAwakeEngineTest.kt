package com.rudra.one.timeout

import com.rudra.one.timeout.KeepAwakeEngine.Reconciled
import com.rudra.one.timeout.KeepAwakeEngine.RestoreResult
import com.rudra.one.timeout.KeepAwakeEngine.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepAwakeEngineTest {

    private val m30 = 30 * 60_000
    private val s30 = 30_000

    /** Simulates Settings.System SCREEN_OFF_TIMEOUT including OEM quirks. */
    private class FakeSettings(var value: Int? = 30_000) : KeepAwakeEngine.TimeoutSettings {
        var canWrite = true
        var blockWrites = false
        /** OEM clamp: maps a requested value to what is actually stored. */
        var clamp: (Int) -> Int = { it }
        val writes = mutableListOf<Int>()
        var onWrite: (Int) -> Unit = {}

        override fun canWrite() = canWrite
        override fun read() = value
        override fun write(timeoutMs: Int): Boolean {
            onWrite(timeoutMs)
            writes += timeoutMs
            if (!canWrite || blockWrites) return false
            value = clamp(timeoutMs)
            return true
        }
    }

    private class FakeStore : KeepAwakeEngine.SessionStore {
        var state = SessionState()
        override fun load() = state
        override fun save(state: SessionState) {
            this.state = state
        }
    }

    private class FakeClock(var now: Long = 1_000_000L, var boot: Int = 7) : KeepAwakeEngine.SessionClock {
        override fun elapsed() = now
        override fun bootCount() = boot
    }

    private val settings = FakeSettings()
    private val store = FakeStore()
    private val clock = FakeClock()
    private fun engine() = KeepAwakeEngine(settings, store, clock)

    @Test
    fun startThenStop_restoresOriginal() {
        val e = engine()
        val r = e.start()
        assertTrue(r.settingApplied)
        assertTrue(e.isActive())
        assertEquals(m30, settings.value)

        assertEquals(RestoreResult.Restored(s30), e.stop())
        assertFalse(e.isActive())
        assertEquals(s30, settings.value)
        assertFalse(store.state.restoreOwed)
    }

    @Test
    fun tenMinuteDefault_isRestored_notLeftAt30m() {
        settings.value = 10 * 60_000
        val e = engine()
        e.start()
        e.stop()
        assertEquals(10 * 60_000, settings.value)
    }

    @Test
    fun genuine30mDefault_isNeverTouched() {
        settings.value = m30
        val e = engine()
        assertTrue(e.start().settingApplied)
        assertEquals(RestoreResult.NotOwed, e.stop())
        assertEquals(m30, settings.value)
        assertTrue(settings.writes.isEmpty())
    }

    @Test
    fun originalIsPersistedBeforeSettingIsWritten() {
        settings.onWrite = { requested ->
            if (requested == m30) {
                assertTrue(store.state.restoreOwed)
                assertEquals(s30, store.state.originalTimeout)
            }
        }
        engine().start()
    }

    @Test
    fun failedRestore_isRetried_andOriginalIsNeverLost() {
        val e = engine()
        e.start()
        settings.blockWrites = true
        val r = e.stop()
        assertTrue(r is RestoreResult.Failed)
        assertTrue(store.state.restoreOwed)
        assertEquals(m30, settings.value)

        // Next session while stuck at 30m must keep the real original (30s), not adopt 30m.
        e.start()
        assertEquals(s30, store.state.originalTimeout)
        e.stop()
        assertTrue(store.state.restoreOwed)

        // Later entry point (app open / tile shown) with writes working again.
        settings.blockWrites = false
        assertEquals(Reconciled.IDLE, e.reconcile())
        assertEquals(s30, settings.value)
        assertFalse(store.state.restoreOwed)
    }

    @Test
    fun permissionRevokedMidSession_thenRegranted_restores() {
        val e = engine()
        e.start()
        settings.canWrite = false
        val r = e.stop() as RestoreResult.Failed
        assertTrue(r.noPermission)
        settings.canWrite = true
        e.reconcile()
        assertEquals(s30, settings.value)
    }

    @Test
    fun userAlreadyPutOriginalBack_clearsWithoutWriting() {
        val e = engine()
        e.start()
        settings.value = s30
        settings.writes.clear()
        assertEquals(RestoreResult.Restored(s30), e.stop())
        assertTrue(settings.writes.isEmpty())
    }

    @Test
    fun expiresAfter30Minutes_andReconcileRestores() {
        val e = engine()
        e.start()
        clock.now += e.durationMs - 1
        assertTrue(e.isActive())
        assertEquals(1L, e.remainingMs())
        clock.now += 1
        assertFalse(e.isActive())
        assertEquals(0L, e.remainingMs())
        assertEquals(Reconciled.ENDED, e.reconcile())
        assertEquals(s30, settings.value)
        assertFalse(store.state.active)
        assertEquals(Reconciled.IDLE, e.reconcile())
    }

    @Test
    fun rebootEndsSession_viaBootCount() {
        val e = engine()
        e.start()
        clock.boot += 1
        clock.now = 5_000L
        assertFalse(e.isActive())
        assertEquals(Reconciled.ENDED, e.reconcile())
        assertEquals(s30, settings.value)
    }

    @Test
    fun rebootEndsSession_whenBootCountUnknown() {
        clock.boot = -1
        val e = engine()
        e.start()
        clock.now = 10L // elapsed clock restarted
        assertFalse(e.isActive())
    }

    @Test
    fun noWriteSettings_sessionStillRuns_nothingOwed() {
        settings.canWrite = false
        val e = engine()
        val r = e.start()
        assertFalse(r.settingApplied)
        assertTrue(e.isActive())
        assertEquals(s30, settings.value)
        assertEquals(RestoreResult.NotOwed, e.stop())
    }

    @Test
    fun unreadableSetting_isNotWritten() {
        settings.value = null
        val e = engine()
        e.start()
        assertTrue(e.isActive())
        assertTrue(settings.writes.isEmpty())
        assertFalse(store.state.restoreOwed)
    }

    @Test
    fun oemClamp_isRestoredAfterwards() {
        settings.clamp = { if (it == m30) 10 * 60_000 else it }
        val e = engine()
        assertFalse(e.start().settingApplied)
        assertEquals(10 * 60_000, settings.value)
        e.stop()
        assertEquals(s30, settings.value)
    }

    @Test
    fun oemRevertToOriginal_isReasserted_boundedPerSession() {
        assertEquals(20, KeepAwakeEngine.MAX_REASSERTS)
        val e = engine()
        e.start()
        repeat(KeepAwakeEngine.MAX_REASSERTS) {
            clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS
            settings.value = s30 // battery saver / OEM snaps it back
            assertTrue(e.onSettingChanged())
            assertEquals(m30, settings.value)
        }
        clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS
        settings.value = s30
        assertFalse(e.onSettingChanged())

        // A new session gets a fresh budget and clears the cooldown.
        e.stop()
        assertEquals(0L, store.state.lastReassertElapsed)
        e.start()
        assertEquals(0L, store.state.lastReassertElapsed)
        settings.value = s30
        assertTrue(e.onSettingChanged())
    }

    @Test
    fun onSettingChanged_respectsCooldownInterval() {
        val e = engine()
        e.start()
        settings.value = s30
        assertTrue(e.onSettingChanged())
        assertEquals(m30, settings.value)
        assertEquals(1, store.state.reasserts)

        clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS - 1
        settings.value = s30
        assertFalse(e.onSettingChanged())
        assertEquals(s30, settings.value)
        assertEquals(1, store.state.reasserts)

        clock.now += 1
        assertTrue(e.onSettingChanged())
        assertEquals(m30, settings.value)
        assertEquals(2, store.state.reasserts)
    }

    @Test
    fun onSettingChanged_failedWriteOrUnstuckReadback_returnsFalseAndCountsTowardCap() {
        val e = engine()
        e.start()

        settings.blockWrites = true
        settings.value = s30
        assertFalse(e.onSettingChanged())
        assertEquals(1, store.state.reasserts)
        assertEquals(clock.now, store.state.lastReassertElapsed)

        // OEM accepts write() but read-back stays at the reverted value.
        settings.blockWrites = false
        settings.clamp = { if (it == m30) s30 else it }
        clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS
        assertFalse(e.onSettingChanged())
        assertEquals(2, store.state.reasserts)

        repeat(KeepAwakeEngine.MAX_REASSERTS - 2) {
            clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS
            settings.value = s30
            assertFalse(e.onSettingChanged())
        }
        assertEquals(KeepAwakeEngine.MAX_REASSERTS, store.state.reasserts)

        // Even once writes stick again, the session cap is exhausted.
        settings.clamp = { it }
        clock.now += KeepAwakeEngine.MIN_REASSERT_INTERVAL_MS
        settings.value = s30
        assertFalse(e.onSettingChanged())
        assertEquals(s30, settings.value)
    }

    @Test
    fun userPicksDifferentValueMidSession_isRespected_untilEnd() {
        val e = engine()
        e.start()
        settings.value = 120_000
        assertFalse(e.onSettingChanged())
        assertEquals(120_000, settings.value)
        e.stop()
        assertEquals(s30, settings.value)
    }

    @Test
    fun onSettingChanged_ignoredWhenIdle() {
        val e = engine()
        settings.value = s30
        assertFalse(e.onSettingChanged())
        assertTrue(settings.writes.isEmpty())
    }

    @Test
    fun toggle_flipsState() {
        val e = engine()
        assertTrue(e.toggle())
        assertTrue(e.isActive())
        assertFalse(e.toggle())
        assertFalse(e.isActive())
        assertEquals(s30, settings.value)
    }

    @Test
    fun stopIsIdempotent() {
        val e = engine()
        assertEquals(RestoreResult.NotOwed, e.stop())
        e.start()
        e.stop()
        assertEquals(RestoreResult.NotOwed, e.stop())
        assertEquals(s30, settings.value)
    }

    @Test
    fun restartWhileActive_givesFresh30Minutes() {
        val e = engine()
        e.start()
        clock.now += 20 * 60_000L
        e.start()
        assertEquals(e.durationMs, e.remainingMs())
        assertEquals(s30, store.state.originalTimeout)
    }

    @Test
    fun overlayActive_neverWritesOrOwesSystemTimeout() {
        val e = engine()
        val r = e.start(overlayActive = true)
        assertFalse(r.settingApplied)
        assertTrue(e.isActive())
        assertTrue(settings.writes.isEmpty())
        assertFalse(store.state.restoreOwed)
        assertEquals(s30, settings.value)
        assertEquals(RestoreResult.NotOwed, e.stop())
    }

    @Test
    fun overlayActive_onSettingChangedDoesNotFightTimeout() {
        val e = engine()
        e.start(overlayActive = false)
        settings.value = s30
        assertFalse(e.onSettingChanged(overlayActive = true))
        assertEquals(s30, settings.value)
        assertEquals(0, store.state.reasserts)
    }

    @Test
    fun overlayActive_preservesExistingOwedRestoreWithoutWritingTarget() {
        val e = engine()
        e.start(overlayActive = false)
        settings.blockWrites = true
        assertTrue(e.stop() is RestoreResult.Failed)
        assertTrue(store.state.restoreOwed)
        assertEquals(s30, store.state.originalTimeout)
        settings.writes.clear()

        settings.blockWrites = false
        val r = e.start(overlayActive = true)
        assertFalse(r.settingApplied)
        assertTrue(e.isActive())
        assertTrue(store.state.restoreOwed)
        assertEquals(s30, store.state.originalTimeout)
        assertTrue(settings.writes.isEmpty())
    }

    @Test
    fun formatting() {
        assertEquals("30s", KeepAwake.formatTimeout(30_000))
        assertEquals("30m", KeepAwake.formatTimeout(m30))
        assertEquals("1m 30s", KeepAwake.formatTimeout(90_000))
        assertEquals("Never", KeepAwake.formatTimeout(Int.MAX_VALUE))
        assertEquals("30 seconds", KeepAwake.formatTimeoutVerbose(30_000))
        assertEquals("1 minute", KeepAwake.formatTimeoutVerbose(60_000))
        assertEquals("10 minutes", KeepAwake.formatTimeoutVerbose(600_000))
        assertEquals("2 mins 15 secs", KeepAwake.formatTimeoutVerbose(135_000))
    }
}
