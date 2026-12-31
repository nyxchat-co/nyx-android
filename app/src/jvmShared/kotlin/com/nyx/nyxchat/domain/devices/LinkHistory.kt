package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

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
        scope.launch { serve(sender) }
        return qr
    }

    private suspend fun serve(sender: TransferSender) {
        try {
            val link = sender.awaitChannel()
            try {
                link.stream.use { archive.createHistory(it, link.key) }
            } finally {
                link.key.fill(0)
            }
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
) {
    private val running = AtomicInteger()

    /** Whether a transfer is under way, from the dial until the history is filed: the app lock waits for it, and not for an ask with no answer. */
    val underway: Boolean get() = running.get() > 0

    internal var clock: () -> Long = System::currentTimeMillis

    /** The code of a main device that could not be reached. It listens under it until the code runs out, so it is dialled again before another is asked for. */
    private var code: String? = null

    enum class Outcome {
        Done,

        /** This device has no main device to ask. */
        NoMainDevice,

        /** The main device has not answered yet. The ask stands, and the next call waits for its answer. */
        MainAway,

        /** The main device could not listen, or this device could not reach it: not on the same network. */
        NotOnNetwork,

        /** The transfer broke off, or what came could not be filed. */
        Failed,
    }

    /** One try, which waits up to [answerWithinMs] for the main device to answer; [onReceiving] is called once the history is on its way. */
    suspend operator fun invoke(answerWithinMs: Long, onReceiving: () -> Unit = {}): Outcome {
        code?.let { held -> dial(held, onReceiving)?.let { return it } }
        if (!isAsked()) {
            if (!requests.askForHistory()) return Outcome.NoMainDevice
            arrival.askedAtMs = clock()
        }
        val reply = requests.historyAnswer(answerWithinMs)
        if (reply != RootRequests.Reply.TimedOut) arrival.askedAtMs = null
        return when (reply) {
            is RootRequests.Reply.Done -> {
                val qr = reply.result.optString(RootRequests.FIELD_QR).takeIf { it.isNotBlank() } ?: return Outcome.Failed
                dial(qr, onReceiving) ?: Outcome.NotOnNetwork
            }
            RootRequests.Reply.NoMainDevice -> Outcome.NoMainDevice
            RootRequests.Reply.TimedOut -> Outcome.MainAway
            is RootRequests.Reply.Failed -> Outcome.NotOnNetwork
        }
    }

    private fun isAsked(): Boolean = arrival.askedAtMs?.let { clock() - it in 0..ASK_STANDS_MS } == true

    /** Null when [qr] has run out and nobody listens under it any more. */
    private suspend fun dial(qr: String, onReceiving: () -> Unit): Outcome? {
        code = null
        running.incrementAndGet()
        return try {
            receive(sessions.newReceiver(skipSas = true), qr, onReceiving)
        } catch (e: TransferException) {
            when (e.failure) {
                TransferFailure.InvalidQr -> null
                TransferFailure.Unreachable -> Outcome.NotOnNetwork.also { code = qr }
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
        try {
            receiver.connect(qr)
            val link = receiver.awaitChannel()
            onReceiving()
            val filed = try {
                link.stream.use { archive.restoreHistory(it, link.key) }
            } finally {
                link.key.fill(0)
            }
            if (filed !is BackupResult.Success) return@coroutineScope Outcome.Failed
            messages.applyParked()
            arrival.markArrived()
            acknowledge(receiver)
            Outcome.Done
        } finally {
            connection.cancel()
        }
    }

    /** The history is here either way: a main device that is not told only waits a little longer before it closes. */
    private suspend fun acknowledge(receiver: TransferReceiver) {
        try {
            receiver.sendImported()
        } catch (e: TransferException) {
            Logger.d(TAG, "The main device was not told of the history: ${e.failure}")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"

        /**
         * How long an ask with no answer stands before another goes, across restarts too. Each one is a frame on the link pair, at
         * Maximum as well, and the main device finds all of them when it is opened, and for the first listens on the network for two minutes.
         */
        const val ASK_STANDS_MS = 6 * 60 * 60 * 1_000L
    }
}
