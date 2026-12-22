package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.TransferLink
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream
import java.io.OutputStream

/** The old device's side of a transfer, as [TransferSessions] hands it out. */
class ServerSender(private val server: TransferServer) : TransferSender {
    override val state: StateFlow<TransferState> get() = server.state

    override suspend fun open(): String = server.open()

    override fun confirmSas(typedDigits: String): Boolean = server.confirmSas(typedDigits)

    override fun rejectSas() = server.rejectSas()

    override suspend fun awaitChannel(): TransferLink<OutputStream> = server.awaitChannel().let { TransferLink(it.sessionKey, it.stream) }

    override suspend fun awaitImported(timeoutMillis: Long): Boolean = server.awaitImported(timeoutMillis)

    override fun cancel() = server.cancel()
}

/** The new device's side of a transfer, as [TransferSessions] hands it out. */
class ClientReceiver(private val client: TransferClient) : TransferReceiver {
    override val state: StateFlow<TransferState> get() = client.state

    override suspend fun connect(qr: String) = client.connect(qr)

    override suspend fun awaitChannel(): TransferLink<InputStream> = client.awaitChannel().let { TransferLink(it.sessionKey, it.stream) }

    override suspend fun sendImported() = client.sendImported()

    override fun cancel() = client.cancel()
}
