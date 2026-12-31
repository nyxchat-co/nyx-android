package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

/** The sender keys of a call (`docs/protocols/group-calls.md`, "Keys"): who may be proven, what a leave changes, what is dropped. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallKeysTest {
    private val secret = ByteArray(32) { it.toByte() }
    private val ourDid = "did:peer:2.us"
    private val bobDid = "did:peer:2.bob"
    private val carolDid = "did:peer:2.carol"
    private val callId = "call-1"
    private val ourPid = GroupCallSecrets.newPid(secret, ourDid)
    private val bobPid = GroupCallSecrets.newPid(secret, bobDid)
    private val carolPid = GroupCallSecrets.newPid(secret, carolDid)

    /** A pair channel that does not encrypt: the plaintext is the ciphertext, and a missing session is a null. */
    private class FakeCipher(var sessions: Set<String>) : GroupCallPairCipher {
        /** What the last opening's check said of the plaintext, so what it refuses is not stored. */
        var accepted: Boolean? = null

        override suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray) = plaintext.takeIf { peerDid in sessions }
        override suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray, accept: (ByteArray) -> Boolean): ByteArray? = ciphertext.takeIf { peerDid in sessions && accept(it).also { said -> accepted = said } }
    }

    private class FakeFrameKeys : GroupCallFrameKeys {
        val keys = HashMap<String, ByteArray>()
        val indexes = HashMap<String, Int>()
        var ratchets = 0
        val ratcheted = ByteArray(32) { 0x55 }

        override fun setKey(pid: String, material: ByteArray, index: Int) {
            keys[pid] = material
            indexes[pid] = index
        }

        override fun ratchet(pid: String, index: Int): ByteArray {
            ratchets++
            return ratcheted
        }

        override fun dropKey(pid: String) {
            keys.remove(pid)
        }
    }

    private var roster = listOf(bobDid, carolDid)
    private val dcKey = GroupCallSecrets.dcKey(secret)

    private fun keys(cipher: FakeCipher, frames: FakeFrameKeys) = GroupCallKeys(secret, ourDid, callId, ourPid, { roster.associateWith { it } }, cipher, frames)

    private fun message(type: String = "key", call: String = callId, pid: String = bobPid, index: Int = 0, key: ByteArray? = ByteArray(32) { 7 }): ByteArray {
        val json = JSONObject().put("t", type).put("call", call).put("pid", pid).put("i", index)
        if (key != null) json.put("k", Base64.getEncoder().encodeToString(key))
        return json.toString().toByteArray()
    }

    /** What [from] sends us on the data channel with [body] inside. */
    private fun packet(from: String, body: ByteArray): ByteArray = GroupCallEnvelope.seal(dcKey, from, ourPid, body)!!

    private fun opened(packet: ByteArray, to: String): JSONObject = JSONObject(String(GroupCallEnvelope.open(dcKey, ourPid, to, packet)!!))

    @Test
    fun `should prove a participant and set its key when the key opens in the pair session`() = runTest {
        // Given
        val frames = FakeFrameKeys()
        val ours = keys(FakeCipher(setOf(bobDid)), frames)
        val theirKey = ByteArray(32) { 7 }

        // When
        val result = ours.receive(bobPid, packet(bobPid, message(key = theirKey)))

        // Then
        assertEquals(GroupCallKeys.Result.Proven(bobPid, bobDid), result)
        assertArrayEquals(theirKey, frames.keys[bobPid])
        assertEquals(0, frames.indexes[bobPid])
    }

    @Test
    fun `should drop what cannot be proven`() = runTest {
        // Given
        val frames = FakeFrameKeys()
        val strangerPid = GroupCallSecrets.newPid(secret, "did:peer:2.stranger")
        val cases = listOf(
            "pseudonym of no roster member" to (strangerPid to packet(strangerPid, message(pid = strangerPid))),
            "no session with the member" to (carolPid to packet(carolPid, message(pid = carolPid))),
            "another call" to (bobPid to packet(bobPid, message(call = "call-2"))),
            "a pid that is not the sender's" to (bobPid to packet(bobPid, message(pid = carolPid))),
            "key of the wrong length" to (bobPid to packet(bobPid, message(key = ByteArray(31)))),
            "no key" to (bobPid to packet(bobPid, message(key = null))),
            "an index in the ring other than 0, which a leave would not overwrite" to (bobPid to packet(bobPid, message(index = 3))),
            "index outside the ring" to (bobPid to packet(bobPid, message(index = 16))),
            "unknown type" to (bobPid to packet(bobPid, message(type = "other"))),
            "not json" to (bobPid to packet(bobPid, "not json".toByteArray())),
            "over the limits" to (bobPid to packet(bobPid, (String(message()).dropLast(1) + ",\"x\":" + "[".repeat(65) + "]".repeat(65) + "}").toByteArray())),
            "a cover" to (bobPid to GroupCallEnvelope.cover(dcKey, bobPid, ourPid)),
            "a packet of the wrong size" to (bobPid to ByteArray(100)),
            "a packet sealed for another pid" to (bobPid to GroupCallEnvelope.seal(dcKey, bobPid, carolPid, message())!!),
            "a packet from another sender" to (bobPid to packet(carolPid, message())),
            "a message with no envelope" to (bobPid to message()),
        )

        // When / Then
        cases.forEach { (why, case) ->
            val result = keys(FakeCipher(setOf(bobDid)), frames).receive(case.first, case.second)
            assertEquals(why, GroupCallKeys.Result.Dropped, result)
        }
        assertTrue(frames.keys.isEmpty())
    }

    @Test
    fun `should have the pair session keep nothing of a message for another call or pseudonym`() = runTest {
        listOf("fits" to message(), "another call" to message(call = "call-2"), "a pid that is not the sender's" to message(pid = carolPid), "not json" to "no".toByteArray()).forEach { (why, body) ->
            val cipher = FakeCipher(setOf(bobDid))

            keys(cipher, FakeFrameKeys()).receive(bobPid, packet(bobPid, body))

            assertEquals(why, why == "fits", cipher.accepted)
        }
    }

    @Test
    fun `should drop a key or a need that is still on its way from a pseudonym that left, until it is back`() = runTest {
        // Given
        val frames = FakeFrameKeys()
        val ours = keys(FakeCipher(setOf(bobDid)), frames)
        ours.departed(bobPid)

        // When
        val late = listOf(ours.receive(bobPid, packet(bobPid, message())), ours.receive(bobPid, packet(bobPid, message(type = "need", key = null))))
        ours.arrived(bobPid)
        val back = ours.receive(bobPid, packet(bobPid, message()))

        // Then
        assertEquals(listOf(GroupCallKeys.Result.Dropped, GroupCallKeys.Result.Dropped), late)
        assertEquals(GroupCallKeys.Result.Proven(bobPid, bobDid), back)
    }

    @Test
    fun `should fit the largest key message into one packet as a pre-key message`() = runTest {
        // The longest call id and pid there are, and the pre-key envelope at its largest (navia-ratchet envelope.rs, vodozemac)
        val longest = GroupCallKeys(secret, ourDid, "6f1c2b3a-0d4e-4f5a-8b6c-7d8e9f0a1b2c", ourPid, { roster.associateWith { it } }, PreKeyCipher, FakeFrameKeys())

        val packets = listOf(longest.sealed(bobPid), longest.needOf(bobPid))

        assertTrue(packets.all { it?.size == GroupCallEnvelope.PACKET_BYTES })
    }

    /** A pair channel whose every message is a pre-key message of the largest size its plaintext can give. */
    private object PreKeyCipher : GroupCallPairCipher {
        private const val ENVELOPE = 3 + 1_088 + 32
        private const val PRE_KEY_MESSAGE = 1 + 3 * (1 + 1 + 32) + 1 + 2
        private const val MESSAGE = 1 + (1 + 1 + 32) + (1 + 10) + (1 + 2) + 8

        override suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray) = ByteArray(ENVELOPE + PRE_KEY_MESSAGE + MESSAGE + (plaintext.size / 16 + 1) * 16)

        override suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray, accept: (ByteArray) -> Boolean) = null
    }

    @Test
    fun `should report a request for our key as coming from the member it proves`() = runTest {
        // Given
        val ours = keys(FakeCipher(setOf(bobDid)), FakeFrameKeys())

        // When
        val result = ours.receive(bobPid, packet(bobPid, message(type = "need", key = null)))

        // Then
        assertEquals(GroupCallKeys.Result.Needed(bobPid, bobDid), result)
    }

    @Test
    fun `should hand our key only to a roster member with a session`() = runTest {
        // Given
        val ours = keys(FakeCipher(setOf(bobDid)), FakeFrameKeys())

        // When
        val sent = opened(ours.sealed(bobPid)!!, bobPid)

        // Then
        assertEquals("key", sent.getString("t"))
        assertEquals(callId, sent.getString("call"))
        assertEquals(ourPid, sent.getString("pid"))
        assertArrayEquals(ours.ownKey, Base64.getDecoder().decode(sent.getString("k")))
        assertNull("no session with carol", ours.sealed(carolPid))
        assertNull("no roster member", ours.sealed(GroupCallSecrets.newPid(secret, "did:peer:2.stranger")))
    }

    @Test
    fun `should make a packet of the same size whatever it holds`() = runTest {
        // Given
        val ours = keys(FakeCipher(setOf(bobDid)), FakeFrameKeys())

        // When
        val packets = listOf(ours.sealed(bobPid), ours.needOf(bobPid), ours.cover(bobPid))

        // Then
        assertEquals(listOf(GroupCallEnvelope.PACKET_BYTES, GroupCallEnvelope.PACKET_BYTES, GroupCallEnvelope.PACKET_BYTES), packets.map { it!!.size })
    }

    @Test
    fun `should keep the old key until the new one is applied after a rotation`() = runTest {
        // Given
        val ours = keys(FakeCipher(setOf(bobDid, carolDid)), FakeFrameKeys())
        val before = ours.ownKey

        // When
        val next = ours.rotate()

        // Then
        assertArrayEquals(before, ours.ownKey)
        assertFalse(before.contentEquals(next))
        ours.apply()
        assertArrayEquals(next, ours.ownKey)
        assertNotNull(ours.sealed(bobPid, next))
    }

    @Test
    fun `should refuse a removed member and name the pseudonyms it held`() = runTest {
        // Given
        val frames = FakeFrameKeys()
        val ours = keys(FakeCipher(setOf(bobDid, carolDid)), frames)

        // When
        roster = listOf(carolDid)
        val pids = ours.pidsOf(setOf(bobDid), listOf(bobPid, carolPid))

        // Then
        assertEquals(listOf(bobPid), pids)
        assertNull("the removed member's pseudonym maps to nobody", ours.memberOf(bobPid))
        assertNull(ours.sealed(bobPid))
        assertEquals(GroupCallKeys.Result.Dropped, ours.receive(bobPid, packet(bobPid, message())))
        assertTrue(frames.keys.isEmpty())
    }

    @Test
    fun `should ratchet our key once and not at all while a rotation is switching keys`() = runTest {
        // Given
        val frames = FakeFrameKeys()
        val ours = keys(FakeCipher(setOf(bobDid, carolDid)), frames)
        val before = ours.ownKey

        // When
        ours.ratchet()
        val ratcheted = ours.ownKey
        val next = ours.rotate()
        ours.ratchet()

        // Then
        assertEquals(1, frames.ratchets)
        assertFalse(before.contentEquals(ratcheted))
        assertArrayEquals(frames.ratcheted, ratcheted)
        assertArrayEquals(ratcheted, ours.ownKey)
        assertArrayEquals("a pending switch is handed out, not ratcheted over", next, Base64.getDecoder().decode(opened(ours.sealed(bobPid)!!, bobPid).getString("k")))
    }

    @Test
    fun `should prove a member's other device only in the device's own session and with the root its list gives`() = runTest {
        val device = "did:peer:2.bob-desktop"
        val devicePid = GroupCallSecrets.newPid(secret, device)
        class Row(val case: String, val session: String, val named: String?, val proven: Boolean)
        listOf(
            Row("the list's root", device, bobDid, proven = true),
            Row("filed here under bob, but it says carol", device, carolDid, proven = false),
            Row("says no root", device, null, proven = false),
            Row("in bob's main device's session", bobDid, bobDid, proven = false),
        ).forEach { row ->
            val frames = FakeFrameKeys()
            val cipher = FakeCipher(setOf(row.session))
            val ours = GroupCallKeys(secret, ourDid, callId, ourPid, { mapOf(bobDid to bobDid, device to bobDid) }, cipher, frames)
            val body = JSONObject(String(message(pid = devicePid))).apply { row.named?.let { put("root", it) } }.toString().toByteArray()

            val result = ours.receive(devicePid, packet(devicePid, body))

            assertEquals(row.case, if (row.proven) GroupCallKeys.Result.Proven(devicePid, bobDid, device) else GroupCallKeys.Result.Dropped, result)
            assertEquals(row.case, row.proven, devicePid in frames.keys)
            // Judged only where the session opened it, which bob's main device's does not
            assertEquals(row.case, row.proven.takeIf { row.session == device }, cipher.accepted)
        }
    }

    @Test
    fun `should name our root from a seat that is not the root, and still fit one packet`() = runTest {
        val root = "did:peer:2." + "r".repeat(240)
        val device = "did:peer:2." + "d".repeat(240)
        val callId = "6f1c2b3a-0d4e-4f5a-8b6c-7d8e9f0a1b2c"
        val ours = GroupCallKeys(secret, device, callId, ourPid, { mapOf(bobDid to bobDid) }, FakeCipher(setOf(bobDid)), FakeFrameKeys(), ourRoot = root)
        val largest = GroupCallKeys(secret, device, callId, ourPid, { mapOf(bobDid to bobDid) }, PreKeyCipher, FakeFrameKeys(), ourRoot = root)

        val sent = listOf(ours.sealed(bobPid)!!, ours.needOf(bobPid)!!).map { opened(it, bobPid).getString("root") }

        assertEquals(listOf(root, root), sent)
        assertEquals(listOf(GroupCallEnvelope.PACKET_BYTES, GroupCallEnvelope.PACKET_BYTES), listOf(largest.sealed(bobPid), largest.needOf(bobPid)).map { it?.size })
    }

    @Test
    fun `should make the key message the shared vector says`() = runTest {
        // Given
        val vectors = JSONObject(File("../docs/protocols/group-calls-vectors.json").readText())
        val key = GroupCallSecrets.unhex(vectors.getString("key_hex"))!!
        val vectorPid = vectors.getString("pid")
        val ours = GroupCallKeys(secret, ourDid, vectors.getString("call_id"), vectorPid, { roster.associateWith { it } }, FakeCipher(setOf(bobDid)), FakeFrameKeys())

        // When
        val sent = JSONObject(String(GroupCallEnvelope.open(dcKey, vectorPid, bobPid, ours.sealed(bobPid, key)!!)!!))
        val expected = JSONObject(vectors.getString("key_message_json"))

        // Then
        assertEquals(GroupCallSecrets.hex(key), vectors.getString("key_provider_bytes_hex"))
        val fields = expected.keys().asSequence().toSet()
        assertEquals(fields, sent.keys().asSequence().toSet())
        fields.forEach { assertEquals(it, expected.get(it).toString(), sent.get(it).toString()) }
    }
}
