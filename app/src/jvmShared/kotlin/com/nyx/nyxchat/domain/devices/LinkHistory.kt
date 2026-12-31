package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferTiming
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.TimeSource

/**
 * The main device's side of the history transfer (protocol 7.7, "Linking, in order"): the existing LAN transfer with
 * this device as the sender. The linked device asks for it over the link pair (`ask` with `history`), and the answer carries the
 * QR text that the camera would have carried, so no digits are compared. It serves one device at a time.
 */
@Singleton
class HistoryServer @Inject constructor(
    private val sessions: Lazy<TransferSessions>,
    private val archive: LinkArchive,
    private val devices: DeviceBook,
    @ApplicationScope private val scope: CoroutineScope,
) {

    private val serving = AtomicBoolean(false)

    /** The QR text for the linked device to dial, or null when this is not the main device, one transfer is running, or there is no LAN to listen on. */
    suspend fun open(): String? {
        if (!devices.isMain() || !serving.compareAndSet(false, true)) return null
        val sender = sessions.get().newSender(skipSas = true)
        val qr = try {
            sender.open()
        } catch (e: TransferException) {
            serving.set(false)
            sender.cancel()
            return null
        }
        Logger.i(TAG, "History: listening for the linked device")
        scope.launch { serve(sender) }
        return qr
    }

    private suspend fun serve(sender: TransferSender) {
        val begun = TimeSource.Monotonic.markNow()
        try {
            val link = sender.awaitChannel()
            Logger.i(TAG, "History: the linked device connected after ${begun.elapsedNow().inWholeMilliseconds} ms")
            try {
                link.stream.use { archive.createHistory(it, link.key) }
            } finally {
                link.key.fill(0)
            }
            Logger.i(TAG, "History: written after ${begun.elapsedNow().inWholeMilliseconds} ms")
            sender.awaitImported(TransferTiming.IMPORT_ACK_MILLIS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransferException) {
            Logger.d(TAG, "The history transfer ended: ${e.failure}")
        } catch (e: Exception) {
            Logger.w(TAG, "The history transfer failed: ${e.javaClass.simpleName}")
        } finally {
            sender.cancel()
            serving.set(false)
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}

/**
 * The linked device's side: asks the main device for the history, dials the code it answers and files what arrives. The device
 * needs to be on the same private network as the main device; the history goes no other way. [OwedHistory] says when to try.
 */
@Singleton
class FetchHistoryUseCase @Inject constructor(
    private val requests: RootRequests,
    private val sessions: TransferSessions,
    private val archive: LinkArchive,
    private val messages: MessageControlRepository,
    private val arrival: HistoryArrival,
    private val elapsed: LinkClock,
) {
    private val running = AtomicInteger()

    /** Whether a transfer is under way, from the dial until the history is filed: the app lock waits for it, and not for an ask with no answer. */
    val underway: Boolean get() = running.get() > 0

    internal var clock: () -> Long = System::currentTimeMillis

    /** The code of a main device that could not be reached. It listens under it until the code runs out, so it is dialled again before another is asked for. */
    private var held: Code? = null

    /** An ask is made or hurried by one caller at a time, or the wish of the person would send a second one. */
    private val asking = Mutex()

    private class Code(val qr: String, val cameAtMs: Long)

    /** By the time that passed here: the clocks of the two devices may differ, and a code that is read is taken for long after nobody listens under it. */
    private fun Code.isLive(): Boolean = elapsed.elapsedMs() - cameAtMs < TransferTiming.QR_TTL_SECONDS * 1_000L

    enum class Outcome {
        Done,

        /** This device has no main device to ask. */
        NoMainDevice,

        /** The main device has not answered yet, or not in time to be dialled. The ask stands, and the next call waits for its answer. */
        MainAway,

        /** The main device could not listen, or this device is on no local network. */
        NotOnNetwork,

        /** The main device listens and could not be reached: not on the same network. The next call dials it again and asks for nothing. */
        Unreachable,

        /** As [Unreachable], and it was the system of this device that let no connection out. */
        Blocked,

        /** Nobody listens under the code any more: the main device closed the session it opened for this one. */
        Refused,

        /** The transfer broke off, or what came could not be filed. */
        Failed,

        /** This device has no room for the history. */
        NoSpace,
    }

    /**
     * One try, which waits up to [answerWithinMs] for the main device to answer; [onReceiving] is called once the history is on its way. It is
     * [byPerson] while a person waits for it. A device that is on no local network could not dial, and asks for nothing. Nothing is
     * dialled once [mayDial] is false, and a code that came too late for it is kept for the next call.
     */
    suspend operator fun invoke(answerWithinMs: Long, byPerson: Boolean, mayDial: () -> Boolean = { true }, onReceiving: () -> Unit = {}): Outcome {
        if (!sessions.hasLocalNetwork()) return Outcome.NotOnNetwork
        val outcome = attempt(answerWithinMs, byPerson, mayDial, onReceiving)
        // Once: a main device that keeps answering with dead codes is left alone like one that cannot listen
        return if (outcome == Outcome.Refused) attempt(answerWithinMs, byPerson, mayDial, onReceiving) else outcome
    }

    private suspend fun attempt(answerWithinMs: Long, byPerson: Boolean, mayDial: () -> Boolean, onReceiving: () -> Unit): Outcome {
        held?.takeIf { it.isLive() }?.let { return dial(it, mayDial, onReceiving) }
        while (true) {
            val begun = elapsed.elapsedMs()
            if (!ask(byPerson)) return Outcome.NoMainDevice
            val reply = requests.historyAnswer(answerWithinMs)
            log("the wait for the answer ended with ${reply.javaClass.simpleName}", begun)
            if (reply != RootRequests.Reply.TimedOut) arrival.ask = null
            when (reply) {
                is RootRequests.Reply.Done -> {
                    val qr = reply.result.optString(RootRequests.FIELD_QR).takeIf { it.isNotBlank() } ?: return Outcome.Failed
                    // One that lay here past its life is no answer to this try
                    val code = Code(qr, reply.atMs)
                    if (code.isLive()) return dial(code, mayDial, onReceiving)
                }
                RootRequests.Reply.NoMainDevice -> return Outcome.NoMainDevice
                RootRequests.Reply.TimedOut -> return Outcome.MainAway
                is RootRequests.Reply.Failed -> return Outcome.NotOnNetwork
            }
        }
    }

    /** The person wants it now, while a try waits for the main device: the ask that lies here goes at once. */
    suspend fun askNow() {
        if (held?.isLive() != true && !underway && sessions.hasLocalNetwork()) ask(byPerson = true)
    }

    /** False when there is no main device to ask. */
    private suspend fun ask(byPerson: Boolean): Boolean = asking.withLock {
        if (!isAsked()) return@withLock requests.askForHistory(byPerson, clock())
        if (byPerson) requests.hurryHistory()
        true
    }

    private fun isAsked(): Boolean = arrival.ask?.let { clock() - it.atMs in 0..ASK_STANDS_MS } == true

    private suspend fun dial(code: Code, mayDial: () -> Boolean, onReceiving: () -> Unit): Outcome {
        if (!mayDial()) return Outcome.MainAway.also { held = code }
        held = null
        running.incrementAndGet()
        val begun = elapsed.elapsedMs()
        return try {
            receive(sessions.newReceiver(skipSas = true), code.qr, onReceiving)
        } catch (e: TransferException) {
            log("the transfer ended with ${e.failure}", begun)
            when (e.failure) {
                TransferFailure.InvalidQr -> Outcome.NotOnNetwork
                TransferFailure.Unreachable -> Outcome.Unreachable.also { held = code }
                TransferFailure.Blocked -> Outcome.Blocked.also { held = code }
                TransferFailure.Refused -> Outcome.Refused
                else -> Outcome.Failed
            }
        } finally {
            running.decrementAndGet()
        }
    }

    private suspend fun receive(receiver: TransferReceiver, qr: String, onReceiving: () -> Unit): Outcome = coroutineScope {
        // The stream is read with blocking calls, which a lock ends only by closing the connection under them
        val connection = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                receiver.cancel()
            }
        }
        val begun = elapsed.elapsedMs()
        try {
            receiver.connect(qr)
            val link = receiver.awaitChannel()
            log("connected", begun)
            onReceiving()
            val filed = try {
                // The main device can serve again while this one files what it gave
                link.stream.use { archive.restoreHistory(it, link.key, onTaken = receiver::cancel) }
            } finally {
                link.key.fill(0)
            }
            if (filed is BackupResult.Failed) return@coroutineScope if (filed.failure == BackupFailure.NoSpace) Outcome.NoSpace else Outcome.Failed
            messages.applyParked()
            arrival.markArrived()
            log("received and filed", begun)
            Outcome.Done
        } finally {
            connection.cancel()
        }
    }

    private fun log(step: String, begunMs: Long) = Logger.i(TAG, "History: $step after ${elapsed.elapsedMs() - begunMs} ms")

    private companion object {
        const val TAG = "DEVICE_LINK"

        /**
         * How long an ask with no answer stands before another goes, across restarts too. Each one is a frame on the link pair, at
         * Maximum as well, and the main device finds all of them when it is opened, and for the first listens on the network for two minutes.
         */
        const val ASK_STANDS_MS = 6 * 60 * 60 * 1_000L
    }
}
