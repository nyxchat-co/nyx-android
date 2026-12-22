package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferTiming
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The main device's side of the optional history transfer (protocol 7.7, "Linking, in order"): the existing LAN transfer with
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
 * needs to be on the same private network as the main device; elsewhere it keeps contacts and no history.
 */
@Singleton
class FetchHistoryUseCase @Inject constructor(
    private val requests: RootRequests,
    private val sessions: TransferSessions,
    private val archive: LinkArchive,
) {
    private val running = AtomicInteger()

    /** Whether a fetch is under way: the app lock waits for it. */
    val underway: Boolean get() = running.get() > 0

    enum class Outcome {
        Done,

        /** This device has no main device to ask. */
        NoMainDevice,

        /** The main device did not answer. */
        MainAway,

        /** The main device could not listen, or this device could not reach it: not on the same network. */
        NotOnNetwork,

        /** The transfer broke off, or what came could not be filed. */
        Failed,
    }

    suspend operator fun invoke(): Outcome {
        running.incrementAndGet()
        try {
            return fetch()
        } finally {
            running.decrementAndGet()
        }
    }

    private suspend fun fetch(): Outcome {
        val qr = when (val reply = requests.ask(LinkItems.OP_HISTORY)) {
            is RootRequests.Reply.Done -> reply.result.optString("qr").takeIf { it.isNotBlank() } ?: return Outcome.Failed
            RootRequests.Reply.NoMainDevice -> return Outcome.NoMainDevice
            RootRequests.Reply.TimedOut -> return Outcome.MainAway
            is RootRequests.Reply.Failed -> return Outcome.NotOnNetwork
        }
        val receiver = sessions.newReceiver(skipSas = true)
        try {
            receiver.connect(qr)
            val link = receiver.awaitChannel()
            val filed = try {
                link.stream.use { archive.restoreHistory(it, link.key) }
            } finally {
                link.key.fill(0)
            }
            if (filed !is BackupResult.Success) return Outcome.Failed.also { receiver.cancel() }
            receiver.sendImported()
            return Outcome.Done
        } catch (e: CancellationException) {
            receiver.cancel()
            throw e
        } catch (e: TransferException) {
            receiver.cancel()
            return if (e.failure == TransferFailure.Unreachable || e.failure == TransferFailure.InvalidQr) Outcome.NotOnNetwork else Outcome.Failed
        }
    }
}
