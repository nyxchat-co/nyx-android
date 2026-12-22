package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallQuality

/**
 * Turns successive `getStats` readings into the indicator of the call screen (`docs/protocols/calls.md`, "On the device").
 * It reads the selected pair's round-trip time and the loss since the last reading, and it keeps
 * nothing but those two counters; the result stays on the device.
 */
class CallQualityEstimator {
    private var lastLost = 0L
    private var lastReceived = 0L

    fun update(stats: List<StatEntry>): CallQuality {
        val rtt = stats.firstOrNull { it.type == "candidate-pair" && it.members["nominated"] == true && it.members["state"] == "succeeded" }
            ?.members?.get("currentRoundTripTime").asDouble()
        var lost = 0L
        var received = 0L
        for (entry in stats) {
            if (entry.type != "inbound-rtp") continue
            lost += entry.members["packetsLost"].asDouble().toLong()
            received += entry.members["packetsReceived"].asDouble().toLong()
        }
        val lostNow = (lost - lastLost).coerceAtLeast(0)
        val receivedNow = (received - lastReceived).coerceAtLeast(0)
        lastLost = lost
        lastReceived = received
        val total = lostNow + receivedNow
        val loss = if (total > 0) lostNow.toDouble() / total else 0.0
        return when {
            rtt > POOR_RTT_S || loss > POOR_LOSS -> CallQuality.POOR
            rtt > FAIR_RTT_S || loss > FAIR_LOSS -> CallQuality.FAIR
            else -> CallQuality.GOOD
        }
    }

    private fun Any?.asDouble(): Double = (this as? Number)?.toDouble() ?: 0.0

    private companion object {
        const val POOR_RTT_S = 0.6
        const val FAIR_RTT_S = 0.3
        const val POOR_LOSS = 0.10
        const val FAIR_LOSS = 0.03
    }
}
