package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.transfer.WipeNotice
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Undoes a join that did not finish: the main device is told that this device left, and nothing of the account stays here. */
class UnfinishedJoin @Inject constructor(
    private val devices: DeviceBook,
    private val transport: LinkTransport,
    private val queue: SyncQueue,
    private val owed: OwedUnlinks,
    private val users: UserRepository,
    private val recovery: RestoreRecovery,
    private val leaver: dagger.Lazy<DeviceLeaver>,
    private val marker: JoinMarker,
    private val mainLevel: MainDeviceLevel,
) {

    /**
     * Drops the pair with the main device before anything was filed. One that was made owes it a `left`; one that only waited is retired.
     * Its level goes too: the main device tells it ahead of the snapshot.
     */
    suspend fun dropPair() {
        for (pair in devices.ownDevices().filter { it.main }) {
            if (pair.linkPeerDid.isNotEmpty()) devices.oweUnlink(pair)
            devices.deleteOwnDevice(pair.id)
            if (pair.linkPeerDid.isEmpty()) transport.retire(pair.linkOurDid, pair.linkPeerDid)
        }
        devices.forgetSettings()
        mainLevel.forget()
    }

    /** Sends the `left` that [dropPair] owes; what does not go now goes at the next connect. A pair that is a mailbox is told on its own link. */
    suspend fun tellLeft() {
        for (pair in devices.owedUnlinks().filter { it.main }) owed.run(up = pair.linkOurDid)
    }

    /** Whether an import that failed took back all it filed. */
    suspend fun isUntouched(): Boolean = !recovery.isPending() && !users.isSetupComplete()

    /** Closes the DIDs this device made and erases it; the app starts again on Welcome, which says why. [tell] is false when the main device ended the link itself. */
    suspend fun erase(tell: Boolean) {
        if (tell) guarded { sayLeft() }
        while (true) {
            guarded { leaver.get().leave(WipeNotice.LinkUnfinished) }
            if (marker.stage() == null) return
            delay(RETRY_MS)
        }
    }

    private suspend fun sayLeft() {
        val main = devices.ownDevices().firstOrNull { it.main && it.linkPeerDid.isNotEmpty() } ?: return
        withTimeoutOrNull(LinkCodec.LEFT_SECONDS * 1000) {
            while (true) {
                // An item that is queued already is only sent again
                queue.queueForPerson(main.id, listOf(LinkItems.bare(LinkItems.LEFT)))
                if (queue.nothingOwedTo(main.id)) break
                delay(RETRY_MS)
            }
        }
    }

    private suspend fun guarded(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A step of undoing a join failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val RETRY_MS = 2_000L
    }
}
