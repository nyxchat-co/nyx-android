package com.nyx.nyxchat.domain.gcall

/**
 * When and to whom a participant sends its media key (`docs/protocols/group-calls.md`, "Keys"). A value that takes events with a clock
 * reading and returns what to do, so the timing and the recipients are tested without a room or a timer. The iOS app has the same plan
 * with the same constants.
 *
 * - **Proven.** A participant is proven once a message from it opened in the pair session of the member its pseudonym belongs to; a
 *   `need` proves as a key does. Our key, in whatever message, goes to proven participants only.
 * - **Blind sends.** A `need` is all that goes out before any proof: one to each participant when it appears. A member has at most
 *   [BLIND_BUDGET] of them out per connect and one participant at most [BLIND_PER_PID]; a further pseudonym of that member gets a cover
 *   packet. What a participant cost its member is given back when it is proven, and after a reconnect.
 * - **Hello.** A participant that was there when we arrived is sent our key as it is, at once, when it is proven.
 * - **Welcome.** A proven newcomer is sent our key ratcheted one step; proofs within [JOIN_BATCH_MS] share the step. While a rotation is
 *   waiting it is sent none: the fresh key comes to it with the others.
 * - **Leave.** When someone who held our key leaves, everyone makes a fresh key, sends it to the proven participants for index 0, where it
 *   replaces the old key in place, and switches its own encryption [ACTIVATE_DELAY_MS] later. Leaves within [LEAVE_BATCH_MS] share one
 *   rotation, deferred at most [LEAVE_MAX_DEFER_MS]. The leaver's key is dropped at once.
 * - **Missing key.** A participant whose key has not arrived [MISSING_KEY_MS] after it appeared is sent `need`, again every
 *   [NEED_REPEAT_MS]; an unproven one only while its member has blind sends left. A `need` is answered at most once per [NEED_ANSWER_MS]
 *   per asker. A proven participant whose frames cannot be opened counts as one whose key has not arrived; the frames of an unproven one
 *   ask for nothing.
 *
 * - **Our own seats.** A seat of our own account gets cover packets only, as many as another participant gets messages, and counts
 *   as having held our key, so its leave rotates it: the media node sees one pair like every other.
 *
 * Every batch is one packet to every other identity in the room: a cover packet goes to those who get nothing real.
 */
class GroupCallKeyPlan {
    sealed interface Event {
        /** Already in the room when we arrived; [member] is null when its pseudonym belongs to no one on the roster. */
        data class PeerPresent(val pid: String, val member: String?, val now: Long) : Event {
            // [member] is a DID, which names a person
            override fun toString(): String = "PeerPresent"
        }

        /** Joined while we were in the room. */
        data class PeerJoined(val pid: String, val member: String?, val now: Long) : Event {
            override fun toString(): String = "PeerJoined"
        }

        /** The roster grew and [pid] now belongs to [member]. */
        data class Mapped(val pid: String, val member: String, val now: Long) : Event {
            override fun toString(): String = "Mapped"
        }

        data class PeerLeft(val pid: String, val now: Long) : Event

        /** [pid] is a seat of our own account, new in the room or now known as one. */
        data class Own(val pid: String, val now: Long) : Event

        /** A key of [pid] opened in the session of [member]. */
        data class KeyReceived(val pid: String, val member: String, val now: Long) : Event {
            override fun toString(): String = "KeyReceived"
        }

        /** A `need` of [pid] opened in the session of [member]. */
        data class NeedReceived(val pid: String, val member: String, val now: Long) : Event {
            override fun toString(): String = "NeedReceived"
        }

        /** Frames of [pid] cannot be opened: its key is missing or wrong. */
        data class KeyMissing(val pid: String, val now: Long) : Event

        /** The room came back after a drop and the plan has been brought up to date with it: our key goes to every proven participant and a `need` to each. */
        data class Resend(val now: Long) : Event

        data class Tick(val now: Long) : Event
    }

    sealed interface Effect {
        /** Send our key as it is now to [to], a cover packet to each of [covers]. */
        data class SendOwn(val to: List<String>, val covers: List<String> = emptyList()) : Effect

        /** Move our key one step on its ratchet, then send the result to [to], a cover packet to each of [covers]. */
        data class RatchetAndSend(val to: List<String>, val covers: List<String>) : Effect

        /** Make a fresh key and send it to [to], a cover packet to each of [covers]; it is not used for encrypting until [Activate]. */
        data class Rotate(val to: List<String>, val covers: List<String>) : Effect

        data object Activate : Effect

        data class DropKey(val pid: String) : Effect

        data class SendNeed(val to: String) : Effect

