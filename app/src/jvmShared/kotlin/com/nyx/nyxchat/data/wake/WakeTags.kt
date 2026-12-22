package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The tags a mailbox's wake key gives (`docs/protocols/mailboxes.md`, "The wake log"):
 * `HMAC-SHA256(key, "nyx-wake-tag/1" || u32be(day) || u8(n))[0..8]`, with `day` the unix day and `n`
 * in `0..47`. A tag is read as a big-endian [Long] so that a log of thousands of entries is matched
 * with a hash lookup. Platform crypto only: no Navia, so a closed app computes them with no key open.
 */
object WakeTags {
    private const val ALGORITHM = "HmacSHA256"
    private val LABEL = "nyx-wake-tag/1".toByteArray(Charsets.US_ASCII)
    private val SLOT_LABEL = "nyx-wake-slot/1".toByteArray(Charsets.US_ASCII)
    private val PAD_LABEL = "nyx-wake-pad/1".toByteArray(Charsets.US_ASCII)
    const val SLOT_ID_BYTES = 8

    /** The tag of [key] (32 bytes) for [day] and [n]. */
    fun tag(key: ByteArray, day: Long, n: Int): Long {
        require(key.size == KEY_BYTES) { "The wake key is not 32 bytes" }
        require(day in 0..UInt.MAX_VALUE.toLong()) { "The day is out of range" }
        require(n in 0 until AppConstants.Mailbox.TAGS_PER_DAY) { "The tag number is out of range" }
        return tagWith(Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }, day, n)
    }

    /** All the tags of [key] for [day]. */
    fun tagsOf(key: ByteArray, day: Long): LongArray {
        require(key.size == KEY_BYTES) { "The wake key is not 32 bytes" }
        require(day in 0..UInt.MAX_VALUE.toLong()) { "The day is out of range" }
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
        return LongArray(AppConstants.Mailbox.TAGS_PER_DAY) { n -> tagWith(mac, day, n) }
    }

    /** The tags of [key] for [day] as `TAGS_PER_DAY × TAG_BYTES` big-endian bytes. */
    fun dayBytes(key: ByteArray, day: Long): ByteArray {
        val out = ByteBuffer.allocate(AppConstants.Mailbox.TAGS_PER_DAY * AppConstants.Mailbox.TAG_BYTES)
        tagsOf(key, day).forEach(out::putLong)
        return out.array()
    }

    /** The id of the slot of [key]: the first 8 bytes of `HMAC-SHA256(key, "nyx-wake-slot/1")`, base64url without padding. */
    fun slotId(key: ByteArray): String {
        require(key.size == KEY_BYTES) { "The wake key is not 32 bytes" }
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(SLOT_LABEL).copyOf(SLOT_ID_BYTES))
    }

    /**
     * The wake key of the [index]th padding slot: `HMAC-SHA256(seed, "nyx-wake-pad/1" || u32be(index))`.
     * A padding slot then has an id and tags of the same shape as a real one, and the same ones at every rebuild.
     */
    fun padKey(seed: ByteArray, index: Int): ByteArray {
        require(seed.size == KEY_BYTES) { "The padding seed is not 32 bytes" }
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(seed, ALGORITHM)) }
        mac.update(PAD_LABEL)
        mac.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(index).array())
        return mac.doFinal()
    }

    private fun tagWith(mac: Mac, day: Long, n: Int): Long {
        mac.update(LABEL)
        mac.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(day.toInt()).array())
        mac.update(n.toByte())
        return ByteBuffer.wrap(mac.doFinal(), 0, AppConstants.Mailbox.TAG_BYTES).long
    }

    const val KEY_BYTES = 32
}
