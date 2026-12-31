package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Effect
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Event

/** The key plan of the iPhone 1.0 app, for the rows of a call that has it and the app of today. */
class GroupCallKeyPlanOf10OnIos {
    private class Peer(val since: Long, val member: String?) {
        var hasKey = false
        var lastNeed: Long? = null
        var proven = false
        var holdsKey = false
        var awaitsWelcome = false
    }

    private val peers = sortedMapOf<String, Peer>()
    private val parked = HashMap<String, Pair<String, Boolean>>()
    private val blind = HashMap<String, Int>()
    private val joiners = ArrayList<String>()
    private var joinDue: Long? = null
    private var leaveFirst: Long? = null
    private var leaveLast: Long? = null
    private var activateAt: Long? = null
    private val lastAnswer = HashMap<String, Long>()
    private val lastFailureNeed = HashMap<String, Long>()

    private val proven get() = peers.filterValues { it.proven }.keys.toList()

    fun handle(event: Event): List<Effect> = when (event) {
        is Event.PeerPresent -> present(event)
        is Event.PeerJoined -> joined(event)
        is Event.Mapped -> error("the app reports a pid once it is mapped")
        is Event.PeerLeft -> left(event)
        is Event.Own -> error("the ten are ten members, none of them a device of one account")
        is Event.KeyReceived -> {
            proved(event.pid, event.member, event.now)
            peers[event.pid]?.hasKey = true
            parked.computeIfPresent(event.pid) { _, proof -> proof.first to true }
            emptyList()
        }
        is Event.NeedReceived -> {
            proved(event.pid, event.member, event.now)
            needed(event.pid, event.now)
        }
        is Event.KeyMissing -> keyFailed(event.pid, event.now)
        is Event.Resend -> if (peers.isEmpty()) emptyList() else listOf(Effect.SendOwn(proven)) + proven.map { Effect.SendNeed(it) }
        is Event.Tick -> tick(event.now)
    }

    private fun present(event: Event.PeerPresent): List<Effect> {
        val peer = arrive(event.pid, event.member, event.now)
        val allowed = mayBlindSend(peer)
        peer.holdsKey = allowed
        return listOf(if (allowed) Effect.SendOwn(listOf(event.pid)) else Effect.SendCover(event.pid))
    }

    private fun joined(event: Event.PeerJoined): List<Effect> {
        val peer = arrive(event.pid, event.member, event.now)
        peer.lastNeed = event.now
        peer.awaitsWelcome = true
        val allowed = mayBlindSend(peer)
        if (peer.proven) queueWelcome(event.pid, event.now)
        return listOf(if (allowed) Effect.SendNeed(event.pid) else Effect.SendCover(event.pid))
    }

    private fun arrive(pid: String, member: String?, now: Long) = Peer(now, member).also { peer ->
        parked.remove(pid)?.takeIf { it.first == member }?.let {
            peer.proven = true
            peer.hasKey = it.second
        }
        peers[pid] = peer
    }

    private fun left(event: Event.PeerLeft): List<Effect> {
        parked.remove(event.pid)
        val peer = peers.remove(event.pid) ?: return emptyList()
        joiners.remove(event.pid)
        lastAnswer.remove(event.pid)
        lastFailureNeed.remove(event.pid)
        if (peer.holdsKey || peer.proven) {
            if (leaveFirst == null) leaveFirst = event.now
            leaveLast = event.now
        }
        return listOf(Effect.DropKey(event.pid))
    }

    private fun proved(pid: String, member: String, now: Long) {
        val peer = peers[pid]
        if (peer == null) {
            parked[pid] = member to (parked[pid]?.second ?: false)
            return
        }
        peer.proven = true
        if (peer.awaitsWelcome) queueWelcome(pid, now)
    }

    private fun needed(pid: String, now: Long): List<Effect> {
        val peer = peers[pid]?.takeIf { !it.awaitsWelcome } ?: return emptyList()
        if (lastAnswer[pid]?.let { now - it < NEED_ANSWER_MS } == true) return emptyList()
        lastAnswer[pid] = now
        peer.holdsKey = true
        return listOf(Effect.SendOwn(listOf(pid)))
    }

    private fun keyFailed(pid: String, now: Long): List<Effect> {
        val peer = peers[pid]?.takeIf { it.proven } ?: return emptyList()
        if (lastFailureNeed[pid]?.let { now - it < NEED_REPEAT_MS } == true) return emptyList()
        lastFailureNeed[pid] = now
        peer.hasKey = false
        peer.lastNeed = now
        return listOf(Effect.SendNeed(pid))
    }

    private fun mayBlindSend(peer: Peer): Boolean {
        if (peer.proven) return true
        val used = blind[peer.member ?: return false] ?: 0
        if (used >= BLIND_BUDGET) return false
        blind[peer.member] = used + 1
        return true
    }

    private fun queueWelcome(pid: String, now: Long) {
        if (leaveFirst != null) {
            peers[pid]?.awaitsWelcome = false
            return
        }
        if (pid !in joiners) joiners += pid
        if (joinDue == null) joinDue = now + JOIN_BATCH_MS
    }

    private fun served(pids: List<String>) = pids.forEach {
        peers[it]?.awaitsWelcome = false
        peers[it]?.holdsKey = true
    }

    private fun tick(now: Long): List<Effect> {
        val effects = ArrayList<Effect>()
        val leaveDue = leaveFirst?.let { minOf(leaveLast!! + LEAVE_BATCH_MS, it + LEAVE_MAX_DEFER_MS) }
        if (leaveDue != null && now >= leaveDue) {
            val to = proven
            leaveFirst = null
            leaveLast = null
            joiners.clear()
            joinDue = null
            served(to)
            activateAt = now + ACTIVATE_DELAY_MS
            effects += Effect.Rotate(to, emptyList())
        }
        if (activateAt?.let { now >= it } == true) {
            activateAt = null
            effects += Effect.Activate
        }
        if (joinDue?.let { now >= it } == true) {
            if (activateAt != null) {
                joinDue = activateAt
            } else {
                val to = joiners.filter { peers[it]?.proven == true }
                joiners.clear()
                joinDue = null
                served(to)
                if (to.isNotEmpty()) effects += Effect.RatchetAndSend(to, emptyList())
            }
        }
        for ((pid, peer) in peers) {
            if (peer.hasKey || now < (peer.lastNeed?.let { it + NEED_REPEAT_MS } ?: (peer.since + MISSING_KEY_MS))) continue
            peer.lastNeed = now
            effects += if (mayBlindSend(peer)) Effect.SendNeed(pid) else Effect.SendCover(pid)
        }
        return effects
    }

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
