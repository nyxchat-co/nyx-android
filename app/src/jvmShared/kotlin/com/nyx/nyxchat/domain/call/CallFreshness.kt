package com.nyx.nyxchat.domain.call

/**
 * The freshness rules of `docs/protocols/calls.md`, "State machine" and the ring-wake deadline.
 *
 * No rule here reads a wall clock or a sender's clock. An offer's age is `age_ms`, the time it
 * sat in the mediator's queue measured on Valkey's clock; everything else is the device's
 * own monotonic clock, `SystemClock.elapsedRealtime()`. The one other input is the FCM
 * `sentTime` of a ring wake, compared only with a network time, never with the device clock.
 */
object CallFreshness {

    /** Whether an offer that sat [ageMs] in the queue may still ring: `age_ms < 50 000`, or `< 60 000` for a ring the person has [answered]. */
    fun isFresh(ageMs: Long, answered: Boolean = false): Boolean = ageMs.coerceAtLeast(0) < if (answered) CallConstants.CALLER_RING_TIMEOUT_MS else CallConstants.ANSWERABLE_OFFER_AGE_MS

    /** When a fresh offer received at [receiptMs] stops ringing: `receipt + (50 000 − age_ms)`. */
    fun ringDeadline(receiptMs: Long, ageMs: Long): Long = receiptMs + (CallConstants.ANSWERABLE_OFFER_AGE_MS - ageMs.coerceAtLeast(0))

    /**
     * When the offer entered the queue, on the device's monotonic clock: `receipt − age_ms`. The
     * error is the delivery transit, well under a second.
     */
    fun queuedAt(receiptMs: Long, ageMs: Long): Long = receiptMs - ageMs.coerceAtLeast(0)

    /**
     * The local ring deadline after a ring wake received at [receiptMs]:
     * `receipt + max(10 s, 50 s − clamp(networkNow − sentTime, 0, 40 s))`, or `receipt + 40 s`
     * when the transit is unknown: [networkNowMs] is null because `SystemClock.currentNetworkTimeClock()` has no time, or
     * [sentTimeMs] is 0 because the transport gives none, as UnifiedPush.
     *
     * [sentTimeMs] is FCM's `sentTime` and [networkNowMs] the network clock at receipt, both in
     * Unix milliseconds. The device's own wall clock is deliberately not an input: a clock that
     * runs minutes fast or slow cannot shorten or stretch a ring.
     */
    fun ringWakeDeadline(receiptMs: Long, sentTimeMs: Long, networkNowMs: Long?): Long {
        val transit = transitOf(sentTimeMs, networkNowMs) ?: return receiptMs + CallConstants.RING_WAKE_WITHOUT_NETWORK_TIME_MS
        return receiptMs + maxOf(CallConstants.RING_WAKE_MIN_MS, CallConstants.RING_WAKE_MAX_MS - transit.coerceAtMost(CallConstants.RING_WAKE_TRANSIT_CAP_MS))
    }

    /** How long a wake was on its way, or null when either end of it is unknown. */
    private fun transitOf(sentTimeMs: Long, networkNowMs: Long?): Long? = if (networkNowMs == null || sentTimeMs <= 0) null else (networkNowMs - sentTimeMs).coerceAtLeast(0)
}

/**
 * The "process death" row of `docs/protocols/calls.md`, "State machine", for the step that reads the call log at the next
 * start with keys open: every row still `IN_PROGRESS` becomes `FAILED`, and one younger than two
 * minutes also gets a best-effort `end{failed}`.
 */
object InterruptedCalls {

    /**
     * Whether a row created at [createdAtWallMs] gets the best-effort `end{failed}` at
     * [nowWallMs]. Both are wall-clock times, as the row's `created_at` is, which survives a reboot where
     * the monotonic clock does not; a row that appears to come from the future gets none.
     */
    fun shouldSendEnd(createdAtWallMs: Long, nowWallMs: Long): Boolean = nowWallMs - createdAtWallMs in 0 until CallConstants.INTERRUPTED_END_WINDOW_MS
}
