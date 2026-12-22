package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class CallQualityEstimatorTest {

    private fun reading(rtt: Double, lost: Long, received: Long) = listOf(
        StatEntry("candidate-pair", "p", mapOf("nominated" to true, "state" to "succeeded", "currentRoundTripTime" to rtt)),
        StatEntry("inbound-rtp", "i", mapOf("packetsLost" to lost, "packetsReceived" to received)),
    )

    @Test
    fun `should rate a reading by the round trip time and the loss since the last one`() {
        val table = listOf(
            Triple(0.05, 0L to 1000L, CallQuality.GOOD),
            Triple(0.4, 0L to 1000L, CallQuality.FAIR),
            Triple(0.9, 0L to 1000L, CallQuality.POOR),
            Triple(0.05, 150L to 850L, CallQuality.POOR),
            Triple(0.05, 40L to 960L, CallQuality.FAIR),
            Triple(0.05, 5L to 995L, CallQuality.GOOD),
        )
        table.forEach { (rtt, counters, expected) ->
            assertEquals("rtt=$rtt counters=$counters", expected, CallQualityEstimator().update(reading(rtt, counters.first, counters.second)))
        }
    }

    @Test
    fun `should count loss between two readings, not since the start`() {
        val estimator = CallQualityEstimator()

        estimator.update(reading(0.05, lost = 500, received = 500))

        assertEquals(CallQuality.GOOD, estimator.update(reading(0.05, lost = 500, received = 1500)))
    }
}
