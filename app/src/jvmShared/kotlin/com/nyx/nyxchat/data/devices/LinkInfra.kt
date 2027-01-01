package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.prekey.KeyResult
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.whistle.MailboxUnavailableException
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** [LinkTransport] over Navia, the mediator and the ratchet: the plumbing a link pair shares with an invite. */
@Singleton
class NaviaLinkTransport @Inject constructor(
    private val navia: NaviaRepository,
    private val origin: MediatorOriginConfig,
    private val advertiser: MediatorAuthAdvertiser,
    private val keyDirectory: InviteKeyDirectory,
    private val wire: ControlWire,
    private val mediatorDids: MediatorDidRepository,
    private val ratchet: dagger.Lazy<RatchetService>,
    private val receiveDids: ReceiveDidFactory,
    private val settle: dagger.Lazy<MainSocketSettler>,
) : LinkTransport {

    override suspend fun mintLinkDid(): String? {
        if (receiveDids.usesMailboxes()) return mintMailbox(conversation = null)
        settle.get().bringUp()
        // The account exists before anything is linked to it
        mediatorDids.getOrCreateOwnMediatorDid() ?: return null
        val endpoint = origin.origin ?: return null
        val did = when (val made = navia.generateDID(endpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID))) {
            is Result.Success -> made.data
            else -> return null
        }
        if (advertiser.advertise(did, AdvertiseRequest.Link) !is Result.Success) {
            advertiser.advertiseLater(did)
            Logger.d(TAG, "A link DID was not advertised")
            return null
        }
        return did
    }

    override suspend fun mintLinkBundle(ourDid: String): PeerBundle? {
        val bundle = mintBundle(ourDid) ?: return null
        if (keyDirectory.publish(ourDid, bundle.kem) !is KeyResult.Ok) return null
        return bundle
    }

    override suspend fun mintDeviceDid(conversation: String): String? {
        if (receiveDids.usesMailboxes()) return mintMailbox(conversation)
        val endpoint = origin.origin ?: return null
        val did = when (val made = navia.generateDID(endpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID))) {
            is Result.Success -> made.data
            else -> return null
        }
        if (advertiser.advertise(did, AdvertiseRequest.Opening(DidClass.CHAT)) !is Result.Success) {
            advertiser.advertiseLater(did)
            return null
        }
        return did
    }

    override fun deviceDidsKept(dids: List<String>) = advertiser.advertiseAllLater(dids)

    /** A mailbox, which is connected, registered with the wake log and funded by the factory, and is never advertised. */
    private suspend fun mintMailbox(conversation: String?): String? {
        val endpoint = origin.origin ?: return null
        return try {
            receiveDids.create(endpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID), conversation)
        } catch (e: MailboxUnavailableException) {
            Logger.d(TAG, "A mailbox for a device could not be prepared")
            null
        }
    }

    override suspend fun discardDeviceDid(did: String) {
        receiveDids.discard(did)
    }

    override suspend fun mintBundle(ourDid: String): PeerBundle? = (navia.mintRatchetBundle(ourDid) as? Result.Success)?.data

    override suspend fun startSession(ourDid: String, peerDid: String, keys: InviteKeys): Boolean {
        val kem = (keyDirectory.fetch(peerDid, via = ourDid) as? KeyResult.Ok)?.value ?: return false
        val bundle = keys.bundleWith(kem) ?: return false
        return navia.startRatchetSession(ourDid, peerDid, bundle) is Result.Success
    }

    override suspend fun send(type: String, body: JSONObject, ourDid: String, peerDid: String): WireResult = try {
        wire.send(DeviceFrames.frameOf(type, body.toString(), ourDid, peerDid), ourDid, peerDid)
    } catch (e: CancellationException) {
        throw e
    }

    override suspend fun retire(ourDid: String, peerDid: String) {
        try {
            ratchet.get().forgetPeer(ourDid, peerDid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A link pair's session was not dropped: ${e.javaClass.simpleName}")
        }
        // A mailbox is closed on the mediator later; it is never advertised, so there is no closing advertise
        if (receiveDids.usesMailboxes()) receiveDids.discard(ourDid) else advertiser.advertiseLater(ourDid)
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}

/** [ListSigner] over Navia: the root's key is in its store on the main device. */
@Singleton
class NaviaListSigner @Inject constructor(
    private val navia: dagger.Lazy<com.nyx.nyxchat.data.navia.NaviaManager>,
) : com.nyx.nyxchat.domain.devices.ListSigner {

    override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): com.nyx.nyxchat.domain.devices.SignedList {
        val manager = navia.get()
        val blob = manager.signDeviceListIfOpen(root, version, devices)
        return com.nyx.nyxchat.domain.devices.SignedList(blob, manager.deviceListTag(blob))
    }

    override suspend fun tag(blob: ByteArray): String = navia.get().deviceListTag(blob)
}

/** [Closer] over Navia, which holds the key of each DID of ours. */
@Singleton
class NaviaCloser @Inject constructor(
    private val navia: dagger.Lazy<com.nyx.nyxchat.data.navia.NaviaManager>,
) : com.nyx.nyxchat.domain.devices.Closer {

    override suspend fun sign(did: String): ByteArray? = orNull { navia.get().signDidClosingIfOpen(did) }

    override suspend fun owner(closing: ByteArray): String? = orNull { navia.get().verifyDidClosingIfOpen(closing) }

    private inline fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: com.nyx.nyxchat.data.navia.NaviaClosedException) {
        throw e
    } catch (e: Exception) {
        // The type only: a Navia error can quote a DID
        Logger.d("DEVICE_LINK", "A closing was not signed or not read: ${e.javaClass.simpleName}")
        null
    }
}
