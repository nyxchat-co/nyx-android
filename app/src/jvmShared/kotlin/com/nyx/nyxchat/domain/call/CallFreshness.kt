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

    /** Whether an offer that sat [ageMs] in the queue may still ring: `age_ms < 50 000`. */
    fun isFresh(ageMs: Long): Boolean = ageMs.coerceAtLeast(0) < CallConstants.ANSWERABLE_OFFER_AGE_MS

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

    /**
     * the calls protocol, tying a push-woken ring to its offer without a token: an outcome the user gave at
     * [outcomeAtMs] (a decline, or a ring that reached its deadline) belongs to every drained
     * offer whose queue entry predates it, `receipt − age_ms ≤ outcome time`.
     */
    fun predates(queuedAtMs: Long, outcomeAtMs: Long): Boolean = queuedAtMs <= outcomeAtMs

    /**
     * Whether a ring wake received at [receiptMs] may have been sent for an offer that entered
     * the queue at [queuedAtMs] and already reached the device over the socket. The mediator
     * sends the wake at once or after its 6 s presence check, so such a wake left by
     * `queuedAt + 6 s + margin`, and FCM drops it once its 30 s TTL has passed.
     *
     * With a send time and a network time, the wake left at `receipt − max(0, networkNow − sentTime)`. Without
     * one of them, it is taken to have left when it arrived, the latest it can have, so only a wake that
     * arrives by `queuedAt + 6 s + margin` matches: a later one may be another call's. When the send is known, an offer read at
     * [readAtMs], well before the presence check, can only have a wake that was sent at once ([latestWakeOf]).
     */
    fun wakeMatchesOffer(queuedAtMs: Long, readAtMs: Long, receiptMs: Long, sentTimeMs: Long, networkNowMs: Long?): Boolean {
        val latest = if (transitOf(sentTimeMs, networkNowMs) == null) queuedAtMs + CallConstants.RING_WAKE_PRESENCE_CHECK_MS + RING_WAKE_MATCH_MARGIN_MS else latestWakeOf(queuedAtMs, readAtMs)
        return wakeLeftBy(latest, receiptMs, sentTimeMs, networkNowMs)
    }

    /** Whether a ring wake received at [receiptMs] can have left by [latestSendMs], by the rules of [wakeMatchesOffer]. */
    fun wakeLeftBy(latestSendMs: Long, receiptMs: Long, sentTimeMs: Long, networkNowMs: Long?): Boolean {
        if (receiptMs > latestSendMs + CallConstants.RING_WAKE_FCM_TTL_MS) return false
        return receiptMs - (transitOf(sentTimeMs, networkNowMs) ?: 0) <= latestSendMs
    }

    /**
     * The latest the wake of a ring that entered the queue at [queuedAtMs] and was read at [readAtMs] can have left. One that is read
     * well before the presence check is acknowledged by then, so only a wake that was sent at once is on its way.
     */
    fun latestWakeOf(queuedAtMs: Long, readAtMs: Long): Long {
        val check = if (readAtMs - queuedAtMs < READ_BEFORE_CHECK_MS) 0 else CallConstants.RING_WAKE_PRESENCE_CHECK_MS
        return queuedAtMs + check + RING_WAKE_MATCH_MARGIN_MS
    }

    /**
     * Whether a ring wake received at [receiptMs] may be that of a call that entered the queue at [queuedAtMs] and that is read only now.
     * Unlike in [wakeMatchesOffer] an unknown transit rules nothing out, and a wake that left before the call reached the queue is not its.
     */
    fun wakeMayBeOf(queuedAtMs: Long, receiptMs: Long, sentTimeMs: Long, networkNowMs: Long?): Boolean {
        val sends = queuedAtMs - QUEUED_AT_ERROR_MS..queuedAtMs + CallConstants.RING_WAKE_PRESENCE_CHECK_MS + RING_WAKE_MATCH_MARGIN_MS
        val transit = transitOf(sentTimeMs, networkNowMs) ?: return receiptMs in sends.first..sends.last + CallConstants.RING_WAKE_FCM_TTL_MS
        return receiptMs - transit in sends
    }

    /** How long a wake was on its way, or null when either end of it is unknown. */
    private fun transitOf(sentTimeMs: Long, networkNowMs: Long?): Long? = if (networkNowMs == null || sentTimeMs <= 0) null else (networkNowMs - sentTimeMs).coerceAtLeast(0)

    /**
     * Slack for [wakeMatchesOffer]: the mediator's presence check and its request to FCM, and
     * the error of the network time against FCM's `sentTime`.
     */
    private const val RING_WAKE_MATCH_MARGIN_MS = 2_000L

    /** Leaves the acknowledgement two seconds to reach the mediator before its presence check. */
    private const val READ_BEFORE_CHECK_MS = 4_000L

    /** How much later than it did a call can seem to have entered the queue: its frame's own way here, which over Tor takes seconds. */
    private const val QUEUED_AT_ERROR_MS = 5_000L
}

/**
 * The "process death" row of `docs/protocols/calls.md`, "State machine", for the step that reads the call log at the next
 * start with keys open: every row still `IN_PROGRESS` becomes `FAILED`, and one younger than two
 * minutes also gets a best-effort `end{failed}`.
 */
object InterruptedCalls {

    /**
     * Whether a row created at [createdAtWallMs] gets the best-effort `end{failed}` at
     * [nowWallMs]. Both are the wall-clock `created_at` of the calls protocol, which survives a reboot where
     * the monotonic clock does not; a row that appears to come from the future gets none.
     */
    fun shouldSendEnd(createdAtWallMs: Long, nowWallMs: Long): Boolean = nowWallMs - createdAtWallMs in 0 until CallConstants.INTERRUPTED_END_WINDOW_MS
}
