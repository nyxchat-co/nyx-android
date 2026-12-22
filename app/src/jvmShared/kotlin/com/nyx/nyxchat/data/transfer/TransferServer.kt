package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * The old phone's side of a device-to-device transfer. One instance is one session and cannot be
 * reused.
 *
 * Flow: [open] returns the QR text and starts listening (`Listening`). Connections are handled
 * until the first one presents a valid proof (`HMAC(psk, transcript)`, see [PairingCrypto]); then
 * every listener closes and the others are dropped. A connection that is silent, sends junk or a
 * wrong proof is closed and listening goes on, so a stranger on the LAN cannot burn the code. The
 * bounds: [HANDSHAKE_MILLIS] per connection, [MAX_CONCURRENT] at once (a newcomer closes the
 * oldest connection that has sent nothing, and is closed itself when every one has sent
 * something, so silent connections cannot crowd the real phone out), and [MAX_ATTEMPTS] wrong or
 * malformed proofs per source address (further connections from it are closed at once). This side sends nothing before the proof verified. Then the SAS
 * exists (`Paired`) and the session waits for the user to type the six digits the new phone shows
 * into [confirmSas]; three wrong entries, or [rejectSas], end it in `Failed(SasRejected)`. On a
 * right entry it sends the confirmation tag (`Confirmed`) and [awaitChannel] returns the archive key
 * and the `OutputStream` for the archive (`Streaming`). Closing the stream half-closes the socket
 * (`Done`); [awaitImported] then waits for the new phone's completion acknowledgement.
 * Any mismatch, timeout or [cancel] closes the socket and ends in `Failed`.
 *
 * **Binding.** One `ServerSocket(0)` per address from [addressSource] that [policy] allows. The
 * source decides which interfaces count: on a device use `PhoneAddresses.source(context)`, which
 * skips loopback and any network on a cellular or VPN transport, so no listener is reachable from
 * the internet through the carrier or a tunnel. A wildcard bind would not allow that.
 *
 * **Time.** The code lives [ttlMillis] (120 s) from [open]: listening and the handshake must end by
 * then. The SAS wait has its own [confirmMillis]. The archive stream has no write timeout (Java
 * sockets have none); [cancel] or the peer closing ends it.
 *
 * [onFinished] runs once when the session is over (failed, cancelled, or after [awaitImported]):
 * the place to stop `TransferService`.
 */
