package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallCodecTest {

    private val callId = "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c10"
    private val secret = ByteArray(32) { it.toByte() }

    private fun body(vararg edits: Pair<String, Any?>): JSONObject = JSONObject()
        .put("group_id", "g1")
        .put("call_id", callId)
        .put("secret", Base64Url.encode(secret))
        .put("media", JSONArray().put("audio"))
        .also { json -> edits.forEach { (key, value) -> if (value == null) json.remove(key) else json.put(key, value) } }

    @Test
    fun `a start survives a round trip in both media`() {
        for (media in GroupCallMedia.entries) {
            val frame = JSONObject(GroupCallCodec.startFrameOf(GroupCallStart("g1", callId, secret, media), "did:a", "did:b"))
            val parsed = GroupCallCodec.parseStart(frame.getJSONObject("body"))!!

            assertEquals(media, parsed.media)
            assertEquals(callId, parsed.callId)
            assertArrayEquals(secret, parsed.secret)
            assertEquals("https://didcomm.org/navia/1.0/gcall-start", frame.getString("type"))
        }
    }

    @Test
    fun `a start with anything wrong is refused`() {
        val accepted = mapOf(
            "no group" to body("group_id" to null),
            "blank group" to body("group_id" to " "),
            "call id not a uuid" to body("call_id" to "123"),
            "call id of another version" to body("call_id" to "3f2b8c1e-5a7d-1c9e-9b1a-0d4e6f8a2c10"),
            "secret too short" to body("secret" to Base64Url.encode(ByteArray(31))),
            "secret padded" to body("secret" to Base64Url.encode(secret) + "="),
            "no media" to body("media" to null),
            "video alone" to body("media" to JSONArray().put("video")),
            "unknown media" to body("media" to JSONArray().put("audio").put("screen")),
            "media not words" to body("media" to JSONArray().put(1)),
        ).filter { (_, json) -> GroupCallCodec.parseStart(json) != null }.keys

        assertEquals(emptySet<String>(), accepted)
        assertNull(GroupCallCodec.parseStart(null))
        assertNotNull(GroupCallCodec.parseStart(body()))
    }

    @Test
    fun `an end carries the group and the call and nothing else`() {
        val end = GroupCallCodec.parseEnd(JSONObject(GroupCallCodec.endFrameOf(GroupCallEnd("g1", callId), "did:a", "did:b")).getJSONObject("body"))!!

        assertEquals("g1" to callId, end.groupId to end.callId)
        assertNull(GroupCallCodec.parseEnd(JSONObject().put("group_id", "g1")))
        assertNull(GroupCallCodec.parseEnd(JSONObject().put("group_id", "g1").put("call_id", "x")))
    }

    @Test
    fun `a ring key survives a round trip`() {
        val frame = JSONObject(GroupCallCodec.ringKeyFrameOf(GroupRingKey("g1", secret, 1_800_000_000_000L), "did:a", "did:b"))
        val parsed = GroupCallCodec.parseRingKey(frame.getJSONObject("body"))!!

        assertEquals("https://didcomm.org/navia/1.0/gcall-ring-key", frame.getString("type"))
        assertEquals("g1" to 1_800_000_000_000L, parsed.groupId to parsed.n)
        assertArrayEquals(secret, parsed.key)
    }
}
