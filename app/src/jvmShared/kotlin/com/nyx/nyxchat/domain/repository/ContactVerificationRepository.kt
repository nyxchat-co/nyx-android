package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.ContactMerge
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.VerifyLink

/**
 * Contact verification and recognition over the chats of this device (`docs/protocols/whistles.md`,
 * "Messages, receipts and the ratchet", "Contact verification"). A chat is verified by the two pairwise
 * DIDs it binds and never by the ratchet identity key, so a restore does not undo it; the method is stored
 * and never shown.
 *
 * Recognition keeps a contact from becoming a second chat. The device that shows a code tags its kept
 * chats ([knownTags]); the one that reads the code looks for a tag of a chat of its own ([recognise]), and
 * sends nothing when it finds one. A chat takes part only with a pair secret, which it gets with its
 * activation ([activateScan], [activateShownInvite]).
 *
 * A chat a restore left without a session is silent: its contact may have moved to a DID the backup does not
 * know, and then nothing sent in it arrives. A code never ends at such a chat. It is answered, and once the new
 * chat is made the old one goes on with its DIDs ([foldIntoKnown]). Only the other end of the old chat has its pair
 * secret, so somebody else who saw the code gets a chat of their own.
 */
interface ContactVerificationRepository {

    /**
     * Applies a `contact-confirm` whose [proof] arrived in the direct chat [conversationId], proven
     * from [peerDid], with [ourDid] our DID in it.
     *
     * The proof has to answer one of the codes this device still shows and never exported
     * ([ContactFingerprint.confirmProof]): the contact read it off this screen. On a match the chat
     * is marked verified (an already verified chat keeps its first method and time).
     *
     * @return whether a code matched and the chat was verified.
     */
    suspend fun applyContactConfirm(conversationId: String, peerDid: String, ourDid: String, proof: ByteArray): Boolean

    /**
     * Applies a `contact-merge` that arrived in the direct chat [conversationId] from [peerDid], sent
     * to [ourDid]: when the proof is the chat's own ([ContactFingerprint.mergeProof]) and this device
     * has an ACTIVE direct chat with exactly the two DIDs the frame names, that chat is folded into
     * [conversationId]. When the frame names the two DIDs of [conversationId] itself, the chat whose proof it is goes on with them.
     *
     * A merge that arrives before the new chat is ACTIVE (the code's owner finishes its accept after the scanner
     * has answered it) is kept on the record of that accept and done by [foldInto] once the chat is.
     * Neither chat is folded into or from a blocked or hidden chat.
     *
     * @return whether a chat was folded or brought back, or the merge was kept.
     */
    suspend fun applyContactMerge(conversationId: String, peerDid: String, ourDid: String, merge: ContactMerge): Boolean

    /**
     * The person said they read the code of [codeDid] and [nonce] in person: the direct chat
     * [conversationId] is marked verified and a `contact-confirm` is queued in it, proving the nonce
     * ([ContactFingerprint.confirmProof]). Repeating it queues the one frame once.
     *
     * @return whether the chat is an ACTIVE direct chat and the frame was queued.
     */
    suspend fun confirmInPerson(conversationId: String, codeDid: String, nonce: String): Boolean

    /**
     * Folds the chat [conversationId], just made with the code of [codeDid] and [nonce], together with the kept chat of this
     * device that the code's owner named in [known], and queues the `contact-merge` that has the owner do the same.
     *
     * - A chat that works on both ends stays on its DIDs and takes in the new one.
     * - A chat that is silent on either end goes on with the DIDs of the new one.
     * - Neither, when the owner's app cannot bring a chat back: the new chat stays a chat of its own.
     *
     * @return the chat that stays, or null when nothing was folded.
     */
    suspend fun foldIntoKnown(conversationId: String, known: KnownTags, codeDid: String, nonce: String): String?

    /**
     * Folds [folding] into [keeping], or with [mends] has [keeping] go on with the DIDs of [folding], as [applyContactMerge] does
     * for a frame whose chat was not ACTIVE yet: the accept that held the frame calls it once the chat is. Both must be ACTIVE
     * direct chats and [keeping] neither blocked nor hidden.
     *
     * @return the chat that stays, or null when the fold was not done.
     */
    suspend fun foldInto(folding: String, keeping: String, mends: Boolean): String?

    /**
     * Keeps on the scanner's PENDING row [conversationId] how it got its code ([intake], a
     * `ScanIntake`) and the code's [nonce]. Only a camera scan can verify the chat when the inviter says
     * the code was `shown` only on its screen.
     *
     * @return whether the row was still PENDING and was written. A false answer leaves the scan
     *   unverifiable, which is the safe side.
     */
    suspend fun recordScan(conversationId: String, intake: String, nonce: String): Boolean

    /**
     * The recognition tags of the kept chats of this device for the code of [codeDid] and [nonce], the
     * most recently active first: one for each ACTIVE direct chat that is not hidden, not blocked and
     * holds a pair secret, which says whether the chat works or is silent, then for each that works one that
     * says it can be brought back. The caller seals them with random ones up to the set's size.
     */
    suspend fun knownTags(codeDid: String, nonce: String): List<ByteArray>

    /** The tags of [knownTags] that say a chat can be brought back, for the scanner of a QR code or a link, who has read the rest beside the code. */
    suspend fun mendTags(codeDid: String, nonce: String): List<ByteArray>

    /**
     * The kept chat of this device, hidden ones excluded, that holds a pair secret and whose tag for
     * the code of [codeDid] and [nonce] is in [known]; null when none does, or when the chat is silent on
     * either end and the code is to be answered. A blocked contact's chat is always recognised, because the
     * scanner still tells the person whose code it is.
     */
    suspend fun recognise(known: KnownTags, codeDid: String, nonce: String): KnownChat?

    /**
     * Lets go of the scan's fresh DID [did]: its advertise is closed and its keys removed, best
     * effort, because the scan became no chat.
     */
    suspend fun releaseScanDid(did: String)

    /**
     * The scanner's PENDING row [conversationId] goes ACTIVE, once, takes the chat's [pair] secret (null
     * when the accept carried none, or a malformed one) and what it kept of the scan is cleared. It is
     * verified in the same write when the code was read with the camera and the inviter says it was
     * [shown] only on its screen. Our DID in the chat is advertised again as the chat now stands, as
     * every PENDING-to-ACTIVE change does.
     *
     * @return whether the row was PENDING and is ACTIVE now.
     */
    suspend fun activateScan(conversationId: String, shown: Boolean, pair: ByteArray?): Boolean

    /**
     * The inviter's hidden PENDING row [conversationId] goes ACTIVE, once, and is verified in the
     * same write: the code it answered was never exported, so only a device that saw its screen
     * could have scanned it. The advertise follows as for [activateScan].
     *
     * @return whether the row was PENDING and is ACTIVE now.
     */
    suspend fun activateShownInvite(conversationId: String): Boolean

    /**
     * Marks the direct chat [conversationId] verified by [via], when it is ACTIVE and not verified
     * yet.
     *
     * @return whether it was marked now.
     */
    suspend fun markVerified(conversationId: String, via: String): Boolean

    /**
     * Forgets that the direct chat [conversationId] was verified. The contact is told nothing.
     *
     * @return whether it was verified and is not any more.
     */
    suspend fun clearVerification(conversationId: String): Boolean

    /** What the contact screen shows for the ACTIVE direct chat [conversationId], or null for any other chat. */
    suspend fun securityOf(conversationId: String): ContactSecurity?

    /** What [link] says about the ACTIVE direct chats of this device. */
    suspend fun resolveLink(link: VerifyLink): LinkMatch
}
