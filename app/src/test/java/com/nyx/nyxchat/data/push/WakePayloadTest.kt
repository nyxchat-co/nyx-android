package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.domain.notification.model.NotificationKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * Pins the wake payload of `docs/protocols/push.md`, "The push" against fixed vectors: the envelope
 * `{v, p}`, the 46 sealed bytes under a device push key with the AAD `nyx-push/1`, and the 18-byte
 * plaintext `format ‖ kinds ‖ 16 bytes of padding`.
 *
 * The vectors were computed outside this code base, with Apple CryptoKit's AES-GCM, from the
 * design's shape: the device push key is the bytes 0x00 to 0x1f and the nonce the bytes 0x00 to
 * 0x0b, the convention of mediator's `push/keys.rs` vectors. The mediator seals no wake payload
 * yet (its wake engine is step 5), so these are the vectors its sealing has to reproduce.
 *
 * A ring (`0x04`) is not a kind this app reads while calls are not built: it reads like any other
 * bit it does not know.
 */
class WakePayloadTest {

    private val keystore = JcaPushKeystore().apply { importDeviceKey(DevicePushKeySlot.A.alias, VECTOR_KEY) }
    private val keys = DevicePushKeys(keystore)

    // the vectors

    @Test
    fun `should read the chat vector as chat`() {
        assertEquals(setOf(NotificationKind.CHAT), kindsOf(CHAT))
    }

    @Test
    fun `should not read a whistle wake, since a whistle has no push`() {
        assertNull(kindsOf(WHISTLE))
        assertNull(kindsOf(ALL_THREE))
    }

    @Test
    fun `should read the connection vector as connection`() {
        assertEquals(setOf(NotificationKind.CONNECTION), kindsOf(CONNECTION))
    }

    @Test
    fun `should read a coalesced wake as every kind it names, in a fixed order`() {
        val chatAndConnection = Base64.getUrlEncoder().withoutPadding().encodeToString(
            JcaPushKeystore.sealWith(VECTOR_KEY, VECTOR_NONCE, byteArrayOf(0x01, 0x09) + ByteArray(16)),
        )

        assertEquals(listOf(NotificationKind.CHAT, NotificationKind.CONNECTION), kindsOf(chatAndConnection)!!.toList())
    }

    @Test
    fun `should ignore the padding`() {
        assertEquals(setOf(NotificationKind.CHAT), kindsOf(CHAT_NONZERO_PADDING))
    }

    @Test
    fun `should not read a ring, a bare cancel, zero kinds, an unknown bit or an unknown format`() {
        listOf(RING, CANCEL, ZERO_KINDS, UNKNOWN_FORMAT).forEach { vector ->
            assertNull(vector, kindsOf(vector))
        }
        // A bit no kind uses
        assertNull(WakePayload.kindsOf(byteArrayOf(0x01, 0x20) + ByteArray(16)))
    }

    @Test
    fun `should see the ring bit in the ring vector and in no other`() {
        fun carries(vector: String) = WakePayload.carriesRing(keys.open(DevicePushKeySlot.A, sealed(vector))!!)

        assertEquals(true, carries(RING))
        listOf(CHAT, CONNECTION, ZERO_KINDS).forEach { assertEquals(false, carries(it)) }
    }

    @Test
    fun `should read the ring id and the cancel bit of the ring and cancel vectors`() {
        // (vector, rings, cancels, kinds)
        val table = listOf(
            listOf(RING_WITH_ID, true, false, null),
            listOf(CANCEL, false, true, null),
            listOf(CANCEL_AFTER_CHAT, false, true, setOf(NotificationKind.CHAT)),
            listOf(CANCEL_AFTER_CHAT_AND_CONNECTION, false, true, setOf(NotificationKind.CHAT, NotificationKind.CONNECTION)),
            listOf(CHAT, false, false, setOf(NotificationKind.CHAT)),
        )

        table.forEach { (vector, rings, cancels, kinds) ->
            val plaintext = keys.open(DevicePushKeySlot.A, sealed(vector as String))!!
            assertEquals(vector, rings, WakePayload.carriesRing(plaintext))
            assertEquals(vector, cancels, WakePayload.cancels(plaintext))
            assertEquals(vector, kinds, WakePayload.kindsOf(plaintext))
        }
    }

    @Test
    fun `should read the ring id of a ring and a cancel and zero in a message wake`() {
        fun idOf(vector: String) = WakePayload.ringIdOf(keys.open(DevicePushKeySlot.A, sealed(vector))!!)

        assertEquals(RING_ID, idOf(RING_WITH_ID))
        assertEquals(RING_ID, idOf(CANCEL))
        assertEquals(0L, idOf(CHAT))
    }

    @Test
    fun `should open each vector to the plaintext it was sealed from`() {
        val plaintext = keys.open(DevicePushKeySlot.A, sealed(CHAT))

        assertArrayEquals(byteArrayOf(0x01, 0x01) + ByteArray(16), plaintext)
    }

