package com.nyx.nyxchat.domain.call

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
