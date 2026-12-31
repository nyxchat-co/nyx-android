package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * The new phone's side of a device-to-device transfer. One instance is one session.
 *
 * [connect] parses the scanned QR text (refusing anything [policy] does not allow), dials each
 * address with a [connectTimeoutMillis] (3 s) timeout, sends `pk_new` and `HMAC(psk, transcript)`,
 * derives K and moves to `Paired(sas)`: show the six digits for the old phone's user to type. A
 * background job then waits for the old phone's confirmation tag (sent once that entry matched) and
 * checks it against K; a mismatch, which is what a man in the middle causes, ends in
 * `Failed(AuthFailed)`. [awaitChannel] returns the archive key (never K) and the `InputStream`
 * carrying the archive (`Streaming`); end of stream ends the session in `Done`, with the socket
 * still open. After the import is committed call [sendImported]; otherwise [cancel] closes the
 * socket. The first byte of the archive may take up to [firstByteMillis] (the old phone is still
 * exporting); after it, a read that waits longer than [idleMillis] fails the transfer.
 *
 * [onFinished] runs once when the session is over (failed, cancelled, or after [sendImported]): the
 * place to stop `TransferService`.
 */
class TransferClient(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val policy: AddressPolicy = AddressPolicy.PrivateLan,
    private val clock: () -> Long = System::currentTimeMillis,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val confirmMillis: Long = TransferServer.CONFIRM_MILLIS,
    private val idleMillis: Int = IDLE_MILLIS,
    private val firstByteMillis: Int = FIRST_BYTE_MILLIS,
    private val onFinished: () -> Unit = {},
    /** Link mode, the other end of [TransferServer]'s `skipSas`: no digits are shown, as none are compared. */
    private val skipSas: Boolean = false,
    /**
     * The networks this device is on, for a dial nobody started: an address outside all of them belongs to a stranger there, or would take the
     * dial through a tunnel. Null for the transfer a person scans the code of.
     */
    private val networks: (() -> List<LocalNetwork>)? = null,
    /** Test seam: where the sockets come from, so a test can have a dial refused by the system. */
    private val sockets: () -> Socket = ::Socket,
) {
    private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
    val state: StateFlow<TransferState> = _state

    private val used = AtomicBoolean(false)
    private val channel = CompletableDeferred<TransferChannel<InputStream>>()

    @Volatile private var socket: Socket? = null

    private val finished = AtomicBoolean(false)

    @Volatile private var ackKey: ByteArray? = null

    @Volatile private var handedOver = false
    private var job: Job? = null

    /** Connects and pairs. Returns at `Paired`; throws [TransferException] (also the `Failed` state) otherwise. */
    suspend fun connect(qr: String) = withContext(io) {
        check(used.compareAndSet(false, true)) { "A transfer session is single use" }
        advance(TransferState.Connecting)
        var payload: TransferQrPayload? = null
        var transcript: ByteArray? = null
        var keys: PairingCrypto.KeyPair? = null
        var key: ByteArray? = null
        try {
            payload = TransferQrPayload.parse(qr, clock(), policy) ?: throw TransferException(TransferFailure.InvalidQr)
            val s = dial(payload)
            socket = s
            // A cancel() while the dial was under way closed what it knew of: the proof of a session
            // that is over is never sent.
            if (_state.value.isTerminal) {
                runCatching { s.close() }
                throw TransferException(TransferFailure.Cancelled)
            }
            s.tcpNoDelay = true
            keys = PairingCrypto.generateKeyPair()
            transcript = PairingCrypto.transcript(qr.toByteArray(Charsets.UTF_8), keys.publicKey)
            val proof = PairingCrypto.proof(payload.psk, transcript)
            val out = s.getOutputStream()
            TransferFraming.write(out, keys.publicKey)
            TransferFraming.write(out, proof)
            key = try {
                PairingCrypto.deriveSessionKey(keys.privateKey, payload.pk, payload.sid, transcript)
            } catch (_: java.security.GeneralSecurityException) {
                throw TransferException(TransferFailure.AuthFailed)
            }
            val sas = PairingCrypto.sas(key)
            val expectedTag = PairingCrypto.confirmTag(key)
            val archiveKey = PairingCrypto.archiveKey(key)
            ackKey = PairingCrypto.ackKey(key)
            key.fill(0)
            advance(TransferState.Paired(if (skipSas) "" else sas))
            job = scope.launch(io) { awaitConfirmation(s, expectedTag, archiveKey) }
        } catch (e: TransferException) {
            failAndClose(e.failure)
            throw e
        } catch (e: CancellationException) {
            failAndClose(TransferFailure.Cancelled)
            throw e
        } catch (e: GeneralSecurityException) {
            failAndClose(TransferFailure.AuthFailed)
            throw TransferException(TransferFailure.AuthFailed, e)
        } catch (e: IOException) {
            // The dial succeeded and nothing was read yet: a write that fails means the listener closed on us
            failAndClose(TransferFailure.PeerClosed)
            throw TransferException(TransferFailure.PeerClosed, e)
        } finally {
            key?.fill(0)
            keys?.zero()
            payload?.zero()
            transcript?.fill(0)
        }
    }

    /** Waits for the old phone's confirmation and returns the channel; the caller zeroes the key and closes the stream. */
    suspend fun awaitChannel(): TransferChannel<InputStream> = channel.await()

    /** Closes the socket and ends the session in `Failed(Cancelled)`. */
    fun cancel() {
        failAndClose(TransferFailure.Cancelled)
        job?.cancel()
    }

    private fun dial(payload: TransferQrPayload): Socket {
        val near = networks?.invoke()
        var dialled = 0
        var blocked = 0
        var refused = 0
        for (endpoint in payload.addrs) {
            if (near != null && near.none { it.holds(endpoint.address) }) continue
            val s = sockets()
            socket = s
            dialled++
            // A cancel() before the socket was kept had no socket to close
            if (_state.value.isTerminal) {
                runCatching { s.close() }
                throw TransferException(TransferFailure.Cancelled)
            }
            try {
                s.connect(InetSocketAddress(endpoint.address, endpoint.port), connectTimeoutMillis)
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                if (_state.value.isTerminal) throw TransferException(TransferFailure.Cancelled)
                if (e is NoRouteToHostException) blocked++
                if (e.isRefusal()) refused++
            }
        }
        val failure = when (dialled) {
            0 -> TransferFailure.Unreachable
            blocked -> TransferFailure.Blocked
            refused -> TransferFailure.Refused
            else -> TransferFailure.Unreachable
        }
        throw TransferException(failure)
    }

    /** A [ConnectException] on a desktop is a refused connection; Android throws it for a network that cannot be reached too, and names the error. */
    private fun IOException.isRefusal(): Boolean = this is ConnectException && (ERRNO.find(message.orEmpty())?.value ?: REFUSED) == REFUSED

    private fun awaitConfirmation(s: Socket, expectedTag: ByteArray, archiveKey: ByteArray) {
        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(confirmMillis)
            val tag = TransferFraming.read(s, TransferFraming.MAX_HANDSHAKE_FRAME, deadline, TransferFailure.Expired)
            if (!PairingCrypto.constantTimeEquals(expectedTag, tag)) throw TransferException(TransferFailure.AuthFailed)
            advance(TransferState.Confirmed)
            s.soTimeout = firstByteMillis
            val input = TrackedInputStream(
                s.getInputStream(),
                onBytes = { n -> advanceStreaming(n) },
                onFirstBytes = { runCatching { s.soTimeout = idleMillis } },
                onEnd = { setDone() },
                onError = { e -> failAndClose(if (e is java.net.SocketTimeoutException) TransferFailure.TimedOut else TransferFailure.PeerClosed) },
            )
            advance(TransferState.Streaming(0))
            handedOver = true
            val copy = archiveKey.copyOf()
            if (!channel.complete(TransferChannel(copy, input))) copy.fill(0)
        } catch (e: TransferException) {
            failAndClose(e.failure)
        } catch (_: IOException) {
            failAndClose(TransferFailure.Io)
        } finally {
            expectedTag.fill(0)
            archiveKey.fill(0)
        }
    }

    /**
     * Tells the old phone the import is committed: sends `HMAC(ackKey, "nyx-transfer-v1 imported")`
     * and closes the socket. Call it only after the import succeeded; the old phone retires on it.
     * Throws [TransferException] when the session failed or the tag could not be sent.
     */
    suspend fun sendImported() = withContext(io) {
        val key = ackKey
        val s = socket
        if (!handedOver || key == null || s == null || _state.value is TransferState.Failed) throw TransferException(TransferFailure.Protocol)
        var tag: ByteArray? = null
        try {
            tag = PairingCrypto.ackTag(key)
            TransferFraming.write(s.getOutputStream(), tag)
        } catch (e: IOException) {
            throw TransferException(TransferFailure.Io, e)
        } catch (e: GeneralSecurityException) {
            throw TransferException(TransferFailure.AuthFailed, e)
        } finally {
            tag?.fill(0)
            key.fill(0)
            ackKey = null
            runCatching { s.close() }
            finish()
        }
    }

    private fun failAndClose(reason: TransferFailure) {
        synchronized(this) {
            if (!_state.value.isTerminal) _state.value = TransferState.Failed(reason)
        }
        channel.completeExceptionally(TransferException(reason))
        socket?.let { runCatching { it.close() } }
        ackKey?.fill(0)
        ackKey = null
        finish()
    }

    private fun finish() {
        if (finished.compareAndSet(false, true)) onFinished()
    }

    private fun advance(next: TransferState) {
        synchronized(this) { if (!_state.value.isTerminal) _state.value = next }
    }

    private fun advanceStreaming(bytes: Long) {
        synchronized(this) { if (_state.value is TransferState.Streaming) _state.value = TransferState.Streaming(bytes) }
    }

    private fun setDone() {
        synchronized(this) { if (_state.value is TransferState.Streaming) _state.value = TransferState.Done }
    }

    companion object {
        const val CONNECT_TIMEOUT_MILLIS = 3_000

        /** After the first byte, a read on the archive stream that waits longer than this fails the transfer. */
        const val IDLE_MILLIS = 30_000

        /** The wait for the first archive byte, while the old phone is still exporting. */
        const val FIRST_BYTE_MILLIS = 120_000

        private const val REFUSED = "ECONNREFUSED"
        private val ERRNO = Regex("\\bE[A-Z]{3,}\\b")
    }
}