    @Test
    fun `should give every vector the constant size of 62 characters`() {
        listOf(CHAT, WHISTLE, CONNECTION, ALL_THREE, RING, ZERO_KINDS, UNKNOWN_FORMAT, CHAT_NONZERO_PADDING, RING_WITH_ID, CANCEL, CANCEL_AFTER_CHAT, CANCEL_AFTER_CHAT_AND_CONNECTION).forEach { vector ->
            assertEquals(62, vector.length)
            assertEquals(46, Base64.getUrlDecoder().decode(vector).size)
        }
    }

    @Test
    fun `should match a sealing done here with the same key and nonce`() {
        // Given - the JVM's own AES-GCM, with the vectors' key and nonce
        val local = JcaPushKeystore.sealWith(VECTOR_KEY, VECTOR_NONCE, byteArrayOf(0x01, 0x08) + ByteArray(16))

        // Then - byte for byte the vector, so both implementations seal alike
        assertEquals(CONNECTION, Base64.getUrlEncoder().withoutPadding().encodeToString(local))
    }

    // what does not open

    @Test
    fun `should open nothing sealed under another AAD`() {
        assertNull(keys.open(DevicePushKeySlot.A, sealed(OTHER_AAD)))
    }

    @Test
    fun `should open nothing sealed under another key`() {
        assertNull(keys.open(DevicePushKeySlot.A, sealed(OTHER_KEY)))
    }

    @Test
    fun `should open nothing with a flipped bit`() {
        val bytes = Base64.getUrlDecoder().decode(CHAT).also { it[20] = (it[20].toInt() xor 0x01).toByte() }

        val envelope = WakePayload.envelopeOf(wake(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)))

