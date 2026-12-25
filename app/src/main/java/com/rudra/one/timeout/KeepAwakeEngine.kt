package com.rudra.one.timeout

/**
 * Pure, Android-free state machine for the 30-minute keep-awake session.
 *
 * Everything that can go wrong on a real phone (process death, reboot, a Settings write
 * that is rejected or reverted, a restore that fails from the background) is reduced to
 * two persisted facts, so any later entry point can repair the system:
 *
 *  - `active` + `endsAtElapsed` + `bootCount`: is a session running, and when does it end.
 *  - `restoreOwed` + `originalTimeout`: we changed Auto screen off and still owe the user
 *    their original value. This flag is independent of `active` and is only cleared once
 *    a read-back confirms the original value is back, so a failed restore is retried by
 *    the next entry point instead of leaving the phone stuck at 30 minutes.
 *
 * The original value is persisted BEFORE the system setting is written, so a crash at any
 * point can never strand the 30-minute value.
 */
class KeepAwakeEngine(
    private val settings: TimeoutSettings,
    private val store: SessionStore,
    private val clock: SessionClock,
    val durationMs: Long = DEFAULT_DURATION_MS,
    val targetTimeoutMs: Int = DEFAULT_TARGET_TIMEOUT_MS,
) {

    interface TimeoutSettings {
        fun canWrite(): Boolean
        /** Current Auto screen off in ms, or null when it cannot be read. */
        fun read(): Int?
        /** Best-effort write; the caller always verifies with [read]. */
        fun write(timeoutMs: Int): Boolean
    }

    interface SessionStore {
        fun load(): SessionState
        /** Must be durable (synchronous commit) before returning. */
        fun save(state: SessionState)
    }

    interface SessionClock {
        /** Monotonic time since boot (SystemClock.elapsedRealtime). */
        fun elapsed(): Long
        /** Settings.Global.BOOT_COUNT, or -1 when unknown. */
        fun bootCount(): Int
    }

    data class SessionState(
        val active: Boolean = false,
        val endsAtElapsed: Long = 0L,
        val bootCount: Int = -1,
        val restoreOwed: Boolean = false,
        val originalTimeout: Int = 0,
        val reasserts: Int = 0,
        val lastReassertElapsed: Long = 0L,
    )

    data class StartResult(
        /** Auto screen off now reads [targetTimeoutMs]. False is fine: the screen holds still work. */
        val settingApplied: Boolean,
        val remainingMs: Long,
    )

    sealed interface RestoreResult {
        /** Nothing was changed by us, so nothing to restore. */
        data object NotOwed : RestoreResult
        data class Restored(val timeoutMs: Int) : RestoreResult
        /** Still owed; retried by the next entry point. */
        data class Failed(val originalMs: Int, val currentMs: Int?, val noPermission: Boolean) : RestoreResult
    }

    enum class Reconciled { IDLE, ACTIVE, ENDED }

    @Synchronized
    fun isActive(): Boolean {
        val s = store.load()
        return s.active && !isExpired(s)
    }

    @Synchronized
    fun remainingMs(): Long {
        val s = store.load()
        if (!s.active || isExpired(s)) return 0L
        return (s.endsAtElapsed - clock.elapsed()).coerceIn(0L, durationMs)
    }

    @Synchronized
    fun restoreOwed(): Boolean = store.load().restoreOwed

    @Synchronized
    fun originalTimeout(): Int? = store.load().originalTimeout.takeIf { it > 0 }

    /** Starts (or restarts with a fresh 30 minutes) a session. Never fails. */
    @Synchronized
    fun start(overlayActive: Boolean = false): StartResult {
        var s = store.load()
        var applied = false

        if (!overlayActive && settings.canWrite()) {
            val current = settings.read()
            // A previous restore that failed still owns the real original value; never
            // overwrite it with the 30m we left behind.
            val original = if (s.restoreOwed && s.originalTimeout > 0) s.originalTimeout else current
            if (current == targetTimeoutMs) {
                applied = true
            } else if (current != null && original != null && original > 0) {
                s = s.copy(restoreOwed = true, originalTimeout = original)
                store.save(s)
                settings.write(targetTimeoutMs)
                applied = settings.read() == targetTimeoutMs
            }
        }

        s = s.copy(
            active = true,
            endsAtElapsed = clock.elapsed() + durationMs,
            bootCount = clock.bootCount(),
            reasserts = 0,
            lastReassertElapsed = 0L,
        )
        store.save(s)
        return StartResult(settingApplied = applied, remainingMs = durationMs)
    }

    /** Ends the session (if any) and restores Auto screen off. Idempotent. */
    @Synchronized
    fun stop(): RestoreResult {
        val s = store.load()
        if (s.active) store.save(s.copy(active = false, endsAtElapsed = 0L, reasserts = 0, lastReassertElapsed = 0L))
        return restore()
    }

    @Synchronized
    fun toggle(): Boolean {
        return if (isActive()) {
            stop()
            false
        } else {
            start()
            true
        }
    }

    /**
     * Brings persisted state in line with reality. Safe to call from any entry point, any
     * number of times: ends an expired session, retries an owed restore.
     */
    @Synchronized
    fun reconcile(): Reconciled {
        val s = store.load()
        if (s.active) {
            if (!isExpired(s)) return Reconciled.ACTIVE
            stop()
            return Reconciled.ENDED
        }
        if (s.restoreOwed) restore()
        return Reconciled.IDLE
    }

    /**
     * Called when Auto screen off changes during a session. Re-applies 30 minutes only when
     * the value snapped back to the user's original (the OEM/battery-saver revert pattern),
     * at most [MAX_REASSERTS] times per session. Any other value is a deliberate user
     * choice and is left alone until the session ends.
     */
    @Synchronized
    fun onSettingChanged(overlayActive: Boolean = false): Boolean {
        if (overlayActive) return false
        val s = store.load()
        if (!s.active || isExpired(s) || !s.restoreOwed) return false
        if (s.reasserts >= MAX_REASSERTS || !settings.canWrite()) return false
        val now = clock.elapsed()
        if (s.lastReassertElapsed != 0L && now - s.lastReassertElapsed in 0 until MIN_REASSERT_INTERVAL_MS) return false
        val current = settings.read() ?: return false
        if (current == targetTimeoutMs || current != s.originalTimeout) return false
        store.save(s.copy(reasserts = s.reasserts + 1, lastReassertElapsed = now))
        settings.write(targetTimeoutMs)
        return settings.read() == targetTimeoutMs
    }

    private fun restore(): RestoreResult {
        val s = store.load()
        if (!s.restoreOwed) return RestoreResult.NotOwed
        val original = s.originalTimeout
        if (original <= 0) {
            store.save(s.copy(restoreOwed = false, originalTimeout = 0))
            return RestoreResult.NotOwed
        }
        val current = settings.read()
        if (current == original) {
            store.save(s.copy(restoreOwed = false, originalTimeout = 0))
            return RestoreResult.Restored(original)
        }
        if (!settings.canWrite()) {
            return RestoreResult.Failed(original, current, noPermission = true)
        }
        settings.write(original)
        val after = settings.read()
        if (after == original) {
            store.save(s.copy(restoreOwed = false, originalTimeout = 0))
            return RestoreResult.Restored(original)
        }
        return RestoreResult.Failed(original, after, noPermission = false)
    }

    private fun isExpired(s: SessionState): Boolean {
        val now = clock.elapsed()
        val boot = clock.bootCount()
        // A reboot always ends the session. BOOT_COUNT catches it directly; the elapsed
        // check catches it when BOOT_COUNT is unavailable (clock went back past start).
        if (s.bootCount != -1 && boot != -1 && s.bootCount != boot) return true
        if (now >= s.endsAtElapsed) return true
        if (s.endsAtElapsed - now > durationMs) return true
        return false
    }

    companion object {
        const val DEFAULT_DURATION_MS = 30 * 60_000L
        const val DEFAULT_TARGET_TIMEOUT_MS = 30 * 60_000
        const val MAX_REASSERTS = 20
        const val MIN_REASSERT_INTERVAL_MS = 1_500L
    }
}
