package com.nyx.nyxchat.domain.devices

internal class FakeHistoryArrival(override var arrived: Boolean = false) : HistoryArrival {
    override var ask: HistoryAsk? = null

    override fun markArrived() {
        arrived = true
    }

    override fun owe() {
        arrived = false
        ask = null
    }
}