        assertNull(keys.open(DevicePushKeySlot.A, envelope as WakePayload.Envelope.Sealed))
    }

    @Test
    fun `should open under the other slot when the current one holds another key`() {
        // Given - the vector key sits in A, and B is current with a key of its own
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, ByteArray(32) { 0x55 })

        // Then - B first, then A
        assertEquals(setOf(NotificationKind.CHAT), keys.open(DevicePushKeySlot.B, sealed(CHAT))?.let(WakePayload::kindsOf))
    }

    @Test
    fun `should try both slots when no key is current`() {
        // Given - the vector key moved to B, with nothing current
        keystore.deleteDeviceKey(DevicePushKeySlot.A.alias)
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, VECTOR_KEY)

        // Then
        assertEquals(setOf(NotificationKind.CHAT), keys.open(null, sealed(CHAT))?.let(WakePayload::kindsOf))
    }

    @Test
    fun `should open nothing once both slots are deleted`() {
        keys.deleteAll()

        assertNull(keys.open(DevicePushKeySlot.A, sealed(CHAT)))
        assertEquals(listOf(DevicePushKeySlot.A.alias, DevicePushKeySlot.B.alias), keystore.deletions)
    }

    // the envelope

    @Test
    fun `should read a version 1 envelope with a well-formed p as sealed`() {
        val envelope = WakePayload.envelopeOf(wake(CHAT))

        assertTrue(envelope is WakePayload.Envelope.Sealed)
        assertArrayEquals(VECTOR_NONCE, (envelope as WakePayload.Envelope.Sealed).nonce)
        assertEquals(34, envelope.ciphertext.size)
    }

    @Test
    fun `should ignore a message of another version or with no version`() {
        assertSame(WakePayload.Envelope.NotAWake, WakePayload.envelopeOf(mapOf("v" to "2", "p" to CHAT)))
        assertSame(WakePayload.Envelope.NotAWake, WakePayload.envelopeOf(mapOf("p" to CHAT)))
        assertSame(WakePayload.Envelope.NotAWake, WakePayload.envelopeOf(emptyMap()))
    }

    @Test
    fun `should read a version 1 envelope whose p is missing or malformed as damaged`() {
        listOf(
            mapOf("v" to "1"),
            wake(""),
            wake(CHAT.dropLast(1)),
            wake(CHAT + "A"),
            wake(CHAT.dropLast(2) + "=="),
            wake(CHAT.replace('-', '+')),
            wake("!".repeat(62)),
        ).forEach { data ->
            assertSame(data.toString(), WakePayload.Envelope.Damaged, WakePayload.envelopeOf(data))
        }
    }

    @Test
    fun `should keep the sealed bytes out of its string form`() {
        val envelope = WakePayload.envelopeOf(wake(CHAT))

        assertEquals("Sealed", envelope.toString())
    }

    @Test
    fun `should give the dismiss token of a ring with a secret, the ring id and the secret, and of nothing else`() {
        val ringId = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val secret = byteArrayOf(11, 12, 13, 14, 15, 16, 17, 18)
        fun plaintext(kinds: Int, secretBytes: ByteArray = secret, format: Int = 0x01) = byteArrayOf(format.toByte(), kinds.toByte()) + ringId + secretBytes

        assertArrayEquals(ringId + secret, WakePayload.dismissTokenOf(plaintext(0x04))?.bytes)
        assertArrayEquals(ringId + secret, WakePayload.dismissTokenOf(plaintext(0x05))?.bytes)
        listOf(
            "a secret of zeros" to plaintext(0x04, ByteArray(8)),
            "a message wake" to plaintext(0x01),
            "a cancel wake" to plaintext(0x10),
            "another format" to plaintext(0x04, format = 0x02),
            "a short plaintext" to plaintext(0x04).copyOf(17),
        ).forEach { (case, bytes) -> assertNull(case, WakePayload.dismissTokenOf(bytes)) }
    }

    @Test
    fun `should read only an 18-byte plaintext`() {
        assertNull(WakePayload.kindsOf(byteArrayOf(0x01, 0x01) + ByteArray(15)))
        assertNull(WakePayload.kindsOf(byteArrayOf(0x01, 0x01) + ByteArray(17)))
        assertNull(WakePayload.kindsOf(byteArrayOf(0x01, 0x02) + ByteArray(16)))
    }

    private fun kindsOf(vector: String): Set<NotificationKind>? = keys.open(DevicePushKeySlot.A, sealed(vector))?.let(WakePayload::kindsOf)

    private fun sealed(vector: String): WakePayload.Envelope.Sealed = WakePayload.envelopeOf(wake(vector)) as WakePayload.Envelope.Sealed

    private fun wake(p: String) = mapOf("v" to "1", "p" to p)

    private companion object {
        /** The device push key of the vectors: the bytes 0x00 to 0x1f. */
        val VECTOR_KEY = ByteArray(32) { it.toByte() }

        /** The nonce of the vectors: the bytes 0x00 to 0x0b. */
        val VECTOR_NONCE = ByteArray(12) { it.toByte() }

        // `p` for format 0x01, the kinds byte named, and 16 zero bytes of padding.
        const val CHAT = "AAECAwQFBgcICQoLRgPWG8XlwhuNQZeLsel4bYPWRk182N0t4QwlbdU3NFnI-w"
        const val WHISTLE = "AAECAwQFBgcICQoLRgDWG8XlwhuNQZeLsel4bYPWUYXYjXbnlC8v0jokWOevcw"
        const val CONNECTION = "AAECAwQFBgcICQoLRgrWG8XlwhuNQZeLsel4bYPWITYBcI5aquUQUlhPM2L-Qw"

        /** Kinds 0x0b: chat, whistle and connection; the whistle bit is no longer read, so this wake reads as none. */
        const val ALL_THREE = "AAECAwQFBgcICQoLRgnWG8XlwhuNQZeLsel4bYPWNv6lJSWQ38Ya7bdcX9yZyw"

        /** Kinds 0x04: a ring. */
        const val RING = "AAECAwQFBgcICQoLRgbWG8XlwhuNQZeLsel4bYPWfhSQJiFzfmk6reQCgZtgYw"

        /** Kinds 0x00. */
        const val ZERO_KINDS = "AAECAwQFBgcICQoLRgLWG8XlwhuNQZeLsel4bYPW9Qrg67uUMhLc-I_GEDPqfA"

        /** Format 0x02 with kinds 0x01. */
        const val UNKNOWN_FORMAT = "AAECAwQFBgcICQoLRQPWG8XlwhuNQZeLsel4bYPW8OkpcxdYwgaagsZbij5A5A"

        /** Kinds 0x01 with every padding byte 0xff. */
        const val CHAT_NONZERO_PADDING = "AAECAwQFBgcICQoLRgMp5DoaPeRyvmh0ThaHknwprZ00iSzJwRa_YNj--2vdyQ"

        /** The ring id of the vectors the mediator's payload tests share: a0 to a7. */
        val RING_ID = 0xa0a1a2a3a4a5a6a7uL.toLong()

        // The vectors the mediator's payload tests share, each with that ring id.
        const val RING_WITH_ID = "AAECAwQFBgcICQoLRgZ2umdGZr4r5peLsel4bYPWOCbQPEdUOC8St5iKw26whw"
        const val CANCEL = "AAECAwQFBgcICQoLRhJ2umdGZr4r5peLsel4bYPW2UFjx7YuRbttt1xcFGQS5w"
        const val CANCEL_AFTER_CHAT = "AAECAwQFBgcICQoLRhN2umdGZr4r5peLsel4bYPWagb_9NCXlqWUIgatMA4wYA"
        const val CANCEL_AFTER_CHAT_AND_CONNECTION = "AAECAwQFBgcICQoLRht2umdGZr4r5peLsel4bYPWvjoeb-VZDlJYiNEkE18kXw"

        /** The chat plaintext sealed with the AAD `nyx-push/2`. */
        const val OTHER_AAD = "AAECAwQFBgcICQoLRgPWG8XlwhuNQZeLsel4bYPWaKkoZnaUykkZOzpe5MUVSg"

        /** The chat plaintext sealed under the key 0x20 to 0x3f. */
        const val OTHER_KEY = "AAECAwQFBgcICQoLXVNdp0o16-y8-cnGJnNePBNwW7ldP529YpBGsV8fQOmV4A"
    }
}
