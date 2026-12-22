package com.nyx.nyxchat.data.gcall

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The outer layer of the data channel against the packet in `docs/protocols/group-calls-vectors.json`, which the iOS app checks too. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallEnvelopeTest {
    private val vector = JSONObject(File("../docs/protocols/group-calls-vectors.json").readText()).getJSONObject("data_channel")
    private val key = GroupCallSecrets.unhex(vector.getString("dc_key_hex"))!!
    private val sender = vector.getString("sender_pid")
    private val recipient = vector.getString("recipient_pid")
    private val body = GroupCallSecrets.unhex(vector.getString("body_hex"))!!
    private val packet = GroupCallSecrets.unhex(vector.getString("packet_hex"))!!

    @Test
    fun `a body, a fixed nonce and the pids make the packet of the vector, and it opens to the body`() {
        val sealed = GroupCallEnvelope.seal(key, sender, recipient, body, GroupCallSecrets.unhex(vector.getString("nonce_hex"))!!)

        assertArrayEquals(packet, sealed)
        assertArrayEquals(body, GroupCallEnvelope.open(key, sender, recipient, packet))
    }

    @Test
    fun `a body of any length up to the limit gives a packet of 2048 bytes, and a longer one gives none`() {
        listOf(0, 1, 300, 1_500, GroupCallEnvelope.MAX_BODY_BYTES).forEach { size ->
            val sealed = GroupCallEnvelope.seal(key, sender, recipient, ByteArray(size) { 9 })!!
            assertEquals("body of $size", GroupCallEnvelope.PACKET_BYTES, sealed.size)
            assertEquals("body of $size", size, GroupCallEnvelope.open(key, sender, recipient, sealed)!!.size)
        }
        assertNull(GroupCallEnvelope.seal(key, sender, recipient, ByteArray(GroupCallEnvelope.MAX_BODY_BYTES + 1)))
    }

    @Test
    fun `a cover opens to an empty body and the same body sealed twice looks different`() {
        val cover = GroupCallEnvelope.cover(key, sender, recipient)

        assertEquals(0, GroupCallEnvelope.open(key, sender, recipient, cover)!!.size)
        assertEquals(false, GroupCallEnvelope.seal(key, sender, recipient, body)!!.contentEquals(GroupCallEnvelope.seal(key, sender, recipient, body)))
    }

    @Test
    fun `a packet does not open for another recipient, another sender, another key, a flipped bit or another size`() {
        val flipped = packet.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        val otherKey = key.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }

        listOf(
            "another recipient" to GroupCallEnvelope.open(key, sender, sender, packet),
            "another sender" to GroupCallEnvelope.open(key, recipient, recipient, packet),
            "another key" to GroupCallEnvelope.open(otherKey, sender, recipient, packet),
            "a flipped bit" to GroupCallEnvelope.open(key, sender, recipient, flipped),
            "a short packet" to GroupCallEnvelope.open(key, sender, recipient, packet.copyOf(2047)),
            "a long packet" to GroupCallEnvelope.open(key, sender, recipient, packet + 0),
        ).forEach { (why, opened) -> assertNull(why, opened) }
    }
}
