package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallOutcome

/** What is known of one ring id. */
internal sealed interface RingFact {
    /** The wake came and its frame is not read yet. */
    data object Open : RingFact

    /** The frame was read first, so a wake that comes later rings nothing. */
    data object Read : RingFact

    /**
     * The ring is over: cancelled, declined, run out or taken by an offer. [outcome] is what the person already knows of it, and files
     * an offer of it that is read later with no notice. A [cancelled] ring has no caller left, so its offer never rings.
     */
    data class Settled(val outcome: CallOutcome? = null, val cancelled: Boolean = false) : RingFact
}

/**
 * The facts by ring id, the mediator's name for one ring, which both its wake and its call-lane frame carry. The id ties the two, in
 * whichever order they come. Memory only: a process death forgets it, and so do a sign-out and an erase, which both end the process.
 * The caller holds [CallManager]'s lock.
 */
internal class PushRings(private val clock: CallClock) {
    private class Entry(val fact: RingFact, val atMs: Long)

    private val entries = LinkedHashMap<Long, Entry>()

    /** A wake came. False when its id is known already, so that it rings nothing. */
    fun open(ringId: Long): Boolean {
        if (factOf(ringId) != null) return false
        put(ringId, RingFact.Open)
        return true
    }

    /** The frame of [ringId] was read. Returns how its ring ended, when it did. */
    fun read(ringId: Long): RingFact.Settled? {
        val settled = factOf(ringId) as? RingFact.Settled
        if (settled == null) put(ringId, RingFact.Read)
        return settled
    }

    /** The ring [ringId] is over. An outcome kept before stays when there is no [outcome]. */
    fun settle(ringId: Long, outcome: CallOutcome? = null) = settledOf(ringId).let { put(ringId, it.copy(outcome = outcome ?: it.outcome)) }

    /** The caller ended the ring [ringId]. */
    fun cancel(ringId: Long) = put(ringId, settledOf(ringId).copy(cancelled = true))

    /** The ring [ringId] was no offer's: no outcome of it files one. */
    fun forget(ringId: Long) = put(ringId, settledOf(ringId).copy(outcome = null))

    private fun settledOf(ringId: Long) = factOf(ringId) as? RingFact.Settled ?: RingFact.Settled()

    private fun factOf(ringId: Long): RingFact? {
        val entry = entries[ringId] ?: return null
        val keptMs = if (entry.fact == RingFact.Read) CallConstants.READ_RING_KEPT_MS else CallConstants.OFFER_TTL_MS
        return entry.fact.takeIf { clock.elapsedRealtimeMs() - entry.atMs <= keptMs }
    }

    private fun put(ringId: Long, fact: RingFact) {
        entries.remove(ringId)
        entries[ringId] = Entry(fact, clock.elapsedRealtimeMs())
        if (entries.size > CAPACITY) entries.remove(entries.keys.first())
    }

    private companion object {
        const val CAPACITY = 64
    }
}
