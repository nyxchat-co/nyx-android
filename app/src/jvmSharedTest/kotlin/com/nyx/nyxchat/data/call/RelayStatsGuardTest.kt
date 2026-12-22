package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.RelayStatsGuard.Rule
import com.nyx.nyxchat.data.call.RelayStatsGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The relay-only `getStats` guard of `docs/protocols/calls.md`, "Media", on a neutral snapshot: the selected pair's
 * local candidate is one of our own TURN allocations, and its remote candidate is relay, or a
 * prflx at one of the peer's signalled relay addresses.
 */
class RelayStatsGuardTest {

    private val ours = setOf("104.30.0.5")
    private val peers = setOf("104.31.0.9")

    @Test
    fun `should pass a local relay with its protocol at our allocation and a remote relay`() {
        assertEquals(Verdict.Pass, check(snapshot()))
        assertEquals("ip instead of address", Verdict.Pass, check(snapshot(local = relayLocal().minus("address").plus("ip" to "104.30.0.5"))))
        assertEquals("a remote relay at any address", Verdict.Pass, check(snapshot(remote = candidate("relay", "198.51.100.1"))))
    }

    @Test
    fun `should fail a local candidate that is not relay`() {
        listOf("host", "srflx", "prflx").forEach { type ->
            assertEquals(type, Verdict.Fail(Rule.LOCAL_NOT_RELAY), check(snapshot(local = candidate(type, "104.30.0.5"))))
        }
    }

    @Test
    fun `should fail a local relay without a relay protocol or outside our allocations`() {
        assertEquals(Verdict.Fail(Rule.LOCAL_NO_RELAY_PROTOCOL), check(snapshot(local = relayLocal().minus("relayProtocol"))))
        assertEquals(Verdict.Fail(Rule.LOCAL_NO_RELAY_PROTOCOL), check(snapshot(local = relayLocal().plus("relayProtocol" to ""))))
        assertEquals(Verdict.Fail(Rule.LOCAL_NOT_OUR_ALLOCATION), check(snapshot(local = relayLocal().plus("address" to "104.30.0.99"))))
    }

    @Test
    fun `should pass a remote prflx at a signalled relay address and fail a remote host or srflx`() {
        assertEquals(Verdict.Pass, check(snapshot(remote = candidate("prflx", "104.31.0.9"))))
        assertEquals(Verdict.Fail(Rule.REMOTE_NOT_RELAY), check(snapshot(remote = candidate("host", "104.31.0.9"))))
        assertEquals(Verdict.Fail(Rule.REMOTE_NOT_RELAY), check(snapshot(remote = candidate("srflx", "104.31.0.9"))))
    }

    @Test
    fun `should ask for a re-check of an unmatched remote prflx and fail it on the final look`() {
        val unmatched = snapshot(remote = candidate("prflx", "203.0.113.50"))

        assertEquals(Verdict.Recheck(Rule.REMOTE_PRFLX_UNMATCHED), check(unmatched))
        assertEquals(Verdict.Fail(Rule.REMOTE_PRFLX_UNMATCHED), check(unmatched, finalLook = true))
    }

    @Test
    fun `should ask for a re-check when no pair is selected, and fail it on the final look`() {
        val none = listOf(StatEntry("transport", "T1", mapOf("dtlsState" to "connecting")))

        assertEquals(Verdict.Recheck(Rule.NO_SELECTED_PAIR), check(none))
        assertEquals(Verdict.Fail(Rule.NO_SELECTED_PAIR), check(none, finalLook = true))
        assertEquals(Verdict.Recheck(Rule.NO_SELECTED_PAIR), check(emptyList()))
    }

    @Test
    fun `should fall back to the nominated succeeded pair when no transport names one`() {
        val withoutTransport = snapshot().filterNot { it.type == "transport" }
        val failing = snapshot(local = candidate("host", "192.168.1.20")).filterNot { it.type == "transport" }

        assertEquals(Verdict.Pass, check(withoutTransport))
        assertEquals(Verdict.Fail(Rule.LOCAL_NOT_RELAY), check(failing))
    }

    @Test
    fun `should hold every transport to the rule`() {
        val second = snapshot(local = candidate("host", "192.168.1.20")).map { entry ->
            StatEntry(entry.type, entry.id + "-2", entry.members.mapValues { (key, value) -> if (key.endsWith("Id")) "$value-2" else value })
        }

        assertEquals(Verdict.Fail(Rule.LOCAL_NOT_RELAY), check(snapshot() + second))
    }

    private fun check(stats: List<StatEntry>, finalLook: Boolean = false): Verdict = RelayStatsGuard.check(stats, ours, peers, finalLook)

    private fun relayLocal(): Map<String, Any?> = candidate("relay", "104.30.0.5") + ("relayProtocol" to "udp")

    private fun candidate(type: String, address: String): Map<String, Any?> = mapOf("candidateType" to type, "address" to address, "port" to 61235, "protocol" to "udp", "transportId" to "T1")

    private fun snapshot(local: Map<String, Any?> = relayLocal(), remote: Map<String, Any?> = candidate("relay", "104.31.0.9")): List<StatEntry> = listOf(
        StatEntry("transport", "T1", mapOf("selectedCandidatePairId" to "CP1", "dtlsState" to "connected")),
        StatEntry(
            "candidate-pair",
            "CP1",
            mapOf("transportId" to "T1", "localCandidateId" to "L1", "remoteCandidateId" to "R1", "state" to "succeeded", "nominated" to true),
        ),
        StatEntry("candidate-pair", "CP0", mapOf("transportId" to "T1", "localCandidateId" to "L1", "remoteCandidateId" to "R1", "state" to "failed", "nominated" to false)),
        StatEntry("local-candidate", "L1", local),
        StatEntry("remote-candidate", "R1", remote),
    )
}
