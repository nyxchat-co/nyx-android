package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.model.JsonText
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/**
 * The sender keys of one group call (`docs/protocols/group-calls.md`, "Keys"). Every participant encrypts the frames it sends
 * under one 32-byte key of its own and hands that key to each other participant inside the pair's Olm ratchet, on the
 * room's data channel, in a [GroupCallEnvelope] packet. A key that opens in the session with a roster member proves that member is
 * the participant. Who gets a key, and when, is [com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan]'s to say; this class only makes and
 * opens the messages.
 *
 * A participant sits under its seat DID: the member's root DID on its main device, the device's own DID on any other. The pseudonym
 * and the pair session are the seat's; who is proven is the member, its root. A seat that is not a root names its root in every
 * message, and is proven only when the signed list says the same root, so no member can file another's device under itself.
 *
 * - **Key.** Our key, ratcheted one step first for a newcomer ([ratchet]).
 * - **Rotate.** A fresh key is made ([rotate]) and sent; it becomes ours for sending at [apply], once the others have had time to receive it.
 * - **Need.** A frame that cannot be opened asks its sender for the key again; it is answered with the key that is pending, if a
 *   rotation is switching keys, else the current one.
 *
 * The body of a packet is the Olm ciphertext of `{"t":"key"|"need","call","pid","i","k","root"}`; `k` is the base64 of the key, and
 * `root` is there from a seat that is not a root.
 *
 * Nothing here talks to the network: [sealed] and [receive] work on bytes, and [GroupCallPairCipher] is the only door to a
 * ratchet. A frame from a pseudonym that no seat of a member owns is dropped, and so is a key from a pseudonym that has left the room,
 * which would set again the key its leave dropped. Every key is at [KEY_INDEX]: a key at another index would outlive the leave.
 */