class TransferServer(
    private val scope: CoroutineScope,
    private val addressSource: () -> List<Inet4Address>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val policy: AddressPolicy = AddressPolicy.PrivateLan,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = TransferQrPayload.TTL_MILLIS,
    private val confirmMillis: Long = CONFIRM_MILLIS,
    private val handshakeMillis: Long = HANDSHAKE_MILLIS,
    private val onFinished: () -> Unit = {},
    /**
     * Link mode: the QR text reached the new device over an authenticated link pair, not through a camera, so the proof the
     * QR carries is the pairing and the six digits are not compared. Never set for a transfer to a new phone, where the
     * camera read and the digits are what stop a stranger on the LAN.
     */
    private val skipSas: Boolean = false,
    /** Test seam: endpoints put first in the QR without a listener behind them (a dead address). Empty in production. */
    private val advertiseFirst: List<TransferEndpoint> = emptyList(),
    /** Test seam: where the session's key pair comes from, so a test can see it wiped. */
    private val keyPairSource: () -> PairingCrypto.KeyPair = PairingCrypto::generateKeyPair,
) {
    private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
    val state: StateFlow<TransferState> = _state

    private enum class Decision { Confirmed, Rejected, PeerGone }

    private class Pending(val socket: Socket, val pkNew: ByteArray)

    private val opened = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val decision = CompletableDeferred<Decision>()
    private val channel = CompletableDeferred<TransferChannel<OutputStream>>()
    private val listeners = mutableListOf<ServerSocket>()
    private val attempts = mutableSetOf<Socket>()

    /** The connections in [attempts] that have not sent a byte yet: the only ones a newcomer may close. */
    private val silent = ConcurrentHashMap.newKeySet<Socket>()
    private val budget = AttemptBudget(MAX_ATTEMPTS)
    private var wrongEntries = 0

    @Volatile private var socket: Socket? = null

    @Volatile private var ackKey: ByteArray? = null

    @Volatile private var handedOver = false

    @Volatile private var job: Job? = null

    /** Starts listening and returns the QR text. Throws [TransferException] (`NoNetwork`) when there is nothing to listen on. */
    suspend fun open(): String = withContext(io) {
        check(opened.compareAndSet(false, true)) { "A transfer session is single use" }
        val keys = keyPairSource()
        val sid = PairingCrypto.randomBytes(16)
        val psk = PairingCrypto.randomBytes(16)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMillis)
        val qr: String
        try {
            val endpoints = bindAll()
            // A cancel() that came while the address check and the binds were under way found no
            // listener to close: the ones bound since are closed below, not left up until the code expires.
            if (_state.value.isTerminal) throw TransferException(terminalFailure())
            if (endpoints.isEmpty()) throw TransferException(TransferFailure.NoNetwork)
            val payload = TransferQrPayload((advertiseFirst + endpoints).take(TransferQrPayload.MAX_ADDRS), keys.publicKey, sid, psk, clock() + ttlMillis)
            qr = payload.encode()
        } catch (e: TransferException) {
            closeListeners()
            wipe(keys, psk)
            fail(e.failure)
            throw e
        }
        advance(TransferState.Listening(qr))
        // ATOMIC: a session cancelled before the job gets a thread still runs [run], whose finally wipes the keys
        job = scope.launch(io, start = CoroutineStart.ATOMIC) { run(qr, keys, sid, psk, deadline) }
        job?.invokeOnCompletion {
            if (!handedOver) {
                closeSocket()
                closeListeners()
            }
        }
        // A cancel() between the check above and the launch found no job to cancel
        if (_state.value.isTerminal) {
            job?.cancel()
            closeListeners()
            throw TransferException(terminalFailure())
        }
        qr
    }

    /** Why the session ended, for an [open] that finds it over: the failure it ended with, else [TransferFailure.Cancelled]. */
    private fun terminalFailure(): TransferFailure = (_state.value as? TransferState.Failed)?.reason ?: TransferFailure.Cancelled

    /** How many listeners are open now, for a test to wait on. */
    internal fun openListenerCount(): Int = synchronized(listeners) { listeners.count { !it.isClosed } }

    /**
     * The user typed [typedDigits], the six digits the new phone shows. True when they match (the
     * session goes on). False when they do not, or when the state is not `Paired` (an early call is
     * ignored); the third wrong entry ends the session in `Failed(SasRejected)`.
     */
    fun confirmSas(typedDigits: String): Boolean = synchronized(this) {
        val paired = _state.value as? TransferState.Paired ?: return false
        if (decision.isCompleted) return false
        if (PairingCrypto.constantTimeEquals(typedDigits.toByteArray(Charsets.UTF_8), paired.sas.toByteArray(Charsets.UTF_8))) {
            decision.complete(Decision.Confirmed)
            return true
        }
        wrongEntries++
        if (wrongEntries >= MAX_SAS_TRIES) decision.complete(Decision.Rejected)
        false
    }

    /** The user says the six digits differ: `Failed(SasRejected)`. Ignored unless `Paired`. */
    fun rejectSas() {
        synchronized(this) {
            if (_state.value is TransferState.Paired) decision.complete(Decision.Rejected)
        }
    }

    /**
     * Waits for the SAS and returns the channel to write the archive to. [TransferChannel.sessionKey]
     * is the archive key (never K); the caller zeroes it and closes the stream when the archive is
     * written. Throws [TransferException] when the session failed.
     */
    suspend fun awaitChannel(): TransferChannel<OutputStream> = channel.await()

    /**
     * After the archive was written and the stream closed: waits up to [timeoutMillis] for the new
     * phone's completion acknowledgement (sent by `TransferClient.sendImported` once the import is
     * committed) and returns true only for a valid one. Retire the old phone on true only. Ends the
     * session either way.
     */
    suspend fun awaitImported(timeoutMillis: Long): Boolean = withContext(io) {
        val s = socket
        val key = ackKey
        if (!handedOver || s == null || key == null) return@withContext false
        var tag: ByteArray? = null
        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            tag = TransferFraming.read(s, TransferFraming.MAX_HANDSHAKE_FRAME, deadline, TransferFailure.TimedOut) { silent -= s }
            val expected = PairingCrypto.ackTag(key)
            try {
                PairingCrypto.constantTimeEquals(expected, tag)
            } finally {
                expected.fill(0)
            }
        } catch (_: TransferException) {
            false
        } catch (_: GeneralSecurityException) {
            false
        } finally {
            tag?.fill(0)
            key.fill(0)
            ackKey = null
            closeSocket()
            finish()
        }
    }

    /** Closes the listeners and the socket and ends the session in `Failed(Cancelled)`. */
    fun cancel() {
        fail(TransferFailure.Cancelled)
        job?.cancel()
        closeListeners()
        closeSocket()
        finish()
    }

    private fun bindAll(): List<TransferEndpoint> {
        val out = mutableListOf<TransferEndpoint>()
        for (addr in addressSource().distinct().filter { policy.allows(it) }.take(TransferQrPayload.MAX_ADDRS)) {
            val ss = ServerSocket()
            try {
                ss.reuseAddress = false
                ss.bind(InetSocketAddress(addr, 0), MAX_CONCURRENT + 1)
            } catch (_: IOException) {
                runCatching { ss.close() }
                continue
            }
            synchronized(listeners) { listeners += ss }
            out += TransferEndpoint(addr, ss.localPort)
        }
        return out
    }

    private suspend fun run(qr: String, keys: PairingCrypto.KeyPair, sid: ByteArray, psk: ByteArray, deadline: Long) {
        val qrBytes = qr.toByteArray(Charsets.UTF_8)
        var transcript: ByteArray? = null
        var key: ByteArray? = null
        var archiveKey: ByteArray? = null
        try {
            val pending = acceptValid(qrBytes, psk, deadline)
            val s = pending.socket
            socket = s
            transcript = PairingCrypto.transcript(qrBytes, pending.pkNew)
            key = try {
                PairingCrypto.deriveSessionKey(keys.privateKey, pending.pkNew, sid, transcript)
            } catch (_: GeneralSecurityException) {
                throw TransferException(TransferFailure.AuthFailed)
            }
            val sas = PairingCrypto.sas(key)
            val tag = PairingCrypto.confirmTag(key)
            archiveKey = PairingCrypto.archiveKey(key)
            ackKey = PairingCrypto.ackKey(key)
            key.fill(0)
            advance(TransferState.Paired(if (skipSas) "" else sas))
            if (skipSas) decision.complete(Decision.Confirmed)
            when (awaitDecision(s)) {
                Decision.Confirmed -> Unit
                Decision.Rejected -> throw TransferException(TransferFailure.SasRejected)
                Decision.PeerGone -> throw TransferException(TransferFailure.PeerClosed)
            }
            advance(TransferState.Confirmed)
            try {
                TransferFraming.write(s.getOutputStream(), tag)
            } finally {
                tag.fill(0)
            }
            s.soTimeout = 0
            val out = TrackedOutputStream(
                s.getOutputStream(),
                closeAction = { runCatching { s.shutdownOutput() } },
                onBytes = { n -> advanceStreaming(n) },
                onClosed = { setDone() },
                onError = { fail(TransferFailure.Io) },
            )
            advance(TransferState.Streaming(0))
            handedOver = true
            val copy = archiveKey.copyOf()
            if (!channel.complete(TransferChannel(copy, out))) copy.fill(0)
        } catch (e: TransferException) {
            fail(e.failure)
        } catch (_: GeneralSecurityException) {
            fail(TransferFailure.AuthFailed)
        } catch (_: CancellationException) {
            fail(TransferFailure.Cancelled)
        } catch (_: IOException) {
            fail(TransferFailure.Io)
        } finally {
            closeListeners()
            if (!handedOver) {
                closeSocket()
                ackKey?.fill(0)
                ackKey = null
            }
            key?.fill(0)
            archiveKey?.fill(0)
            transcript?.fill(0)
            qrBytes.fill(0)
            wipe(keys, psk)
        }
    }

    /**
     * Accepts connections on every listener and returns the first whose proof is valid. Each
     * connection gets [handshakeMillis]; invalid ones are closed and listening goes on, within the
     * attempt bounds. Throws `Expired` when the code's window ends first.
     */
    private suspend fun acceptValid(qrBytes: ByteArray, psk: ByteArray, deadline: Long): Pending = coroutineScope {
        val winner = CompletableDeferred<Pending>()
        val acceptors = synchronized(listeners) { listeners.toList() }.map { l ->
            launch(io) {
                l.soTimeout = ACCEPT_POLL_MILLIS
                while (isActive && !winner.isCompleted && System.nanoTime() < deadline) {
                    try {
                        val s = l.accept()
                        val admitted = !budget.isSpent(s.inetAddress) &&
                            synchronized(attempts) {
                                val full = attempts.count { !it.isClosed } >= MAX_CONCURRENT
                                val stale = if (full) attempts.firstOrNull { it in silent && !it.isClosed } else null
                                if (full && stale == null) {
                                    false
                                } else {
                                    stale?.let { runCatching { it.close() } }
                                    silent += s
                                    attempts += s
                                    true
                                }
                            }
                        if (!admitted) {
                            runCatching { s.close() }
                            continue
                        }
                        launch(io) { handshake(s, qrBytes, psk, deadline, winner) }
                    } catch (_: SocketTimeoutException) {
                        // poll again
                    } catch (_: IOException) {
                        break
                    }
                }
            }
        }
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0)
        val won = try {
            withTimeoutOrNull(remainingMs) { winner.await() }
        } finally {
            closeListeners()
            acceptors.forEach { it.cancel() }
            // Everything but the winner goes, which also frees the handlers blocked on a read.
            val keep = if (winner.isCompleted && !winner.isCancelled) winner.getCompleted().socket else null
            synchronized(attempts) { attempts.filter { it !== keep }.forEach { runCatching { it.close() } } }
        }
        if (won == null) {
            if (winner.isCompleted) runCatching { winner.getCompleted().socket.close() }
            throw TransferException(TransferFailure.Expired)
        }
        won
    }

    private fun handshake(s: Socket, qrBytes: ByteArray, psk: ByteArray, sessionDeadline: Long, winner: CompletableDeferred<Pending>) {
        var won = false
        val source = s.inetAddress
        try {
            s.tcpNoDelay = true
            val deadline = minOf(sessionDeadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(handshakeMillis))
            val pkNew = TransferFraming.read(s, TransferFraming.MAX_HANDSHAKE_FRAME, deadline, TransferFailure.TimedOut) { silent -= s }
            val proof = TransferFraming.read(s, TransferFraming.MAX_HANDSHAKE_FRAME, deadline, TransferFailure.TimedOut) { silent -= s }
            if (pkNew.size != PairingCrypto.KEY_SIZE) {
                budget.charge(source)
                return
            }
            val transcript = PairingCrypto.transcript(qrBytes, pkNew)
            val valid = try {
                PairingCrypto.verifyProof(psk, transcript, proof)
            } finally {
                transcript.fill(0)
            }
            if (valid) won = winner.complete(Pending(s, pkNew)) else budget.charge(source)
        } catch (e: TransferException) {
            if (e.failure == TransferFailure.Protocol) budget.charge(source)
        } catch (_: IOException) {
            // closed below
        } finally {
            silent -= s
            if (!won) {
                synchronized(attempts) { attempts -= s }
                runCatching { s.close() }
            }
        }
    }

    /** Waits for the user's decision; meanwhile a closed socket (the new phone cancelled) ends the wait. */
    private suspend fun awaitDecision(s: Socket): Decision = coroutineScope {
        val watcher = launch(io) {
            s.soTimeout = ACCEPT_POLL_MILLIS
            val input = s.getInputStream()
            while (isActive && !decision.isCompleted) {
                try {
                    // The new phone sends nothing after its proof: data or EOF both end the session.
                    input.read()
                    decision.complete(Decision.PeerGone)
                } catch (_: SocketTimeoutException) {
                    // poll again
                } catch (_: IOException) {
                    decision.complete(Decision.PeerGone)
                }
            }
        }
        val d = withTimeoutOrNull(confirmMillis) { decision.await() } ?: throw TransferException(TransferFailure.Expired)
        watcher.cancel()
        watcher.join()
        d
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

    private fun fail(reason: TransferFailure) {
        val changed = synchronized(this) {
            if (_state.value.isTerminal) {
                false
            } else {
                _state.value = TransferState.Failed(reason)
                true
            }
        }
        if (!changed) return
        channel.completeExceptionally(TransferException(reason))
        decision.complete(Decision.PeerGone)
        finish()
    }

    private fun finish() {
        if (finished.compareAndSet(false, true)) onFinished()
    }

    private fun closeListeners() {
        synchronized(listeners) { listeners.forEach { runCatching { it.close() } } }
    }

    private fun closeSocket() {
        socket?.let { runCatching { it.close() } }
    }

    private fun wipe(keys: PairingCrypto.KeyPair, psk: ByteArray) {
        keys.zero()
        psk.fill(0)
    }

    companion object {
        /** How long the user has to type the SAS once both sides hold a key. */
        const val CONFIRM_MILLIS = 120_000L

        /** Each connection has this long to present a valid proof. */
        const val HANDSHAKE_MILLIS = 5_000L
        const val MAX_CONCURRENT = 4
        const val MAX_ATTEMPTS = 32
        const val MAX_SAS_TRIES = 3
        private const val ACCEPT_POLL_MILLIS = 250
    }
}

/**
 * The wrong or malformed proofs each source address may spend: past [perSource] its connections
 * are closed at once. The count is per address, so one host on the LAN cannot spend the budget the
 * real phone needs.
 */
internal class AttemptBudget(private val perSource: Int) {
    private val spent = ConcurrentHashMap<InetAddress, AtomicInteger>()

    fun charge(source: InetAddress) {
        spent.computeIfAbsent(source) { AtomicInteger(0) }.incrementAndGet()
    }

    fun isSpent(source: InetAddress): Boolean = (spent[source]?.get() ?: 0) >= perSource
}
