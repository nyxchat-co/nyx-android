package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import javax.inject.Inject

/**
 * Removes a linked device from the account, from the main device (protocol 7.6, "Removing a device").
 *
 * The device is told to leave (`sync unlink`: it closes its own accounts and wipes through the retire path) and the
 * lists are signed anew without it. The peers get the new lists quietly, behind the next frame to each of them, so a
 * removal wakes no contact's phone; only for a device the person says was lost or stolen are they all told at once. Removal stops new messages to the device; it cannot erase what the
 * device already holds. The mediator is handed the closings the device signed, which end its DIDs there ([OwedCloses]). A
 * device that cannot be reached still goes: it is gone from the account either way, and the `unlink` stays owed over its pair
 * until the mediator takes it ([OwedUnlinks]).
 */
class UnlinkDeviceUseCase @Inject constructor(
    private val devices: DeviceBook,
    private val lists: DeviceWithdrawal,
    private val outbox: SyncQueue,
    private val transport: LinkTransport,
    private val mainLevel: MainDeviceLevel,
    private val closes: OwedCloses,
    @ApplicationScope private val scope: CoroutineScope,
    private val control: dagger.Lazy<ControlOutboxRepository>,
) {

    enum class Outcome {
        /** The device was told and is gone. */
        Removed,

        /** The device was removed, but it was not reached: it wipes itself when it connects and takes the unlink, which stays owed. */
        RemovedUnreached,

        /** This device is not the main one, or the device is not one of the account's. */
        Refused,
    }

    /**
     * Removes [ownDeviceId]. With [lost] the person says it was lost or stolen, and every contact is told now. It is done in
     * the app's scope: what was confirmed is finished when the screen that asked is left.
     */
    suspend operator fun invoke(ownDeviceId: String, lost: Boolean = false): Outcome = scope.async { remove(ownDeviceId, lost) }.await()

    private suspend fun remove(ownDeviceId: String, lost: Boolean): Outcome {
        val device = devices.ownDeviceById(ownDeviceId)
        if (device == null || device.main || !devices.isMain()) return Outcome.Refused
        // An unlink that could not be queued leaves nothing owed in the queue, and was never sent
        val reached = outbox.queueForAlone(device.id, listOf(LinkItems.bare(LinkItems.UNLINK))) && outbox.nothingOwedTo(device.id)
        // The lists first: they need the device's rows, which the removal retires
        lists.withdraw(device.id, atOnce = lost)
        closes.owe(device.id, atOnce = lost)
        if (reached) {
            remove(device)
            transport.retire(device.linkOurDid, device.linkPeerDid)
        } else {
            devices.oweUnlink(device)
            remove(device)
            Logger.d(TAG, "A removed device was not told")
        }
        closes.run(null)
        // The removal is whole by now; what does not get through stays owed, marked to go at once
        if (lost) control.get().flush()
        return if (reached) Outcome.Removed else Outcome.RemovedUnreached
    }

    /** The linked device [ownDeviceId] left of its own choice and said so: it is taken off the lists and the device list, and its pair is retired. Nothing is sent to it. */
    suspend fun left(ownDeviceId: String) {
        val device = devices.ownDeviceById(ownDeviceId)
        if (device == null || device.main || !devices.isMain()) return
        lists.withdraw(device.id, atOnce = false)
        closes.owe(device.id)
        remove(device)
        transport.retire(device.linkOurDid, device.linkPeerDid)
        closes.run(null)
    }

    private suspend fun remove(device: OwnDevice) {
        devices.deleteOwnDevice(device.id)
        // A raise a linked device asked for, and this one could not take, is not owed once none is linked
        if (devices.ownDevices().none { !it.main && it.name.isNotBlank() }) mainLevel.untaken = null
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
