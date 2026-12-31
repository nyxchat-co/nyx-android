package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.domain.call.DismissToken
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.utils.memberNames
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64

/**
 * The data of a wake (`docs/protocols/push.md`, "The push"), as far as it can be read without a key: the
 * envelope `{"v": "1", "p": …}`, which FCM carries as its data map and a UnifiedPush message as its
 * JSON body ([dataOf]), and the 18-byte plaintext once `p` has opened under a device
 * push key ([DevicePushKeys.open]).
 *
 * `p` is base64url without padding of `nonce (12 bytes) ‖ AES-256-GCM ciphertext (18 bytes) ‖ tag
 * (16 bytes)`: always 46 bytes, so always 62 characters, sealed under the registration's device
 * push key with the AAD `nyx-push/1`. The plaintext is `format` (`0x01`) ‖ `kinds` ‖
 * the ring id (8 bytes, zero in a wake that names no ring) ‖ the dismiss secret (8 bytes, zero in every wake but a ring that takes a
 * dismiss, [dismissTokenOf]).
 *
 * `kinds` is a bitmask: `0x01` chat, `0x08` connection. `0x02` (whistle) counts as an
 * unknown bit, so a wake that names it reads like any other wake whose kinds the app does not know.
 * `0x04` is the ring: [carriesRing] reads it, and [kindsOf] leaves it out, so a ring alone names no kind.
 * `0x10` is the end of a ring that was woken: [cancels] reads it, [kindsOf] leaves it out, and the kinds beside it are the ones the caller's wakes already named. A whistle has no push: its account is never registered with the mediator, so nothing
 * wakes the app for it; its replies are fetched over Tor while the app is open.
 *
 * Pure: no key, no file, no platform call.
 */
internal object WakePayload {
    /** The AAD every `p` is sealed with. */
    val AAD: ByteArray = "nyx-push/1".toByteArray(Charsets.US_ASCII)

    private const val VERSION = "1"
    private const val FIELD_VERSION = "v"
    private const val FIELD_PAYLOAD = "p"

    /** The wake's JSON is 78 bytes; anything past this is not one. */
    private const val MAX_BODY_LENGTH = 256

    private const val ENCODED_LENGTH = 62
    private const val SEALED_LENGTH = 46
    private const val NONCE_LENGTH = 12
    private const val PLAINTEXT_LENGTH = 18
    private const val FORMAT: Byte = 0x01
    private const val RING_BIT = 0x04
    private const val CANCEL_BIT = 0x10
    private const val RING_ID_FROM = 2
    private const val RING_ID_LENGTH = 8
    private const val SECRET_FROM = RING_ID_FROM + RING_ID_LENGTH

    /** The kind of each bit this app reads, in the order their notifications are posted. */
    private val KIND_BITS = linkedMapOf(
        0x01 to NotificationKind.CHAT,
        0x08 to NotificationKind.CONNECTION,
    )
    private val KNOWN_BITS = KIND_BITS.keys.fold(0) { bits, bit -> bits or bit }

    private val BASE64URL = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'

    /** What the data of one FCM message holds, read without a key. */
    sealed interface Envelope {
        /** Not a wake this app reads: no `v`, or a `v` other than `"1"`. The app ignores it. */
        data object NotAWake : Envelope

        /** A version 1 wake whose `p` is missing or not 46 bytes of base64url: it opens under no key. */
        data object Damaged : Envelope

        /** A version 1 wake with a well-formed `p`, split into its nonce and its ciphertext with the tag. */
        class Sealed(
            val nonce: ByteArray,
            val ciphertext: ByteArray,
        ) : Envelope {
            override fun toString(): String = "Sealed"
        }
    }

    /**
     * The members of [content], the body of a decrypted UnifiedPush message, as the data map FCM
     * would carry them: a JSON object of at most [MAX_BODY_LENGTH] bytes, whose string members are
     * kept and every other one skipped. Null for anything that is not such an object. Never throws,
     * and neither the body nor a member reaches a message.
     */
    fun dataOf(content: ByteArray): Map<String, String>? {
        if (content.isEmpty() || content.size > MAX_BODY_LENGTH) return null
        val json = try {
            JSONObject(String(content, Charsets.UTF_8))
        } catch (e: JSONException) {
            return null
        }
        return json.memberNames().mapNotNull { key -> (json.opt(key) as? String)?.let { key to it } }.toMap()
    }

    /** The envelope [data] holds. Never throws. */
    fun envelopeOf(data: Map<String, String>): Envelope {
        if (data[FIELD_VERSION] != VERSION) return Envelope.NotAWake
        val encoded = data[FIELD_PAYLOAD] ?: return Envelope.Damaged
        if (encoded.length != ENCODED_LENGTH || encoded.any { it !in BASE64URL }) return Envelope.Damaged
        val bytes = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            return Envelope.Damaged
        }
        if (bytes.size != SEALED_LENGTH) return Envelope.Damaged
        return Envelope.Sealed(nonce = bytes.copyOfRange(0, NONCE_LENGTH), ciphertext = bytes.copyOfRange(NONCE_LENGTH, SEALED_LENGTH))
    }

    /** True when [plaintext] carries the ring bit (`0x04`): a call offer is waiting (`docs/protocols/calls.md`, "Mediator control plane"). */
    fun carriesRing(plaintext: ByteArray): Boolean = plaintext.size == PLAINTEXT_LENGTH && plaintext[0] == FORMAT && (plaintext[1].toInt() and RING_BIT) != 0

    /** True when [plaintext] carries the cancel bit (`0x10`): the ring [ringIdOf] names has ended. */
    fun cancels(plaintext: ByteArray): Boolean = plaintext.size == PLAINTEXT_LENGTH && plaintext[0] == FORMAT && (plaintext[1].toInt() and CANCEL_BIT) != 0

    /** The id of the ring [plaintext] rings or cancels: bytes 2 to 9, big-endian. */
    fun ringIdOf(plaintext: ByteArray): Long = ByteBuffer.wrap(plaintext, RING_ID_FROM, RING_ID_LENGTH).long

    /**
     * What dismisses the ring [plaintext] rings, its ring id and the secret behind it, or null for a wake that rings nothing and for a
     * secret of zeros, which says the ring takes no dismiss.
     */
    fun dismissTokenOf(plaintext: ByteArray): DismissToken? {
        if (!carriesRing(plaintext) || (SECRET_FROM until PLAINTEXT_LENGTH).all { plaintext[it] == 0.toByte() }) return null
        return DismissToken(plaintext.copyOfRange(RING_ID_FROM, PLAINTEXT_LENGTH))
    }

    /**
     * The kinds [plaintext] announces, in the order their notifications are posted, or null when the
     * app cannot read it: not 18 bytes, a format other than `0x01`, no kind, or a bit it does not
     * know.
     */
    fun kindsOf(plaintext: ByteArray): Set<NotificationKind>? {
        if (plaintext.size != PLAINTEXT_LENGTH || plaintext[0] != FORMAT) return null
        val bits = (plaintext[1].toInt() and 0xff) and (RING_BIT or CANCEL_BIT).inv()
        if (bits == 0 || bits and KNOWN_BITS.inv() != 0) return null
        return KIND_BITS.filterKeys { bit -> bits and bit != 0 }.values.toCollection(LinkedHashSet())
    }
}
