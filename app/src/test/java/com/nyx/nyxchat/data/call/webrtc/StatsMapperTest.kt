package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.StatEntry
import livekit.org.webrtc.RTCStats
import livekit.org.webrtc.RTCStatsReport
import org.junit.Assert.assertEquals
import org.junit.Test

/** A `getStats` report in the neutral form the relay-only guard reads. */
class StatsMapperTest {

    @Test
    fun `should keep each entry's type, id and members`() {
        val local = RTCStats(1L, "local-candidate", "L1", mapOf("candidateType" to "relay", "address" to "104.30.0.5", "relayProtocol" to "udp", "port" to 61235))
        val pair = RTCStats(1L, "candidate-pair", "CP1", mapOf("localCandidateId" to "L1", "nominated" to true))
        val report = RTCStatsReport(1L, mapOf("L1" to local, "CP1" to pair))

        val entries = StatsMapper.map(report).sortedBy { it.id }

        assertEquals(
            listOf(
                StatEntry("candidate-pair", "CP1", mapOf("localCandidateId" to "L1", "nominated" to true)),
                StatEntry("local-candidate", "L1", mapOf("candidateType" to "relay", "address" to "104.30.0.5", "relayProtocol" to "udp", "port" to 61235)),
            ),
            entries,
        )
    }
}