        data class SendCover(val to: String) : Effect
    }

    private class Peer(val since: Long, val late: Boolean, var member: String?) {
        var proven = false
        var hasKey = false
        var sentKey = false
        var lastNeed: Long? = null
        var lastAnswer: Long? = null

        /** The blind sends it cost its member. */
        var charged = 0

        /** When the second cover to a seat of our own goes. */
        var coverDue: Long? = null
    }

    private class Early(val member: String, val hasKey: Boolean)

    private val peers = LinkedHashMap<String, Peer>()
    private val early = HashMap<String, Early>()
    private val blind = HashMap<String, Int>()
    private val joiners = ArrayList<String>()
    private var joinDue: Long? = null
    private var leaveFirst: Long? = null
    private var leaveLast: Long? = null
    private var activateAt: Long? = null

    /** The participants a key or a `need` of whom opened. */
    val proven: List<String> get() = peers.filterValues { it.proven }.keys.toList()

    /** When a [Event.Tick] next has something to do, or null while nothing is pending; the caller sleeps until then. */
    val nextDue: Long?
        get() {
            val due = (listOfNotNull(joinDue, leaveDue(), activateAt) + peers.values.mapNotNull { it.coverDue }).toMutableList()
            for (peer in peers.values) if (!peer.hasKey) due += peer.lastNeed?.let { it + NEED_REPEAT_MS } ?: (peer.since + MISSING_KEY_MS)
            return due.minOrNull()
        }

    fun handle(event: Event): List<Effect> = when (event) {
        is Event.PeerPresent -> arrive(event.pid, event.member, late = false, event.now)
        is Event.PeerJoined -> arrive(event.pid, event.member, late = true, event.now)
        is Event.Mapped -> mapped(event)
        is Event.PeerLeft -> left(event)
        is Event.Own -> own(event.pid, event.now)
        is Event.KeyReceived -> received(event.pid, event.member, key = true, event.now)
        is Event.NeedReceived -> received(event.pid, event.member, key = false, event.now)
        is Event.KeyMissing -> keyMissing(event.pid, event.now)
        is Event.Resend -> resend(event.now)
        is Event.Tick -> tick(event.now)
    }

    private fun arrive(pid: String, member: String?, late: Boolean, now: Long): List<Effect> {
        if (pid in peers) return emptyList()
        val peer = Peer(now, late, member)
        peers[pid] = peer
        early.remove(pid)?.let {
            peer.proven = true
            peer.hasKey = it.hasKey
            peer.member = it.member
        }
        peer.lastNeed = now.takeIf { late }
        return when {
            !peer.proven -> blindNeed(pid, peer)
            !late -> give(pid, peer, now)
            // It proved itself before we saw it. Our own `need` proves us to it, so its keys, this one and the next, do not wait for the welcome
            else -> welcome(pid, peer, now) + Effect.SendNeed(pid)
        }
    }

    private fun own(pid: String, now: Long): List<Effect> {
        val peer = peers.getOrPut(pid) { Peer(now, late = true, member = null) }
        // Nothing is ever asked of it: its key would open nothing here
        peer.hasKey = true
        peer.sentKey = true
        peer.coverDue = now + JOIN_BATCH_MS
        return listOf(Effect.SendCover(pid))
    }

    private fun mapped(event: Event.Mapped): List<Effect> {
        val peer = peers[event.pid] ?: return emptyList()
        if (peer.member != null) return emptyList()
        peer.member = event.member
        if (peer.proven) return emptyList()
        peer.lastNeed = event.now
        return blindNeed(event.pid, peer)
    }

    private fun blindNeed(pid: String, peer: Peer): List<Effect> = listOf(if (spend(peer)) Effect.SendNeed(pid) else Effect.SendCover(pid))

    private fun give(pid: String, peer: Peer, now: Long): List<Effect> {
        peer.sentKey = true
        peer.lastAnswer = now
        return listOf(Effect.SendOwn(listOf(pid)))
    }

    private fun welcome(pid: String, peer: Peer, now: Long): List<Effect> {
        if (leaveFirst != null) return emptyList()
        peer.lastAnswer = now
        joiners.add(pid)
        if (joinDue == null) joinDue = now + JOIN_BATCH_MS
        return emptyList()
    }

    private fun left(event: Event.PeerLeft): List<Effect> {
        early.remove(event.pid)
        joiners.remove(event.pid)
        val peer = peers.remove(event.pid) ?: return emptyList()
        if (peer.sentKey) {
            if (leaveFirst == null) leaveFirst = event.now
            leaveLast = event.now
        }
        return listOf(Effect.DropKey(event.pid))
    }

