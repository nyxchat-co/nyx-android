package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.transfer.TransferEndpoint
import com.nyx.nyxchat.data.transfer.TransferQrPayload
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.runBlocking
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class DesktopTransferSessionsTest {
    private val sessions = DesktopTransferSessions()

    @Test
    fun `a linked computer takes a transfer and sends none`() {
        assertFailsWith<UnsupportedOperationException> { sessions.newSender(skipSas = true) }
        assertIs<TransferState.Idle>(sessions.newReceiver(skipSas = true).state.value)
    }

    @Test
    fun `a code that names an address outside the private network is refused before any connection`() = runBlocking<Unit> {
        val receiver = sessions.newReceiver(skipSas = true)
        val outside = TransferEndpoint(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address, 4000)
        val code = TransferQrPayload(listOf(outside), ByteArray(32), ByteArray(16), ByteArray(16), System.currentTimeMillis() + 120_000)

        assertFailsWith<TransferException> { receiver.connect(code.encode()) }
        assertIs<TransferState.Failed>(receiver.state.value)
    }
}
