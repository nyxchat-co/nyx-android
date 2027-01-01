package com.nyx.nyxchat.domain.security

/**
 * The choices for how long Nyx may go without an unlock before the presence check erases it.
 * Nothing shorter than a day: sleep plus a dead battery must not erase a phone. No free-form
 * entry, for the reason [AppLockTimeout] gives.
 */
enum class PresenceInterval(val millis: Long) {
    HOURS_24(24 * HOUR_MS),
    DAYS_3(3 * 24 * HOUR_MS),
    DAYS_7(7 * 24 * HOUR_MS),
    DAYS_14(14 * 24 * HOUR_MS),
    DAYS_30(30 * 24 * HOUR_MS),
    ;

    companion object {
        /** What the picker starts on when the check is turned on. */
        val DEFAULT = DAYS_7

        /** An unrecognised stored value falls to the shortest rung, never to a longer window. */
        fun fromMillisOrDefault(millis: Long): PresenceInterval = entries.firstOrNull { it.millis == millis } ?: HOURS_24
    }
}

private const val HOUR_MS = 3_600_000L

/**
 * What the presence check keeps between runs. [usedMs] is the time counted against [intervalMs]
 * up to the anchor, the point of the last look at the clocks ([anchorElapsedMs], [anchorBoot],
 * [anchorWallMs]). [remindedStage] is the last reminder posted since the last confirmation.
 */
data class PresenceState(
    val enabled: Boolean,
    val intervalMs: Long,
    val usedMs: Long,
    val anchorElapsedMs: Long,
    val anchorBoot: Int,
    val anchorWallMs: Long,
    val remindedStage: Int,
) {
    companion object {
        val OFF = PresenceState(
            enabled = false,
            intervalMs = PresenceInterval.DEFAULT.millis,
            usedMs = 0,
            anchorElapsedMs = 0,
            anchorBoot = UNKNOWN_BOOT,
            anchorWallMs = 0,
            remindedStage = 0,
        )
    }
}

/** The three clocks at one moment: since boot, the boot's identity, and the wall clock. */
data class PresenceNow(val elapsedMs: Long, val boot: Int, val wallMs: Long)

/** A boot id the system did not give. */
const val UNKNOWN_BOOT = -1

/**
 * The presence check's rule, pure and the same on both platforms (the cases of `PresencePolicyTest`
 * are the shared vector). The time the phone has gone without an unlock is counted on the
 * monotonic clock within one boot, and on the wall clock across a boot, which is the only witness
 * of the time the phone was off. The count only grows until [confirm] sets it back.
 */
object PresencePolicy {
    private const val HOUR = 3_600_000L

    /** The longest the next look at the clocks waits. */
    const val MAX_TICK_MS = 6 * HOUR

    /** The longest it waits once the first reminder is out. */
    const val WINDOW_TICK_MS = HOUR

    /** How long before the deadline each reminder goes, earliest first; one for the 24-hour rung has no 24 h lead. */
    fun reminderLeads(intervalMs: Long): List<Long> = listOf(24 * HOUR, 6 * HOUR, HOUR).filter { it < intervalMs }

    /**
     * Counts the time since the anchor. A stored interval that is not one of the rungs (a corrupt
     * value, or one under 24 h or absurdly large) is read through [PresenceInterval.fromMillisOrDefault]
     * first, so the rule never meets an interval without a reminder lead and the start-up check
     * cannot crash.
     *
     * The wall-clock gap across a new boot cannot be trusted: the date may have jumped while Nyx
     * could not see it. Ahead or behind, it therefore brings the count at most to the first
     * reminder (the first lead before the deadline); from there only monotonic time within a boot
     * takes it further, so the owner always gets every reminder and the time after it to unlock.
     * The count never decreases. Same-boot advances are unchanged.
     */
    fun advance(stored: PresenceState, now: PresenceNow): PresenceState {
        val state = stored.copy(intervalMs = PresenceInterval.fromMillisOrDefault(stored.intervalMs).millis)
        val firstStageStart = state.intervalMs - reminderLeads(state.intervalMs).first()
        val used = when {
            sameBoot(state, now) -> saturatingAdd(state.usedMs, now.elapsedMs - state.anchorElapsedMs)
            now.wallMs >= state.anchorWallMs -> minOf(saturatingAdd(state.usedMs, now.wallMs - state.anchorWallMs), maxOf(state.usedMs, firstStageStart))
            // The clock is behind a moment it has seen: the gap is unknown, so the owner gets the whole reminder window
            else -> maxOf(state.usedMs, firstStageStart)
        }
        return state.copy(usedMs = used, anchorElapsedMs = now.elapsedMs, anchorBoot = now.boot, anchorWallMs = now.wallMs)
    }

    /** Whether the boot of the last look still runs; otherwise the anchor is from before a restart. */
    fun sameBoot(state: PresenceState, now: PresenceNow): Boolean = now.boot == state.anchorBoot && now.elapsedMs >= state.anchorElapsedMs

    fun isDue(state: PresenceState): Boolean = state.enabled && state.usedMs >= state.intervalMs

    /** How many reminders are out by now: 0 to 3. */
    fun stage(state: PresenceState): Int = reminderLeads(state.intervalMs).count { state.usedMs >= state.intervalMs - it }

    /** How long until the next look at the clocks: the next reminder, the deadline, or the cap, whichever is first. */
    fun nextTickDelay(state: PresenceState): Long {
        val remaining = state.intervalMs - state.usedMs
        if (remaining <= 0) return 0
        val nextReminder = reminderLeads(state.intervalMs).map { state.intervalMs - it - state.usedMs }.filter { it > 0 }.minOrNull() ?: remaining
        val cap = if (stage(state) >= 1) WINDOW_TICK_MS else MAX_TICK_MS
        return minOf(remaining, nextReminder, cap)
    }

    /** An unlock: the count starts over from [now]. */
    fun confirm(state: PresenceState, now: PresenceNow): PresenceState = state.copy(
        usedMs = 0,
        anchorElapsedMs = now.elapsedMs,
        anchorBoot = now.boot,
        anchorWallMs = now.wallMs,
        remindedStage = 0,
    )

    private fun saturatingAdd(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
