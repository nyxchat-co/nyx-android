package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import java.security.SecureRandom

/**
 * The recognition tags of a code's owner: one tag for each kept chat of the owner, mixed with random
 * ones up to exactly [COUNT], so the set tells neither how many contacts the owner has nor whether
 * it has any. A tag is [ContactFingerprint.knownTag]; only the other end of the chat the tag was
 * made for can tell it from a random one.
 */
class KnownTags private constructor(private val tags: Set<List<Byte>>) {

    /** Whether [tag] is one of them, compared by bytes. */
    fun contains(tag: ByteArray): Boolean = tag.asList() in tags

    // The tags are what the owner's chats look like
    override fun toString(): String = "KnownTags"

    companion object {
        /** The tags of a set, always. */
        const val COUNT = 512

        /** The bytes of a set: [COUNT] tags of [ContactFingerprint.TAG_BYTES] bytes, one after the other. */
        const val BYTE_COUNT = COUNT * ContactFingerprint.TAG_BYTES

        /** The set [bytes] holds, or null when it is not exactly [BYTE_COUNT] bytes. */
        fun of(bytes: ByteArray): KnownTags? {
            if (bytes.size != BYTE_COUNT) return null
            return KnownTags(bytes.asList().chunked(ContactFingerprint.TAG_BYTES).toSet())
        }

        /**
         * The bytes of a set made of [realTags], the most relevant first: the first [COUNT] of them
         * shuffled in with random tags, so a real tag's position says nothing.
         */
        fun build(realTags: List<ByteArray>, random: SecureRandom = SecureRandom()): ByteArray {
            val kept = realTags.take(COUNT)
            val all = ArrayList<ByteArray>(COUNT)
            all += kept
            repeat(COUNT - kept.size) { all += ByteArray(ContactFingerprint.TAG_BYTES).also(random::nextBytes) }
            all.shuffle(random)
            return all.fold(ByteArray(0)) { bytes, tag -> bytes + tag }
        }
    }
}

/**
 * The members the invite handshake carries for contact verification
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet", "Contact verification"):
 * `shown`, `pair` and, for a word code, `known` on the INVITE-ACCEPT. They are read leniently: a
 * member that cannot be read is absent, and the handshake goes on as it does without it.
 */
object InviteVerificationCodec {

    const val FIELD_KNOWN = "known"
    const val FIELD_SHOWN = "shown"
    const val FIELD_PAIR = "pair"

    /** Whether an INVITE-ACCEPT [body] says `"shown": true`: only the boolean true counts. */
    fun parseShown(body: JSONObject?): Boolean = body?.opt(FIELD_SHOWN) == true

    /** The pair secret an INVITE-ACCEPT [body] carries: canonical unpadded base64url of exactly [ContactFingerprint.PAIR_SECRET_BYTES] bytes, else null. */
    fun parsePair(body: JSONObject?): ByteArray? = (body?.opt(FIELD_PAIR) as? String)?.let { Base64Url.decode(it, ContactFingerprint.PAIR_SECRET_BYTES) }

    /** The recognition tags an INVITE-ACCEPT [body] carries: canonical unpadded base64url of exactly [KnownTags.BYTE_COUNT] bytes, else null. */
    fun parseKnown(body: JSONObject?): KnownTags? = (body?.opt(FIELD_KNOWN) as? String)?.let { Base64Url.decode(it, KnownTags.BYTE_COUNT) }?.let(KnownTags::of)
}
