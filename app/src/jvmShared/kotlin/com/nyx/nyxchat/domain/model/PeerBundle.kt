package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import java.security.MessageDigest

/**
 * What a peer publishes for a first session: the identity key of the account behind one of its
 * DIDs, a fresh one-time X25519 key (32 bytes each), the paired one-time ML-KEM-768 encapsulation
 * key (1184 bytes) and the capability byte it was published with. The one-time keys are used once:
 * the party that made them deletes them when the inbound session is created.
 *
 * It travels with the DID it belongs to: in a group invite, a whistle accept, a thread rebind or an
 * `init` frame, as the `rk` object [encoded] writes. A QR code or link carries [InviteKeys] instead,
 * and the key itself comes from the mediator. It never reaches the mediator in the clear except as
 * that one public ML-KEM key.
 *
 * There is no bundle without a [kem]: [decode] refuses one, so no session can start classically.
 */
class PeerBundle(val ik: ByteArray, val otk: ByteArray, val kem: ByteArray, val caps: Int) {

    init {
        require(ik.size == KEY_BYTES && otk.size == KEY_BYTES) { "A bundle holds two $KEY_BYTES-byte keys" }
        require(kem.size == KEM_BYTES) { "A bundle holds a $KEM_BYTES-byte ML-KEM key" }
        require(caps in 0..MAX_CAPS) { "Capabilities are one byte" }
    }

    fun encodedIk(): String = Base64Url.encode(ik)

    fun encodedOtk(): String = Base64Url.encode(otk)

    /** The `rk` object of every frame that carries a whole bundle. */
    fun encoded(): JSONObject = JSONObject()
        .put(FIELD_IK, encodedIk())
        .put(FIELD_OTK, encodedOtk())
        .put(FIELD_KEM, Base64Url.encode(kem))
        .put(FIELD_CAPS, caps)

    /** What a QR code or link carries of this bundle: the keys but for [kem], whose fingerprint stands in. */
    fun inviteKeys(): InviteKeys = InviteKeys(ik, otk, caps, kemHash(kem))

    /** No key bytes: a log line or a failed assertion must not print them. */
    override fun toString(): String = "PeerBundle([REDACTED])"

    override fun equals(other: Any?): Boolean = other is PeerBundle &&
        ik.contentEquals(other.ik) &&
        otk.contentEquals(other.otk) &&
        kem.contentEquals(other.kem) &&
        caps == other.caps

    override fun hashCode(): Int = 31 * (31 * (31 * ik.contentHashCode() + otk.contentHashCode()) + kem.contentHashCode()) + caps

    companion object {
        const val KEY_BYTES = 32
        const val KEM_BYTES = 1184
        const val MAX_CAPS = 255

        const val FIELD_IK = "ik"
        const val FIELD_OTK = "otk"
        const val FIELD_KEM = "kem"
        const val FIELD_CAPS = "caps"

        /**
         * The bundle an `rk` object holds, or null when [rk] is missing, lacks `kem` (a version-1
         * bundle), or has a member that is not what it should be: three canonical unpadded base64url
         * keys of 32, 32 and 1184 bytes and an integer `caps` from 0 to 255.
         */
        fun decode(rk: JSONObject?): PeerBundle? {
            if (rk == null) return null
            val ik = Base64Url.decode(rk.optString(FIELD_IK), KEY_BYTES) ?: return null
            val otk = Base64Url.decode(rk.optString(FIELD_OTK), KEY_BYTES) ?: return null
            val kem = Base64Url.decode(rk.optString(FIELD_KEM), KEM_BYTES) ?: return null
            val caps = capsOf(rk) ?: return null
            return PeerBundle(ik, otk, kem, caps)
        }

        /**
         * `caps` as a JSON integer from 0 to 255, or null for anything else: a string, a fraction (`1.0`
         * included), a boolean, a number out of range. A parser that reads `0x10` or `010` as an
         * integer before this sees it cannot be told apart from `16` and `8` here.
         */
        internal fun capsOf(rk: JSONObject): Int? {
            val value = rk.opt(FIELD_CAPS)
            if (value !is Int && value !is Long) return null
            return (value as Number).toLong().takeIf { it in 0..MAX_CAPS }?.toInt()
        }

        internal fun kemHash(kem: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(kem)
    }
}

/**
 * What a QR code or invite link holds of the inviter's bundle: `{ik, otk, caps, kh}`. The ML-KEM
 * key is too long for a code, so the scanner fetches it from the mediator and [bundleWith] accepts
 * it only when its SHA-256 is [kh].
 */
class InviteKeys(val ik: ByteArray, val otk: ByteArray, val caps: Int, val kh: ByteArray) {

    init {
        require(ik.size == PeerBundle.KEY_BYTES && otk.size == PeerBundle.KEY_BYTES && kh.size == PeerBundle.KEY_BYTES) { "Invite keys are 32 bytes each" }
        require(caps in 0..PeerBundle.MAX_CAPS) { "Capabilities are one byte" }
    }

    /** The `rk` object of a QR code or link. */
    fun encoded(): JSONObject = JSONObject()
        .put(PeerBundle.FIELD_IK, Base64Url.encode(ik))
        .put(PeerBundle.FIELD_OTK, Base64Url.encode(otk))
        .put(PeerBundle.FIELD_CAPS, caps)
        .put(FIELD_KH, Base64Url.encode(kh))

    /** The whole bundle when [kem] is the key [kh] names, else null. */
    fun bundleWith(kem: ByteArray?): PeerBundle? {
        if (kem == null || kem.size != PeerBundle.KEM_BYTES) return null
        if (!MessageDigest.isEqual(PeerBundle.kemHash(kem), kh)) return null
        return PeerBundle(ik, otk, kem, caps)
    }

    override fun toString(): String = "InviteKeys([REDACTED])"

    override fun equals(other: Any?): Boolean = other is InviteKeys &&
        ik.contentEquals(other.ik) &&
        otk.contentEquals(other.otk) &&
        caps == other.caps &&
        kh.contentEquals(other.kh)

    override fun hashCode(): Int = 31 * (31 * (31 * ik.contentHashCode() + otk.contentHashCode()) + caps) + kh.contentHashCode()

    companion object {
        const val FIELD_KH = "kh"

        /** The keys an `rk` object of a code holds, or null for anything else, a full bundle included. */
        fun decode(rk: JSONObject?): InviteKeys? {
            // A code never carries the key itself; an object with both is not one a peer of ours writes
            if (rk == null || rk.has(PeerBundle.FIELD_KEM)) return null
            val ik = Base64Url.decode(rk.optString(PeerBundle.FIELD_IK), PeerBundle.KEY_BYTES) ?: return null
            val otk = Base64Url.decode(rk.optString(PeerBundle.FIELD_OTK), PeerBundle.KEY_BYTES) ?: return null
            val kh = Base64Url.decode(rk.optString(FIELD_KH), PeerBundle.KEY_BYTES) ?: return null
            val caps = PeerBundle.capsOf(rk) ?: return null
            return InviteKeys(ik, otk, caps, kh)
        }
    }
}
