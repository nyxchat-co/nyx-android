package com.nyx.nyxchat.data.gcall

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The outer layer of every message on a call's data channel (`docs/protocols/group-calls.md`, "Keys"): one fixed size, sealed under
 * a key every holder of the call secret has, so the relay sees neither what a message is nor which pairs have a session.
 *
 * `packet = nonce(12) ‖ AES-256-GCM(dcKey, nonce, aad, block)` is [PACKET_BYTES] long, with `block = u16be(len) ‖ body ‖ zeros` and
 * `aad = INFO ‖ sender pid ‖ recipient pid`, so a packet replayed to another pid does not open. A cover packet has an empty body.
 */
internal object GroupCallEnvelope {
    const val INFO = "navia/gcall-dc/1"
    const val PACKET_BYTES = 2048
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val LENGTH_BYTES = 2
    private const val BLOCK_BYTES = PACKET_BYTES - NONCE_BYTES - TAG_BITS / 8

    /** The most a body can hold. */
    const val MAX_BODY_BYTES = BLOCK_BYTES - LENGTH_BYTES

    private val random = SecureRandom()

    /** The packet that carries [body] from [senderPid] to [recipientPid]; null when [body] does not fit. */
    fun seal(dcKey: ByteArray, senderPid: String, recipientPid: String, body: ByteArray, nonce: ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)): ByteArray? {
        if (body.size > MAX_BODY_BYTES) return null
        val block = ByteBuffer.allocate(BLOCK_BYTES).putShort(body.size.toShort()).put(body).array()
        return nonce + cipher(Cipher.ENCRYPT_MODE, dcKey, nonce, senderPid, recipientPid).doFinal(block)
    }

    fun cover(dcKey: ByteArray, senderPid: String, recipientPid: String): ByteArray = seal(dcKey, senderPid, recipientPid, ByteArray(0))!!

    /** The body of [packet], empty for a cover; null for a packet of another size, one that does not open, or one whose length is out of range. */
    fun open(dcKey: ByteArray, senderPid: String, recipientPid: String, packet: ByteArray): ByteArray? {
        if (packet.size != PACKET_BYTES) return null
        val block = try {
            cipher(Cipher.DECRYPT_MODE, dcKey, packet.copyOfRange(0, NONCE_BYTES), senderPid, recipientPid).doFinal(packet, NONCE_BYTES, PACKET_BYTES - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            return null
        }
        val length = ((block[0].toInt() and 0xff) shl 8) or (block[1].toInt() and 0xff)
        if (length > MAX_BODY_BYTES) return null
        return block.copyOfRange(LENGTH_BYTES, LENGTH_BYTES + length)
    }

    private fun cipher(mode: Int, dcKey: ByteArray, nonce: ByteArray, senderPid: String, recipientPid: String): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(dcKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        updateAAD((INFO + senderPid + recipientPid).toByteArray(Charsets.US_ASCII))
    }
}
