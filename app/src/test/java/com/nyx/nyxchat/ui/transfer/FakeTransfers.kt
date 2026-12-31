package com.nyx.nyxchat.ui.transfer

import com.nyx.nyxchat.domain.transfer.SocketHold
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferLink
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** A [SocketHold] that records what happened to the socket, in order. */
class FakeSocketHold : SocketHold {
    val events = mutableListOf<String>()
    var isDown = false

    override suspend fun holdDown() {
        isDown = true
        events += "down"
    }

    override fun release(reconnect: Boolean) {
        isDown = false
        events += if (reconnect) "reconnect" else "release"
    }
}

/** An old-phone session the test drives by hand. */
class FakeSender(private val sas: String = "123456") : TransferSender {
    val mutableState = MutableStateFlow<TransferState>(TransferState.Idle)
    override val state: StateFlow<TransferState> = mutableState

    var openError: TransferException? = null
    var openCalls = 0
    val channel = CompletableDeferred<TransferLink<OutputStream>>()
    val imported = CompletableDeferred<Boolean>()
    val typed = mutableListOf<String>()
    var cancelled = false
    var rejected = false
    val key = ByteArray(32) { 7 }

    override suspend fun open(): String {
        openCalls++
        openError?.let { throw it }
        mutableState.value = TransferState.Listening("qr-text")
        return "qr-text"
    }

    /** The new phone paired. */
    fun pair() {
        mutableState.value = TransferState.Paired(sas)
    }

    /** The user typed the right digits: the channel opens. */
    fun openChannel() {
        mutableState.value = TransferState.Confirmed
        mutableState.value = TransferState.Streaming(0)
        channel.complete(TransferLink(key, ByteArrayOutputStream()))
    }

    fun failWith(reason: TransferFailure) {
        mutableState.value = TransferState.Failed(reason)
        channel.completeExceptionally(TransferException(reason))
    }

    override fun confirmSas(typedDigits: String): Boolean {
        typed += typedDigits
        if (typedDigits == sas) {
            openChannel()
            return true
        }
        return false
    }

    override fun rejectSas() {
        rejected = true
    }

    override suspend fun awaitChannel(): TransferLink<OutputStream> = channel.await()

    override suspend fun awaitImported(timeoutMillis: Long): Boolean = imported.await()

    override fun cancel() {
        cancelled = true
    }
}

/** A new-phone session the test drives by hand. */
class FakeReceiver : TransferReceiver {
    val mutableState = MutableStateFlow<TransferState>(TransferState.Idle)
    override val state: StateFlow<TransferState> = mutableState

    var scanned: String? = null

    /** Whether a code reads as one that may still be dialled; the real one takes a code for ten minutes longer than the main device listens. */
    var reads: (String) -> Boolean = { true }
    var connectError: TransferException? = null
    var importedError: TransferException? = null
    val channel = CompletableDeferred<TransferLink<InputStream>>()
    var acknowledged = false
    var cancelled = false
    val key = ByteArray(32) { 9 }

    /** What the receiver's session did, in order, for ordering tests. */
    val events = mutableListOf<String>()

    override suspend fun connect(qr: String) {
        scanned = qr
        if (!reads(qr)) throw TransferException(TransferFailure.InvalidQr)
        connectError?.let { throw it }
        mutableState.value = TransferState.Paired("654321")
    }

    fun confirm() {
        mutableState.value = TransferState.Confirmed
        mutableState.value = TransferState.Streaming(0)
        channel.complete(TransferLink(key, ByteArrayInputStream(ByteArray(8))))
    }

    override suspend fun awaitChannel(): TransferLink<InputStream> = channel.await()

    override suspend fun sendImported() {
        events += "acknowledged"
        importedError?.let { throw it }
        acknowledged = true
    }

    override fun cancel() {
        cancelled = true
    }
}

class FakeSessions(val sender: FakeSender = FakeSender(), val receiver: FakeReceiver = FakeReceiver()) : TransferSessions {
    override fun newSender(skipSas: Boolean): TransferSender = sender

    override fun newReceiver(skipSas: Boolean): TransferReceiver = receiver

    var localNetwork = true

    override fun hasLocalNetwork() = localNetwork
}
