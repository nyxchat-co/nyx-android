package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Effect
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Event

/** The key plan of the 1.0 apps, kept as they shipped it, for the tests of a call that has both. */
class GroupCallKeyPlanOf10 {
    private class Peer(val since: Long, val late: Boolean, var member: String?) {
        var proven = false
        var hasKey = false
        var sentKey = false
        var lastNeed: Long? = null
        var lastAnswer: Long? = null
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

    private val proven: List<String> get() = peers.filterValues { it.proven }.keys.toList()

    fun handle(event: Event): List<Effect> = when (event) {
        is Event.PeerPresent -> arrive(event.pid, event.member, late = false, event.now)
        is Event.PeerJoined -> arrive(event.pid, event.member, late = true, event.now)
        is Event.Mapped -> mapped(event)
        is Event.PeerLeft -> left(event)
        is Event.Own -> error("the ten are ten members, none of them a device of one account")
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
        if (peer.proven) return if (late) welcome(pid, now) else give(pid, peer)
        peer.lastNeed = now.takeIf { late }
        return blindSend(pid, peer, need = late)
    }

    private fun mapped(event: Event.Mapped): List<Effect> {
        val peer = peers[event.pid] ?: return emptyList()
        if (peer.member != null) return emptyList()
        peer.member = event.member
        if (peer.proven) return emptyList()
        peer.lastNeed = event.now
        return blindSend(event.pid, peer, need = peer.late)
    }

    private fun blindSend(pid: String, peer: Peer, need: Boolean): List<Effect> {
        if (!spend(peer.member)) return listOf(Effect.SendCover(pid))
        if (need) return listOf(Effect.SendNeed(pid))
        peer.sentKey = true
        return listOf(Effect.SendOwn(listOf(pid)))
    }

    private fun give(pid: String, peer: Peer): List<Effect> {
        peer.sentKey = true
        return listOf(Effect.SendOwn(listOf(pid)))
    }

    private fun welcome(pid: String, now: Long): List<Effect> {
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
        peer.member = member
        if (key) peer.hasKey = true
        val first = !peer.proven
        peer.proven = true
        if (first && !peer.sentKey) {
            peer.lastAnswer = now
            return if (peer.late) welcome(pid, now) else give(pid, peer)
        }
        if (key || pid in joiners || peer.lastAnswer?.let { now - it < NEED_ANSWER_MS } == true) return emptyList()
        peer.lastAnswer = now
        return listOf(Effect.SendOwn(listOf(pid)))
    }

    private fun resend(now: Long): List<Effect> {
        val to = proven
        if (to.isEmpty()) return emptyList()
        to.forEach {
            peers.getValue(it).apply {
                sentKey = true
                lastNeed = now
            }
        }
        return listOf(Effect.SendOwn(to, coversFor(to))) + to.map { Effect.SendNeed(it) }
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
        chase(now, effects)
        return effects
    }

    private fun chase(now: Long, effects: MutableList<Effect>) {
        for ((pid, peer) in peers) {
            if (peer.hasKey) continue
            val due = peer.lastNeed?.let { it + NEED_REPEAT_MS } ?: (peer.since + MISSING_KEY_MS)
            if (now >= due) ask(pid, peer, now)?.let(effects::add)
        }
    }

    private fun keyMissing(pid: String, now: Long): List<Effect> {
        val peer = peers[pid] ?: return emptyList()
        if (peer.lastNeed?.let { now - it < NEED_REPEAT_MS } == true) return emptyList()
        return listOfNotNull(ask(pid, peer, now))
    }

    /** A `need` for [pid]: free once it is proven, else it costs one of its member's blind sends. */
    private fun ask(pid: String, peer: Peer, now: Long): Effect? {
        peer.lastNeed = now
        if (peer.proven) return Effect.SendNeed(pid)
        return Effect.SendNeed(pid).takeIf { spend(peer.member) }
    }

    private fun spend(member: String?): Boolean {
        val used = blind[member ?: return false] ?: 0
        if (used >= BLIND_BUDGET) return false
        blind[member] = used + 1
        return true
    }

    private fun leaveDue(): Long? {
        val first = leaveFirst ?: return null
        val last = leaveLast ?: return null
        return minOf(last + LEAVE_BATCH_MS, first + LEAVE_MAX_DEFER_MS)
    }

    private fun coversFor(to: List<String>): List<String> = peers.keys.filter { it !in to }

    private companion object {
        const val BLIND_BUDGET = 2
        const val JOIN_BATCH_MS = 500L
        const val LEAVE_BATCH_MS = 3_000L
        const val LEAVE_MAX_DEFER_MS = 10_000L
        const val ACTIVATE_DELAY_MS = 250L
        const val MISSING_KEY_MS = 3_000L
        const val NEED_REPEAT_MS = 5_000L
        const val NEED_ANSWER_MS = 5_000L
    }
}
