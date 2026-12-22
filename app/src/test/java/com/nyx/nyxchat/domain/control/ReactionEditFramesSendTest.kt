package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.LinkPreview
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The send side of the `reaction` and `message-edit` frames against the shared vectors: what
 * [ReactionCodec.frameOf] and [MessageEditCodec.frameOf] write reads back, through the parser the
 * receiver runs, as what the fixture says the same frame means, and has the shape the fixture's
 * own bodies have.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ReactionEditFramesSendTest {

    private val fixture = JSONObject(
        checkNotNull(javaClass.getResourceAsStream("/control_frames_fixture.json")) { "fixture missing" }.use { String(it.readBytes(), Charsets.UTF_8) },
    )

    private fun validFrames(type: String): List<JSONObject> {
        val frames = fixture.getJSONArray("frames")
        return (0 until frames.length()).map { frames.getJSONObject(it) }.filter { it.getString("type") == type && it.getBoolean("valid") }
    }

    private fun keys(o: JSONObject): Set<String> = o.keys().asSequence().toSet()

    @Test
    fun `should write every valid reaction of the fixture as a frame that reads back the same`() {
        val cases = validFrames(ReactionCodec.TYPE_REACTION)
        assertTrue(cases.size >= 2)
        for (case in cases) {
            val expect = case.getJSONObject("expect")
            val emoji = if (expect.isNull("emoji")) null else expect.getString("emoji")

            val sent = JSONObject(ReactionCodec.frameOf(expect.getString("id"), expect.getString("from"), emoji, expect.getLong("at"), "did:key:zFrom", "did:key:zTo", "frame-1"))

            assertEquals(ReactionCodec.TYPE_REACTION, sent.getString("type"))
            assertEquals("did:key:zFrom", sent.getString("from"))
            assertEquals("did:key:zTo", sent.getJSONArray("to").getString(0))
            val parsed = ReactionCodec.parse(sent.getJSONObject("body"))
            assertNotNull(case.getString("name"), parsed)
            assertEquals(expect.getString("id"), parsed?.targetId)
            assertEquals(expect.getString("from"), parsed?.targetSender)
            assertEquals(emoji, parsed?.emoji)
            assertEquals(expect.getLong("at"), parsed?.at)
        }
    }

    @Test
    fun `should give a reaction the members the fixture bodies have and omit the emoji of a removal`() {
        val add = validFrames(ReactionCodec.TYPE_REACTION).first { it.getString("name") == "reaction add" }
        val removal = validFrames(ReactionCodec.TYPE_REACTION).first { it.getString("name") == "reaction removal by an absent emoji" }

        val sentAdd = JSONObject(ReactionCodec.frameOf("m", "did:key:zS", "👍", 5L, "a", "b")).getJSONObject("body")
        val sentRemoval = JSONObject(ReactionCodec.frameOf("m", "did:key:zS", null, 5L, "a", "b")).getJSONObject("body")

        assertEquals(keys(add.getJSONObject("body")), keys(sentAdd))
        assertEquals(keys(removal.getJSONObject("body")), keys(sentRemoval))
        assertFalse(sentRemoval.has("emoji"))
    }

    @Test
    fun `should give every reaction frame an id of its own, never the id of its target`() {
        val first = JSONObject(ReactionCodec.frameOf("target", "did:key:zS", null, 5L, "a", "b"))
        val second = JSONObject(ReactionCodec.frameOf("target", "did:key:zS", null, 5L, "a", "b"))

        assertNotEquals("target", first.getString("id"))
        assertNotEquals(first.getString("id"), second.getString("id"))
    }

    @Test
    fun `should write every valid edit of the fixture as a frame that reads back the same`() {
        val cases = validFrames(MessageEditCodec.TYPE_MESSAGE_EDIT)
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val expect = case.getJSONObject("expect")

            val sent = JSONObject(MessageEditCodec.frameOf(expect.getString("id"), expect.getLong("at"), expect.getString("text"), null, emptyList(), "did:key:zFrom", "did:key:zTo", "frame-1"))

            assertEquals(MessageEditCodec.TYPE_MESSAGE_EDIT, sent.getString("type"))
            val parsed = MessageEditCodec.parse(sent.getJSONObject("body"))
            assertNotNull(case.getString("name"), parsed)
            assertEquals(expect.getString("id"), parsed?.id)
            assertEquals(expect.getLong("at"), parsed?.at)
            assertEquals(expect.getString("text"), parsed?.text)
            assertNull(parsed?.linkPreview)
            assertEquals(setOf("id", "at", "text"), keys(sent.getJSONObject("body")))
        }
    }

    @Test
    fun `should carry a link preview in the edit and read it back`() {
        val preview = LinkPreview("https://example.org/a", "Example", "About", thumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1))

        val sent = JSONObject(MessageEditCodec.frameOf("m", 9L, "see https://example.org/a", preview, emptyList(), "a", "b"))
        val parsed = MessageEditCodec.parse(sent.getJSONObject("body"))

        assertEquals("https://example.org/a", parsed?.linkPreview?.url)
        assertEquals("Example", parsed?.linkPreview?.title)
        assertTrue(parsed?.linkPreview?.thumb?.isNotEmpty() == true)
    }

    @Test
    fun `should strip a NUL and still send a text the receiver accepts`() {
        val sent = JSONObject(MessageEditCodec.frameOf("m", 9L, "he\u0000llo", null, emptyList(), "a", "b"))

        assertEquals("hello", MessageEditCodec.parse(sent.getJSONObject("body"))?.text)
    }
}
