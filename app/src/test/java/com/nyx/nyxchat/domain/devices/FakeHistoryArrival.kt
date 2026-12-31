package com.nyx.nyxchat.domain.devices

internal class FakeHistoryArrival(override var owed: Boolean = true) : HistoryArrival {
    override var ask: HistoryAsk? = null

    override fun markArrived() {
        owed = false
    }
}
