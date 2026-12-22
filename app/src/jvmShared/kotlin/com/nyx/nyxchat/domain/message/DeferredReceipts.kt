package com.nyx.nyxchat.domain.message

import com.nyx.nyxchat.domain.model.MessageId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delivered receipts whose sender DID matched no conversation when they arrived, held until the
 * whistle accept that binds that DID has landed (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * An operator's browser sends the receipt for a whistle's first message from the per-thread DID,
 * once it has stored the message the source sent after the accept that introduces that DID. Frames are applied in arrival order, which
 * covers the ordinary case. The mediator can still hand the two over the other way round: it keeps
 * re-delivering into a stale half-open socket of the same user, so the accept can reach this device
 * minutes after the receipt. Until the accept rebinds the organisation participant, the thread DID
 * resolves to no conversation, and a receipt that is simply dropped leaves the open text at a
 * single tick for good. [com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler]
 * holds such a receipt here instead, and the whistle handler has it replayed once the accept is in.
 *
 * A held receipt keeps exactly the authority it arrived with. Only a receipt Navia reported
 * authenticated, carrying usable ids, is held, and the replay resolves its sender afresh and runs
 * every check a receipt arriving after the accept meets. What is held is therefore what the same
 * DID could confirm by sending the receipt again later.
 *
 * The holder is bounded, because any DID that knows ours can send receipts: [MAX_DIDS] sender
 * DIDs, the least recently deferred evicted first, and [MAX_IDS_PER_DID] distinct ids per DID,
 * the earliest kept (the handler keeps the first ids of an oversized receipt the same way). Every
 * id meets `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", so one is at most [MessageId.MAX_CHARS] characters and the
 * whole holder stays within about a million characters of ids. A sender DID longer than
 * [MAX_DID_CHARS] is not held at all (the gateway accepts an `open` whose `from` is at most 2 048
 * bytes, `docs/protocols/whistles.md`, "Messages, receipts and the ratchet", and a genuine `did:peer:2` thread DID is a few hundred
 * characters), so the keys are bounded as well. A flood from many DIDs can push a genuine receipt
 * out; that costs its tick and nothing more.
 *
 * In memory only. The receipt frame is ACKed at the mediator when it is held, so a process death
 * between the receipt and the accept loses it, and the open text stays at a single tick: the same
 * outcome an early receipt had before this holder existed.
 */
@Singleton
class DeferredReceipts @Inject constructor() {

    private val lock = Any()

    /**
     * Held ids by sender DID. Iteration order is deferral order: [defer] re-inserts its DID at the
     * end, so the first key is always the least recently deferred one and the next to go.
     */
    private val heldByDid = LinkedHashMap<String, LinkedHashSet<String>>()

    /** How many sender DIDs currently have ids held. */
    internal val size: Int
        get() = synchronized(lock) { heldByDid.size }

    /**
     * Holds [ids] under [from], merged with anything already held for that DID and de-duplicated.
     *
     * The handler passes only ids that meet `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"; the filter runs here again so
     * the memory bound holds whoever the caller is.
     */
    fun defer(from: String, ids: List<String>) {
        if (from.isBlank() || from.length > MAX_DID_CHARS) return
        val usable = ids.filter(MessageId::isValid)
        if (usable.isEmpty()) return

        synchronized(lock) {
            val held = heldByDid.remove(from) ?: LinkedHashSet()
            for (id in usable) {
                if (held.size >= MAX_IDS_PER_DID) break
                held.add(id)
            }
            heldByDid[from] = held

            while (heldByDid.size > MAX_DIDS) {
                heldByDid.remove(heldByDid.keys.first())
            }
        }
    }

    /** Removes and returns the ids held under [from], in the order they were first held. */
    fun take(from: String): List<String> = synchronized(lock) {
        heldByDid.remove(from)?.toList().orEmpty()
    }

    private companion object {
        /** Upper bound on sender DIDs with ids held. */
        const val MAX_DIDS = 32

        /** Upper bound on distinct ids held for one sender DID, the handler's per-receipt cap. */
        const val MAX_IDS_PER_DID = 256

        /** Longest sender DID held, the gateway's bound on an `open`'s `from`. */
        const val MAX_DID_CHARS = 2_048
    }
}
