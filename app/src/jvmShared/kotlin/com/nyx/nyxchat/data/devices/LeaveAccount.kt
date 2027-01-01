package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.account.DeleteAccountUseCase
import com.nyx.nyxchat.domain.devices.AccountDeleteNotice
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.transfer.WipeNotice
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a linked device does when the main device removes it or deletes the account: it closes its own accounts and wipes.
 * A close that cannot reach the mediator does not keep the device: it is erased anyway, since what it holds belongs to an account
 * it has left.
 */
@Singleton
class LeaveAccount @Inject constructor(
    private val delete: dagger.Lazy<DeleteAccountUseCase>,
) : DeviceLeaver {

    override suspend fun leave(notice: WipeNotice?) {
        if (delete.get()(notice) != DeleteAccountUseCase.Outcome.Deleted) {
            Logger.w(TAG, "The account was not closed and erased on leaving; erasing only")
            delete.get().eraseOnly(notice)
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}

/**
 * `sync left` to the main device, from a linked device that is about to leave, so the main device takes it off its lists and its Linked devices.
 * The item is given a moment to be ACKed: a main device that is away learns nothing, and the wipe that follows takes the rest with it.
 */
@Singleton
class LeftSync @Inject constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val outbox: SyncOutbox,
) : LeftNotice {

    override suspend fun send() {
        if (directory.isMain()) return
        val main = dao.ownDevices().firstOrNull { it.main } ?: return
        var queued = false
        repeat(WAIT_STEPS) {
            if (!queued) queued = outbox.queueForByPerson(main.id, listOf(LinkItems.bare(LinkItems.LEFT)))
            if (queued && outbox.nothingOwedTo(main.id)) return
            delay(WAIT_STEP_MS)
        }
    }

    private companion object {
        const val WAIT_STEPS = 10
        const val WAIT_STEP_MS = 500L
    }
}

/**
 * `sync account-delete` to every linked device, from the main device, before its own account goes (protocol 7.7). A device that
 * is offline runs it when it next connects, so the item is given a moment to be taken; a main device with no linked device sends nothing.
 */
@Singleton
class AccountDeleteSync @Inject constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val outbox: SyncOutbox,
) : AccountDeleteNotice {

    override suspend fun send() {
        if (!directory.isMain() || dao.ownDevices().isEmpty()) return
        var queued = false
        // Only an ACKed item leaves the queue; the wipe that follows takes the rest with it
        repeat(WAIT_STEPS) {
            // One that could not be queued leaves nothing owed, and was never sent: it is queued again
            if (!queued) queued = outbox.queueByPerson(LinkItems.bare(LinkItems.ACCOUNT_DELETE))
            if (queued && dao.ownDevices().all { outbox.nothingOwedTo(it.id) }) return
            delay(WAIT_STEP_MS)
        }
    }

    private companion object {
        const val WAIT_STEPS = 10
        const val WAIT_STEP_MS = 500L
    }
}