internal class GroupCallKeys(
    private val secret: ByteArray,
    private val ourDid: String,
    private val callId: String,
    private val ownPid: String,
    /** The seats of the other members, seat DID to root. */
    private val seats: () -> Map<String, String>,
    private val cipher: GroupCallPairCipher,
    private val frameKeys: GroupCallFrameKeys,
    private val random: SecureRandom = SecureRandom(),
    /** Our root; [ourDid], our seat, differs from it on a linked device. A move of the group during the call changes it alone. */
    var ourRoot: String = ourDid,
) {
    private val dcKey = GroupCallSecrets.dcKey(secret)

    sealed interface Result {
        /** The key of [pid] opened in the session with [seatDid], a seat of the member [memberDid]. */
        data class Proven(val pid: String, val memberDid: String, val seatDid: String = memberDid) : Result {
            // The DIDs name a person
            override fun toString(): String = "Proven"
        }

        /** [pid] asked for our key again, and the ask opened in the session with [seatDid], a seat of the member [memberDid]. */
        data class Needed(val pid: String, val memberDid: String, val seatDid: String = memberDid) : Result {
            override fun toString(): String = "Needed"
        }

        /** A cover packet, or one that did not open or could not be proven. */
        data object Dropped : Result
    }

    @Volatile
    var ownKey: ByteArray = newKey()
        private set

    /** The key a rotation made, until [apply] makes it ours. */
    @Volatile
    var pending: ByteArray? = null
        private set

    /** The pseudonyms that left the room and have not come back. */
    private val gone = HashSet<String>()

    /** The member [pid] is a seat of, by root. */
    fun memberOf(pid: String): String? = seatOf(pid)?.second

    /** The member whose main device [pid] is, by root; null for any other seat of theirs. */
    fun mainDeviceOf(pid: String): String? = seatOf(pid)?.takeIf { (seat, member) -> seat == member }?.second

    /** The seat DID and the root behind [pid]. */
    private fun seatOf(pid: String): Pair<String, String>? {
        val all = seats()
        val seat = GroupCallSecrets.memberOf(secret, pid, all.keys) ?: return null
        return seat to all.getValue(seat)
    }

    /** [pid] is in the room again, a new session of it included. */
    fun arrived(pid: String) {
        synchronized(gone) { gone.remove(pid) }
    }

    /** [pid] left the room: a key of it that is still on its way is not taken. */
    fun departed(pid: String) {
        synchronized(gone) { gone.add(pid) }
    }

    /** The packet that hands [key] to [pid], or null when [pid] is no member's seat or the pair has no session. */
    suspend fun sealed(pid: String, key: ByteArray = pending ?: ownKey): ByteArray? {
        val message = JSONObject().put("t", "key").put("call", callId).put("pid", ownPid).put("i", KEY_INDEX).put("k", Base64.getEncoder().encodeToString(key))
        return packet(pid, message)
    }

    /** The packet that asks [pid] for its key. */
    suspend fun needOf(pid: String): ByteArray? = packet(pid, JSONObject().put("t", "need").put("call", callId).put("pid", ownPid).put("i", KEY_INDEX))

    /** A packet of nothing for [pid], the size of every other. */
    fun cover(pid: String): ByteArray = GroupCallEnvelope.cover(dcKey, ownPid, pid)

    /**
     * Our key moves one step on its ratchet, so that the newcomers who are sent it and the others, who follow by ratchet within the
     * window, hold the same key. During a rotation's key switch it does not move: the pending key goes instead.
     */
    fun ratchet() {
        if (pending == null) frameKeys.ratchet(ownPid, KEY_INDEX)?.let { ownKey = it }
    }

    /** The pids among [present] that belong to the seats whose DIDs are in [gone]. */
    fun pidsOf(gone: Set<String>, present: Collection<String>): List<String> = present.filter { GroupCallSecrets.memberOf(secret, it, gone) != null }

    /** A new own key for the participants that stay; the old one stays in [ownKey] until [apply]. */
    fun rotate(): ByteArray = newKey().also { pending = it }

    /** The rotated key becomes ours for sending. */
    fun apply() {
        pending?.let { ownKey = it }
        pending = null
    }

    /** Opens [packet] from [pid]; a key is set for [pid]'s frames, and the outcome says what the caller does next. */
    suspend fun receive(pid: String, packet: ByteArray): Result {
        if (synchronized(gone) { pid in gone }) return Result.Dropped
        val (seat, member) = seatOf(pid) ?: return Result.Dropped
        val body = GroupCallEnvelope.open(dcKey, pid, ownPid, packet)?.takeIf { it.isNotEmpty() } ?: return Result.Dropped

        // Checked where the pair session is stored, so a message for another call, pseudonym or root leaves nothing behind
        fun ofThisSeat(plain: ByteArray): JSONObject? = JsonText.objectOf(String(plain, Charsets.UTF_8))?.takeIf {
            it.optString("call") == callId && it.optString("pid") == pid && (seat == member || it.optString("root") == member)
        }
        val plain = cipher.open(ourDid, seat, body) { ofThisSeat(it) != null } ?: return Result.Dropped
        val message = ofThisSeat(plain) ?: return Result.Dropped
        return when (message.optString("t")) {
            "key" -> {
                val index = message.optInt("i", -1)
                val key = try {
                    Base64.getDecoder().decode(message.optString("k"))
                } catch (e: IllegalArgumentException) {
                    return Result.Dropped
                }
                if (index != KEY_INDEX || key.size != KEY_BYTES) return Result.Dropped
                frameKeys.setKey(pid, key, KEY_INDEX)
                Result.Proven(pid, member, seat)
            }
            "need" -> Result.Needed(pid, member, seat)
            else -> Result.Dropped
        }
    }

    private suspend fun packet(pid: String, message: JSONObject): ByteArray? {
        val seat = seatOf(pid)?.first ?: return null
        if (ourDid != ourRoot) message.put("root", ourRoot)
        val body = cipher.seal(ourDid, seat, message.toString().toByteArray(Charsets.UTF_8)) ?: return null
        return GroupCallEnvelope.seal(dcKey, ownPid, pid, body)
    }

    private fun newKey(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

    companion object {
        const val KEY_BYTES = GroupCallRules.SECRET_BYTES
        const val KEY_INDEX = 0

        /** A rotated key is applied to our own frames this long after it was sent, so the receivers hold it first. */
        const val SENDER_DELAY_MS = 250L
    }
}
