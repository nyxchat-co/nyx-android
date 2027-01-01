package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.domain.model.PeerBundle
import uniffi.navia_core.DidCommMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Puts a peer message into the ratchet at the one place every peer pack passes,
 * `NaviaManager.packRouted` and `packRoutedIfOpen`.
 *
 * The inner message `{id, type, body}` is encrypted on the pair's session, and the session blob is
 * stored before [seal] returns, so the frame Navia packs next carries a key that is already spent
 * in the database. What goes on to Navia is the outer message: a fresh random id,
 * [RatchetWire.TYPE_MSG] and the ciphertext as its body. The inner message keeps the id the
 * receiver files the message under.
 *
 * `dl` names the tag of the recipient root's device list the sender holds, and the first pre-key
 * message of a linked device carries its root's signed list beside the ciphertext, so the receiver
 * can file the device under its root before it opens anything.
 *
 * A pack that finds no session throws [RatchetNoSessionException] after asking the peer for one
 * ([RatchetService.requestReset], rate-limited): the caller keeps the copy queued, it does not
 * fail it. A pair held since a group call ([RatchetService.isHeld]) throws it too, and asks for nothing; so does any frame from a new
 * mailbox of a linked device that may not write yet ([NewMailboxWait]). A linked device asks a contact for a session only once the
 * contact can know it ([Introductions]).
 */
@Singleton
class RatchetSealer @Inject constructor(
    private val service: dagger.Lazy<RatchetService>,
    private val devices: DeviceDirectory,
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
    private val introductions: dagger.Lazy<Introductions>? = null,
) {

    /**
     * [message] as Navia packs it: unchanged for a type that goes bare, the outer ratchet message
     * for every other. [sentAt] is the time the message was written, set for a resend of history
     * or a replay of the outbox; it goes into the inner message, so the receiver can store the message where it was written.
     *
     * @throws RatchetNoSessionException when the pair has no session
     * @throws RatchetCryptoException when the engine refuses
     */
    suspend fun seal(message: DidCommMessage, from: String, to: String, sentAt: Long? = null): DidCommMessage {
        // Before the bare types: nothing at all leaves a new mailbox of a linked device yet
        if (silent(from)) throw RatchetNoSessionException()
        if (message.msgType in RatchetWire.BARE_SEND_TYPES) return message
        val ratchet = service.get()
        // Kept queued like a message with no session, and nothing is asked of the peer: the pair has one
        if (ratchet.isHeld(from, to)) throw RatchetNoSessionException()
        // The admin of a group learns which members can take it over from this mark, which nobody else is sent
        val inner = RatchetWire.innerBytes(message.id, message.msgType, message.body, System.currentTimeMillis(), sentAt, devices.listTag(devices.rootOf(to)), ratchet.recordsAsAdmin(from, to))
        val ct = try {
            ratchet.encrypt(from, to, inner)
        } catch (e: RatchetNoSessionException) {
            // A device that parked a spare is reached from it, so no `init` has to leave for it
            if (!startFromSpare(ratchet, from, to)) {
                if (coroutineContext[NoDeviceInit] == null || devices.rootOf(to) == to) askSession(ratchet, from, to)
                throw e
            }
            ratchet.encrypt(from, to, inner)
        }
        val ourRoot = devices.rootOf(from)
        val inBand = if (ourRoot != from && ratchet.isPreKey(ct)) devices.ownList(ourRoot) else null
        return DidCommMessage(
            id = UUID.randomUUID().toString(),
            msgType = RatchetWire.TYPE_MSG,
            body = RatchetWire.outerBody(ct, inBand),
            from = from,
            to = listOf(to),
            createdTime = null,
        )
    }

    /** Asks [to] for a session: at once where it can know [from], else once the main device has announced their chat. */
    private suspend fun askSession(ratchet: RatchetService, from: String, to: String) {
        val known = introductions?.get()
        if (known == null || known.known(from, to)) return ratchet.requestReset(from, to, InitReason.NEW)
        known.introduce(from, to) { if (!ratchet.hasSession(from, to)) ratchet.requestReset(from, to, InitReason.NEW) }
    }

    /** Starts the session from [from] to [to] on the spare bundle [to] parked with us, spending it; false when there is none, or no identity key of [to] is pinned. */
    private suspend fun startFromSpare(ratchet: RatchetService, from: String, to: String): Boolean {
        val ik = ratchet.pinnedKey(from, to) ?: return false
        val spare = devices.takeSpare(from, to) ?: return false
        return ratchet.startOutbound(from, to, PeerBundle(ik, spare.otk, spare.kem, spare.caps))
    }

    /** The DID this device sends as when a message is written from our [root]: its device DID on a linked device, [root] itself otherwise. */
    suspend fun speakingAs(root: String): String = devices.ourDeviceDid(root)

    /** Whether a message from [from] to [to] has to wait because the pair has no session, or is held. */
    suspend fun awaits(from: String, to: String): Boolean = silent(from) || service.get().let { !it.hasSession(from, to) || it.isHeld(from, to) }

    private suspend fun silent(from: String): Boolean = waits?.get()?.holdsSealing(from) == true

    /** Owes [peerDid] a resend of [ourDid]'s undelivered messages; see [RatchetService.oweResend]. */
    suspend fun oweResend(ourDid: String, peerDid: String) = service.get().oweResend(ourDid, peerDid)

    /** The frames opened, by the pair they belong to; see [RatchetService.arrived]. */
    fun arrivals(): kotlinx.coroutines.flow.Flow<SessionReady> = service.get().arrived

    /** Drops the account, sessions and pinned peer keys of [did], whose keys were deleted. */
    suspend fun forget(did: String) = service.get().forgetDid(did)

    /** A bundle a peer starts a session with [did] from. */
    suspend fun mintBundle(did: String): PeerBundle = service.get().mintBundle(did)

    /** Starts the outbound session to [peerDid] from its [bundle]. */
    suspend fun startOutbound(ourDid: String, peerDid: String, bundle: PeerBundle) {
        service.get().startOutbound(ourDid, peerDid, bundle)
    }

    /** Moves the session to [oldPeerDid] over to [newPeerDid], started from its [bundle], with [alongside] in the same transaction; see [RatchetService.rebindPeer]. */
    suspend fun rebindPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit) {
        service.get().rebindPeer(ourDid, oldPeerDid, newPeerDid, bundle, alongside)
    }

    /**
     * Asks each of [memberDids] greater than [ourGroupDid] for a session, and applies the held
     * `init`s of members the roster lists now.
     */
    suspend fun peersAdded(ourGroupDid: String, memberDids: List<String>) {
        val ratchet = service.get()
        val speaking = speakingAs(ourGroupDid)
        for (member in memberDids) {
            // A linked device a new member cannot know yet leaves the asking to the main device
            if (ourGroupDid < member && ratchet.needsSession(ourGroupDid, member) && introductions?.get()?.known(speaking, member) != false) {
                ratchet.requestReset(ourGroupDid, member, InitReason.NEW)
            }
        }
        ratchet.recheckHeldInits(ourGroupDid)
    }

    /** Drops the sessions and pinned keys of [memberDids] under [ourGroupDid]. */
    suspend fun peersRemoved(ourGroupDid: String, memberDids: List<String>) {
        val ratchet = service.get()
        for (member in memberDids) ratchet.forgetPeer(ourGroupDid, member)
    }
}
