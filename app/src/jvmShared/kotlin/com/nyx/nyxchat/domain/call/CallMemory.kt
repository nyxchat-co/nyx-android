package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallOutcome

/**
 * The last [capacity] inbound `seq` values of one call (`docs/protocols/calls.md`, "State machine"): a `(call_id, sender,
 * seq)` seen before is a redelivery and is dropped. A call has one sender of inbound signals, its
 * peer, so the seq alone keys the window.
 */
internal class SeqWindow(private val capacity: Int = CallConstants.SEQ_WINDOW) {
    private val order = ArrayDeque<Long>()
    private val seen = HashSet<Long>()

    /** Adds [seq]; false when the window already holds it. */
    fun add(seq: Long): Boolean {
        if (!seen.add(seq)) return false
        order.addLast(seq)
        if (order.size > capacity) seen.remove(order.removeFirst())
        return true
    }
}

/**
 * Outcomes the user gave on push-woken rings that had no offer yet: a decline, a ring that
 * reached its local deadline, or a `FETCHING` that found nothing. Memory only, so a process death
 * forgets them, as the calls protocol accepts.
 *
 * A ring wake carries no token, so a drained offer is matched by time on the device's monotonic
 * clock: it belongs to the first outcome given at or after the moment it entered the queue
 * (`receipt − age_ms`). An outcome is kept for the offer TTL, after which no offer it could match
 * is still queued, and is not used up by a match: every offer queued before it was covered by
 * that ring.
 */
internal class RingOutcomes(private val capacity: Int = CAPACITY) {
    private class Entry(val outcome: CallOutcome, val atMs: Long)

    private val entries = ArrayDeque<Entry>()

    fun remember(outcome: CallOutcome, atMs: Long) {
        entries.addLast(Entry(outcome, atMs))
        if (entries.size > capacity) entries.removeFirst()
    }

    /** Takes back what was remembered at [atMs]. */
    fun forget(atMs: Long) {
        entries.removeAll { it.atMs == atMs }
    }

    /** The outcome an offer that entered the queue at [queuedAtMs] is filed with, or null when it may ring. */
    fun match(queuedAtMs: Long, nowMs: Long): CallOutcome? {
        while (entries.isNotEmpty() && nowMs - entries.first().atMs > CallConstants.OFFER_TTL_MS) entries.removeFirst()
        return entries.firstOrNull { CallFreshness.predates(queuedAtMs, it.atMs) }?.outcome
    }

    private companion object {
        /** Far more push-woken rings than fit in a day of the mediator's ring-wake cap (30 per hour) would need. */
        const val CAPACITY = 64
    }
}

/**
 * The device-side ring limit of the calls protocol: more than [CallConstants.RING_SPAM_LIMIT] rings from the
 * same peer within [CallConstants.RING_SPAM_WINDOW_MS] become silent missed calls. Every fresh
 * offer that would ring counts, suppressed or not, so a peer that keeps calling stays silent until
 * it pauses for the whole window. It needs the decoded offer, so it applies once keys are open.
 */
internal class RingSpamGuard {
    private val rings = HashMap<String, ArrayDeque<Long>>()

    /** Counts a ring from the peer of [conversationId] at [nowMs]; true when it may ring. */
    fun admit(conversationId: String, nowMs: Long): Boolean {
        val times = rings.getOrPut(conversationId) { ArrayDeque() }
        while (times.isNotEmpty() && nowMs - times.first() >= CallConstants.RING_SPAM_WINDOW_MS) times.removeFirst()
        val admitted = times.size < CallConstants.RING_SPAM_LIMIT
        times.addLast(nowMs)
        if (rings.size > MAX_PEERS) {
            rings.entries.removeAll { (_, peerTimes) -> (peerTimes.lastOrNull() ?: Long.MIN_VALUE) <= nowMs - CallConstants.RING_SPAM_WINDOW_MS }
        }
        return admitted
    }

    private companion object {
        /** Peers tracked before the ones quiet for a whole window are pruned. */
        const val MAX_PEERS = 32
    }
}

/** Reads the ICE username fragment of a session description. */
internal object SdpUfrag {
    private const val PREFIX = "a=ice-ufrag:"

    /**
     * The first `a=ice-ufrag:` value of [sdp], or null when it has none. Calls bundle every
     * m-line onto one transport (`bundlePolicy = MAXBUNDLE`), so every m-line carries the
     * same one.
     */
    fun of(sdp: String): String? = sdp.lineSequence()
        .map { it.trimEnd('\r') }
        .firstOrNull { it.startsWith(PREFIX) }
        ?.substring(PREFIX.length)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}
