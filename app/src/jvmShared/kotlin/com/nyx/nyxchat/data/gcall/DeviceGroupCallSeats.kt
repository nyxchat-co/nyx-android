package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.devices.ListBlob
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** The seats of a call, from the device lists this account holds and the identity keys its ratchet pinned. */
@Singleton
class DeviceGroupCallSeats @Inject constructor(
    private val directory: DeviceDirectory,
    private val devices: DeviceDao,
    private val ratchet: RatchetDao,
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
    private val calls: dagger.Lazy<CallDevices>? = null,
) : GroupCallSeats {

    /** A new mailbox that writes nothing yet is no seat: the keys of a room are sealed under the seat's DID. Nor is a DID no call is taken from ([CallDevices.mayCall]). */
    override suspend fun ours(root: String): String? {
        val own = devices.thisDeviceOf(root) ?: return standing(root)
        return own.takeUnless { waits?.get()?.holdsSealing(it) == true || calls?.get()?.mayCall(root, it) == false }
    }

    override suspend fun standing(root: String): String? = devices.thisDeviceOf(root) ?: root.takeIf { devices.isMain() }

    override suspend fun of(roots: List<String>): Map<String, String> = directory.fanOut(roots)

    override suspend fun siblings(root: String, ours: String): Set<String> {
        // A linked device holds no rows for the account's other devices: they are named in the list of its own root
        val listed = directory.ownList(root)?.let(ListBlob::devicesOf).orEmpty()
        return (listOf(root) + directory.linkedOf(root) + listed).toSet() - ours
    }

    override fun changes(ours: String): Flow<Map<String, String>> = combine(devices.observeListState().endOnLock(), ratchet.observePeerKeys(ours).endOnLock()) { lists, peers ->
        lists to peers.mapNotNull { peer -> peer.peerIk?.let { peer.peerDid to Base64Url.encode(it) } }.toMap()
    }.distinctUntilChanged().map { it.second }
}
