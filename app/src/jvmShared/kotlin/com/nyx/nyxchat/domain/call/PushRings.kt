package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.AnswerIntent
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase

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
 * The push-woken rings, and the facts by ring id, the mediator's name for one ring, which both its wake and its call-lane frame carry.
 * The id ties the two, in whichever order they come. Memory only: a process death forgets it, and so do a sign-out and an erase, which
 * both end the process. The caller holds [CallManager]'s lock.
 */
internal class PushRings(private val clock: CallClock) {
    private class Entry(val fact: RingFact, val atMs: Long)

    private val entries = LinkedHashMap<Long, Entry>()

    /** The ring that is up and has no offer yet. */
    var up: PushRing? = null
        private set

    /** The last push ring that ended without an offer, which the ended screen is about while no call ended. */
    var ended: PushRing? = null
        private set

    /** [ended] while no offer and no group call has shown whose it was. */
    private val unexplained: PushRing? get() = ended?.takeUnless { it.claimed || it.end == GenericRing.TAKEN || it.end == GenericRing.NONE }

    fun start(wake: Wake, dismiss: DismissToken?) {
        up = PushRing().apply {
            add(wake)
            this.dismiss = dismiss
        }
    }

    /** A 1:1 offer is the call that rang: the ring is taken, and every wake of it with it. */
    fun adopt(): PushRing? = up?.also { ring ->
        ring.end = GenericRing.TAKEN
        ring.dropDismiss()
        ring.wakes.forEach { settle(it.ringId) }
        up = null
    }

    /** Ends the ring that is up. [remember] keeps the [outcome] for the offer that drains later. */
    fun finish(outcome: CallOutcome, notify: Boolean, remember: Boolean) {
        up?.let { ring ->
            ring.dropDismiss()
            // A caller who left before the person declined the others has not been told of, and one who has an outcome keeps it
            val told = ring.wakes.filter { it.ringId in ring.ringIds || (outcome != CallOutcome.DECLINED && settledOf(it.ringId).outcome == null) }
            told.forEach { settle(it.ringId, outcome.takeIf { remember }) }
            ring.end = when {
                outcome == CallOutcome.DECLINED -> GenericRing.OVER
                ring.consent.answered -> GenericRing.CONSENTED
                else -> GenericRing.MISSED
            }
            ring.endedAtMs = clock.elapsedRealtimeMs()
            ring.noticeStands = notify
        }
        ended = up
        up = null
    }

    /**
     * Gives up the callers the Answer was given to, when a caller who was not among them is still in time. False leaves the ring as it
     * is, and always does one that a group call claimed, whose Answer is that call's.
     */
    fun giveUpAnswered(outcome: CallOutcome, nowMs: Long): Boolean {
        val ring = up?.takeIf { !it.claimed && it.othersInTime(nowMs) } ?: return false
        ring.ringIds.filter(ring::answeredFor).forEach {
            ring.ringIds.remove(it)
            ring.givenUp.add(it)
            settle(it, outcome)
        }
        return true
    }

    fun claim(ringId: Long): GenericRingPort.Ring? {
        val settled = read(ringId)
        // A caller who gave up, or was given up on, has no part in a ring that still stands for others
        val standing = up?.takeUnless { (settled?.cancelled == true || settled?.outcome != null) && ringId !in it.ringIds && it.ringIds.isNotEmpty() }
        val ring = listOfNotNull(standing, unexplained).firstOrNull { it.holds(ringId) }
        return when {
            // It ran its course before the group call was read: what is left of it is taken all the same, and a declined one is over
            ring == null -> settled?.outcome?.let { outcome -> PushRing().apply { end = if (outcome == CallOutcome.DECLINED) GenericRing.OVER else GenericRing.TAKEN } }
            ring.claimed -> null
            // An Answer given to another ring is not this call's: the ring goes on for who it was given to, and this call has its start
            ring.consent.answered && !ring.answeredFor(ringId) -> {
                ring.ringIds.remove(ringId)
                null
            }
            else -> {
                ring.claimed = true
                ring
            }
        }
    }

    fun besideStart(): GenericRingPort.Ring? = up ?: unexplained?.takeIf { it.endedLately() }

    /** An offer of [ringId] was read: the ring that ended and was its own is no group call's, and its notice stays. */
    fun explain(ringId: Long?) {
        if (ringId != null) ended?.takeIf { it.end != GenericRing.NONE && it.holds(ringId) }?.end = GenericRing.TAKEN
    }

    /** How [ring] stands, with the manager in [phase]. */
    fun standing(ring: PushRing, phase: CallPhase): GenericRing = when (val end = ring.end) {
        null -> when {
            phase == CallPhase.UNLOCKING -> GenericRing.UNLOCKING
            ring.consent.intent == AnswerIntent.AWAITING_ADDRESS -> GenericRing.ASKED
            // The app's PIN alone fetches too, and is no answer
            ring.consent.answered -> GenericRing.ANSWERED
            else -> GenericRing.WAITING
        }
        // Another call that rings or is on took the place of the one that was answered
        GenericRing.CONSENTED -> if (ring.endedLately() && phase.isIdle) end else GenericRing.MISSED
        else -> end
    }

    private fun PushRing.endedLately() = clock.elapsedRealtimeMs() - endedAtMs <= CallConstants.UNEXPLAINED_RING_KEPT_MS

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

/** A push-woken ring that has no offer yet, with every wake it stands for. */
internal class PushRing : GenericRingPort.Ring {
    val wakes = ArrayList<Wake>()

    /** The ids of the wakes whose caller may still call. */
    val ringIds = HashSet<Long>()

    /** The ids that left with an outcome of their own while the ring went on for others. */
    val givenUp = HashSet<Long>()

    /** The latest local deadline of those, or null when none is left. */
    val deadlineMs: Long? get() = wakes.filter { it.ringId in ringIds }.maxOfOrNull { it.deadlineMs }

    val consent = Consent()

    /** What dismisses the ring of the wake that started this one. No later caller's: one decline tells one caller. */
    var dismiss: DismissToken? = null

    /** The ids that rang as Answer was tapped: the Answer is theirs, and of no ring that came since. */
    private var answeredIds = emptySet<Long>()

    fun answerGiven() {
        answeredIds = ringIds.toSet()
    }

    /** Whether an Answer given here is one for the ring [ringId]; a frame with no id is tied to no push. */
    fun answeredFor(ringId: Long?) = ringId in answeredIds

    /** An Answer was given, and a caller who was not among those it was given to may still call at [nowMs]. */
    fun othersInTime(nowMs: Long) = answeredIds.isNotEmpty() && wakes.any { it.ringId in ringIds && it.ringId !in answeredIds && it.deadlineMs > nowMs }

    override val addressConfirmed: Boolean get() = consent.addressConfirmed

    /** A group call's `gcall-ring` was read for it. */
    var claimed = false

    /** How it ended, null while it is up. */
    var end: GenericRing? = null
    var endedAtMs = 0L
    var noticeStands = false

    fun add(wake: Wake) {
        wakes.add(wake)
        ringIds.add(wake.ringId)
    }

    fun holds(ringId: Long) = wakes.any { it.ringId == ringId }

    /** Hands [dismiss] over, once, while the caller of the starting wake still rings. */
    fun takeDismiss(): DismissToken? = dismiss?.takeIf { wakes.first().ringId in ringIds }?.also { dismiss = null }

    /** No dismiss is posted for this ring any more. */
    fun dropDismiss() {
        dismiss?.wipe()
        dismiss = null
    }
}

internal class Wake(val ringId: Long, val deadlineMs: Long)
