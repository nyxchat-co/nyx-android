package com.nyx.nyxchat.data.call

/**
 * One entry of a `getStats` report in neutral types: its [type] (`transport`, `candidate-pair`,
 * `local-candidate`, …), its [id], and its members as libwebrtc names them. [toString] leaves the
 * members out, since they hold addresses.
 */
data class StatEntry(val type: String, val id: String, val members: Map<String, Any?>) {
    override fun toString(): String = "StatEntry(type=$type, members=${members.size})"
}

/**
 * The relay-only `getStats` guard of `docs/protocols/calls.md`, "Media", run after `ACTIVE` and after each ICE
 * restart:
 * - the selected pair's local candidate is `relay`, with `relayProtocol` set and an address from
 *   one of our own TURN allocations; otherwise the call ends. This is what protects our address.
 * - its remote candidate is `relay`, or a `prflx` at one of the peer's signalled relay addresses
 *   (a remote candidate learned from a connectivity check before its `ice` batch arrived is typed
 *   `prflx`). An unmatched `prflx` asks for one more look; on the final look it fails.
 *
 * The selected pair is the one each `transport` entry names; a transport that names none falls
 * back to its nominated, succeeded pair. With no pair at all the guard asks for one more look too.
 */
internal object RelayStatsGuard {
    enum class Rule {
        NO_SELECTED_PAIR,
        LOCAL_NOT_RELAY,
        LOCAL_NO_RELAY_PROTOCOL,
        LOCAL_NOT_OUR_ALLOCATION,
        REMOTE_NOT_RELAY,
        REMOTE_PRFLX_UNMATCHED,
    }

    sealed interface Verdict {
        data object Pass : Verdict

        data class Fail(val rule: Rule) : Verdict

        data class Recheck(val rule: Rule) : Verdict
    }

    /**
     * Holds [stats] to the rule. [ours] are the addresses of the relay candidates we gathered,
     * [peers] the addresses of the relay candidates the peer signalled. On the [finalLook] a
     * [Verdict.Recheck] becomes a [Verdict.Fail].
     */
    fun check(stats: List<StatEntry>, ours: Set<String>, peers: Set<String>, finalLook: Boolean = false): Verdict {
        val byId = stats.associateBy { it.id }
        val verdicts = selectedPairs(stats, byId).map { pair -> pair?.let { checkPair(it, byId, ours, peers) } ?: Verdict.Recheck(Rule.NO_SELECTED_PAIR) }
            .ifEmpty { listOf(Verdict.Recheck(Rule.NO_SELECTED_PAIR)) }
        val verdict = verdicts.firstOrNull { it is Verdict.Fail } ?: verdicts.firstOrNull { it is Verdict.Recheck } ?: Verdict.Pass
        return if (finalLook && verdict is Verdict.Recheck) Verdict.Fail(verdict.rule) else verdict
    }

    /** The selected pair of each transport (null for a transport with none), or every nominated, succeeded pair when there is no transport entry. */
    private fun selectedPairs(stats: List<StatEntry>, byId: Map<String, StatEntry>): List<StatEntry?> {
        val pairs = stats.filter { it.type == "candidate-pair" }
        val transports = stats.filter { it.type == "transport" }
        if (transports.isEmpty()) return pairs.filter(::isNominatedSucceeded)
        return transports.map { transport ->
            (transport.members["selectedCandidatePairId"] as? String)?.let(byId::get)?.takeIf { it.type == "candidate-pair" }
                ?: pairs.firstOrNull { it.members["transportId"] == transport.id && isNominatedSucceeded(it) }
        }
    }

    private fun isNominatedSucceeded(pair: StatEntry): Boolean = pair.members["nominated"] == true && pair.members["state"] == "succeeded"

    private fun checkPair(pair: StatEntry, byId: Map<String, StatEntry>, ours: Set<String>, peers: Set<String>): Verdict {
        val local = (pair.members["localCandidateId"] as? String)?.let(byId::get)
        val remote = (pair.members["remoteCandidateId"] as? String)?.let(byId::get)
        return when {
            local == null || local.members["candidateType"] != "relay" -> Verdict.Fail(Rule.LOCAL_NOT_RELAY)
            (local.members["relayProtocol"] as? String).isNullOrEmpty() -> Verdict.Fail(Rule.LOCAL_NO_RELAY_PROTOCOL)
            address(local) !in ours -> Verdict.Fail(Rule.LOCAL_NOT_OUR_ALLOCATION)
            remote == null -> Verdict.Fail(Rule.REMOTE_NOT_RELAY)
            remote.members["candidateType"] == "relay" -> Verdict.Pass
            remote.members["candidateType"] != "prflx" -> Verdict.Fail(Rule.REMOTE_NOT_RELAY)
            address(remote) in peers -> Verdict.Pass
            else -> Verdict.Recheck(Rule.REMOTE_PRFLX_UNMATCHED)
        }
    }

    /** `address`, or the older `ip` member. */
    private fun address(candidate: StatEntry): String? = (candidate.members["address"] ?: candidate.members["ip"]) as? String
}
