package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.domain.transfer.TransferForeground

/** A [TransferForeground] that remembers its calls in order. */
class RecordingForeground : TransferForeground {
    val calls = mutableListOf<String>()

    override fun start(sending: Boolean): Boolean = calls.add("start sending=$sending")

    override fun stop() {
        calls.add("stop")
    }
}