    private fun received(pid: String, member: String, key: Boolean, now: Long): List<Effect> {
        val peer = peers[pid]
        if (peer == null) {
            early[pid] = Early(member, key || early[pid]?.hasKey == true)
            return emptyList()
        }
        val first = !peer.proven
        if (first) refund(peer)
        peer.member = member
        if (key) peer.hasKey = true
        peer.proven = true
        if (first) return if (peer.late) welcome(pid, peer, now) else give(pid, peer, now)
        if (key || pid in joiners || peer.lastAnswer?.let { now - it < NEED_ANSWER_MS } == true) return emptyList()
        return give(pid, peer, now)
    }

    private fun resend(now: Long): List<Effect> {
        val to = proven
        to.forEach { peers.getValue(it).sentKey = true }
        val needs = peers.flatMap { (pid, peer) ->
            peer.lastNeed = now
            // What it was sent before the drop may never have reached it
            refund(peer)
            if (peer.proven) listOf(Effect.SendNeed(pid)) else blindNeed(pid, peer)
        }
        return if (to.isEmpty()) needs else listOf(Effect.SendOwn(to, coversFor(to))) + needs
    }

    private fun tick(now: Long): List<Effect> {
        val effects = ArrayList<Effect>()
        val due = leaveDue()
        if (due != null && now >= due) {
            val to = proven
            leaveFirst = null
            leaveLast = null
            joiners.clear()
            joinDue = null
            activateAt = now + ACTIVATE_DELAY_MS
            to.forEach { peers.getValue(it).sentKey = true }
            effects.add(Effect.Rotate(to, coversFor(to)))
        }
        if (activateAt?.let { now >= it } == true) {
            activateAt = null
            effects.add(Effect.Activate)
        }
        if (joinDue?.let { now >= it } == true) {
            if (activateAt != null) {
                // A ratchet step now would be taken from the key that is about to be replaced
                joinDue = activateAt
            } else {
                val to = joiners.filter { it in peers }
                joiners.clear()
                joinDue = null
                to.forEach { peers.getValue(it).sentKey = true }
                if (to.isNotEmpty()) effects.add(Effect.RatchetAndSend(to, coversFor(to)))
            }
        }
        for ((pid, peer) in peers) {
            if (peer.coverDue?.let { now >= it } != true) continue
            peer.coverDue = null
            effects.add(Effect.SendCover(pid))
        }
        chase(now, effects)
        return effects
    }

    private fun chase(now: Long, effects: MutableList<Effect>) {
        for ((pid, peer) in peers) {
            if (peer.hasKey) continue
            val due = peer.lastNeed?.let { it + NEED_REPEAT_MS } ?: (peer.since + MISSING_KEY_MS)
            if (now < due) continue
            peer.lastNeed = now
            if (peer.proven || spend(peer)) effects.add(Effect.SendNeed(pid))
        }
    }

    private fun keyMissing(pid: String, now: Long): List<Effect> {
        val peer = peers[pid]?.takeIf { it.proven } ?: return emptyList()
        // Also when it was asked a moment ago: the `need` then repeats until a key comes
        peer.hasKey = false
        if (peer.lastNeed?.let { now - it < NEED_REPEAT_MS } == true) return emptyList()
        peer.lastNeed = now
        return listOf(Effect.SendNeed(pid))
    }

    private fun spend(peer: Peer): Boolean {
        val used = blind[peer.member ?: return false] ?: 0
        if (used >= BLIND_BUDGET || peer.charged >= BLIND_PER_PID) return false
        blind[peer.member!!] = used + 1
        peer.charged++
        return true
    }

    private fun refund(peer: Peer) {
        peer.member?.let { blind[it] = (blind[it] ?: 0) - peer.charged }
        peer.charged = 0
    }

    private fun leaveDue(): Long? {
        val first = leaveFirst ?: return null
        val last = leaveLast ?: return null
        return minOf(last + LEAVE_BATCH_MS, first + LEAVE_MAX_DEFER_MS)
    }

    private fun coversFor(to: List<String>): List<String> = peers.keys.filter { it !in to }

    companion object {
        const val RING_SIZE = 16
        const val KEY_INDEX = 0
        const val BLIND_BUDGET = 8
        const val BLIND_PER_PID = 3
        const val JOIN_BATCH_MS = 500L
        const val LEAVE_BATCH_MS = 3_000L
        const val LEAVE_MAX_DEFER_MS = 10_000L
        const val ACTIVATE_DELAY_MS = 250L
        const val MISSING_KEY_MS = 3_000L
        const val NEED_REPEAT_MS = 5_000L
        const val NEED_ANSWER_MS = 5_000L
    }
}
