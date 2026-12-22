package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.control.ChatTimer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The `reply_to` object and the body it travels in (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Robolectric supplies org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ReplyToCodecTest {

    private val reply = ReplyTo(id = "orig-1", senderId = "did:key:zBob", kind = ReplyKind.TEXT, text = "lunch?")

    @Test
    fun `a reply survives encode and decode`() {
        assertEquals(reply, ReplyToCodec.decode(ReplyToCodec.encode(reply)))
    }

    @Test
    fun `media without a caption leaves the text out of the object`() {
        val json = JSONObject(ReplyToCodec.encode(ReplyTo("orig-2", "did:key:zBob", ReplyKind.VOICE)))

        assertFalse(json.has("text"))
        assertEquals("voice", json.getString("kind"))
    }

    @Test
    fun `a body with a timer is an object body whether or not it has a reply`() {
        val body = ReplyToCodec.bodyOf("hi", replyTo = null, timer = ChatTimer(3_600, 2))

        val split = ReplyToCodec.splitBody(body.toString(), isWhistle = false)

        assertEquals("hi", split.text)
        assertEquals(ChatTimer(3_600, 2), split.timer)
        assertNull(split.replyTo)
    }

    @Test
    fun `a plain message stays a string and carries no timer`() {
        assertEquals("hi", ReplyToCodec.bodyOf("hi", replyTo = null))
        assertNull(ReplyToCodec.splitBody("hi", isWhistle = false).timer)
    }

    @Test
    fun `a timer in a whistle thread is ignored and an unreadable one is absent`() {
        val withTimer = JSONObject().put("text", "hi").put("timer", JSONObject().put("secs", 60).put("rev", 1)).toString()
        val broken = JSONObject().put("text", "hi").put("timer", JSONObject().put("secs", "60").put("rev", 1)).toString()

        assertNull(ReplyToCodec.splitBody(withTimer, isWhistle = true).timer)
        assertNull(ReplyToCodec.splitBody(broken, isWhistle = false).timer)
        assertEquals("the text is kept", "hi", ReplyToCodec.splitBody(broken, isWhistle = false).text)
    }

    @Test
    fun `a missing or invalid id decodes to nothing`() {
        assertNull(ReplyToCodec.decode("""{"from":"did:key:zBob","kind":"text"}"""))
        assertNull(ReplyToCodec.decode("""{"id":"","kind":"text"}"""))
        assertNull(ReplyToCodec.decode("""{"id":"has space é","kind":"text"}"""))
        assertNull(ReplyToCodec.decode("""{"id":7}"""))
        assertNull(ReplyToCodec.decode("not json"))
        assertNull(ReplyToCodec.decode(null))
    }

    @Test
    fun `an unknown kind reads as text`() {
        assertEquals(ReplyKind.TEXT, ReplyToCodec.decode("""{"id":"a","kind":"hologram"}""")?.kind)
        assertEquals(ReplyKind.TEXT, ReplyToCodec.decode("""{"id":"a"}""")?.kind)
    }

    @Test
    fun `a long snippet is cut to 160 code points without splitting a surrogate pair`() {
        val emoji = "😀"
        val long = emoji.repeat(200)

        val cut = ReplyToCodec.decode(ReplyToCodec.encode(reply.copy(text = long)))?.text.orEmpty()

        assertEquals(160, cut.codePointCount(0, cut.length))
        assertEquals(emoji.repeat(160), cut)
        // And a peer's over-long snippet is cut on the way in too
        val incoming = ReplyToCodec.decode(JSONObject().put("id", "a").put("text", long).toString())?.text.orEmpty()
        assertEquals(160, incoming.codePointCount(0, incoming.length))
    }

    @Test
    fun `a plain message keeps its string body`() {
        assertEquals("hello", ReplyToCodec.bodyOf("hello", null))
    }

    @Test
    fun `a reply body is an object holding the text and the quote, with U+0000 removed from both`() {
        val body = ReplyToCodec.bodyOf("yes\u0000", reply.copy(text = "lun\u0000ch?")) as JSONObject

        assertEquals("yes", body.getString("text"))
        val quote = body.getJSONObject("reply_to")
        assertEquals("orig-1", quote.getString("id"))
        assertEquals("did:key:zBob", quote.getString("from"))
        assertEquals("text", quote.getString("kind"))
        assertEquals("lunch?", quote.getString("text"))
    }

    @Test
    fun `splitBody reads back what bodyOf wrote`() {
        val (text, quote) = ReplyToCodec.splitBody(ReplyToCodec.bodyOf("yes", reply).toString())

        assertEquals("yes", text)
        assertEquals(reply, quote)
    }

    @Test
    fun `splitBody returns anything that is not a whole reply object verbatim`() {
        listOf(
            "hello",
            "",
            """{"text":"no quote"}""",
            """{"reply_to":{"id":"a"}}""",
            """{"text":5,"reply_to":{"id":"a"}}""",
            """{"text":"x","reply_to":"a"}""",
            """{"text":"x","reply_to":{"id":"a"}} trailing""",
            """{"text":"x","reply_to":{"id":"a"}} // comment""",
            """[{"text":"x"}]""",
            "{'text':'x','reply_to':{'id':'a'}} #",
        ).forEach { body ->
            val (text, quote) = ReplyToCodec.splitBody(body)
            assertEquals(body, text)
            assertNull("no quote for: $body", quote)
        }
    }

    @Test
    fun `a reply to an unusable id keeps the text and drops only the quote`() {
        val (text, quote) = ReplyToCodec.splitBody("""{"text":"yes","reply_to":{"id":""}}""")

        assertEquals("yes", text)
        assertNull(quote)
    }

    @Test
    fun `a body nested thousands of levels deep stays plain text and does not crash`() {
        val deep = "[".repeat(10_000)
        val deepObject = """{"text":"x","reply_to":""" + "{\"a\":".repeat(10_000)

        assertEquals(ReplyToCodec.SplitBody(deep, null), ReplyToCodec.splitBody(deep))
        assertEquals(ReplyToCodec.SplitBody(deepObject, null), ReplyToCodec.splitBody(deepObject))
        assertNull(ReplyToCodec.decode("{\"id\":\"a\",\"x\":" + "[".repeat(10_000)))
    }

    @Test
    fun `the lenient forms org json reads are not a reply`() {
        listOf(
            "{text:hi,reply_to:{id:abc}}",
            "{'text':'hi','reply_to':{'id':'abc'}}",
            "{\"text\":\"hi\";\"reply_to\":{\"id\":\"abc\"}}",
            "{\"text\":\"hi\",\"reply_to\"={\"id\":\"abc\"}}",
            "{\"text\":\"hi\",\"reply_to\":{\"id\":abc}}",
        ).forEach { body ->
            val (text, quote) = ReplyToCodec.splitBody(body)
            assertEquals(body, text)
            assertNull("no quote for: $body", quote)
        }
        // Strict JSON with numbers, booleans and nulls elsewhere in the object is still a reply
        val strict = """{"text":"hi","n":-1.5e3,"b":true,"z":null,"reply_to":{"id":"abc"}}"""
        assertEquals("abc", ReplyToCodec.splitBody(strict).replyTo?.id)
    }

    @Test
    fun `a sender longer than the gateway's DID limit is not a quote`() {
        val tooLong = "did:key:" + "z".repeat(ReplyToCodec.MAX_DID_BYTES)
        val atLimit = "z".repeat(ReplyToCodec.MAX_DID_BYTES)

        assertNull(ReplyToCodec.decode(JSONObject().put("id", "a").put("from", tooLong).toString()))
        assertEquals(atLimit, ReplyToCodec.decode(JSONObject().put("id", "a").put("from", atLimit).toString())?.senderId)
    }

    private fun assertFalse(value: Boolean) = assertTrue(!value)

    // A link preview in the body

    private val preview = LinkPreview(
        url = "https://example.org/a",
        title = "Example",
        description = "A page",
        thumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3),
    )
    private val textWithLink = "see https://example.org/a now"

    @Test
    fun `a preview and a reply travel in one body and read back together`() {
        val body = ReplyToCodec.bodyOf(textWithLink, reply, preview) as JSONObject

        assertEquals(setOf("text", "reply_to", "link_preview"), body.keys().asSequence().toSet())
        val split = ReplyToCodec.splitBody(body.toString())

        assertEquals(textWithLink, split.text)
        assertEquals(reply, split.replyTo)
        assertEquals(preview, split.linkPreview)
    }

    @Test
    fun `a preview alone is an object body with no reply_to`() {
        val body = ReplyToCodec.bodyOf(textWithLink, null, preview) as JSONObject

        assertEquals(setOf("text", "link_preview"), body.keys().asSequence().toSet())
        val split = ReplyToCodec.splitBody(body.toString())
        assertEquals(textWithLink, split.text)
        assertNull(split.replyTo)
        assertEquals(preview, split.linkPreview)
    }

    @Test
    fun `a whistle thread drops the preview and keeps the text and the quote`() {
        val body = (ReplyToCodec.bodyOf(textWithLink, reply, preview) as JSONObject).toString()

        val split = ReplyToCodec.splitBody(body, isWhistle = true)

        assertEquals(textWithLink, split.text)
        assertEquals(reply, split.replyTo)
        assertNull(split.linkPreview)
    }

    @Test
    fun `a url that is not in the text drops the preview and keeps the text`() {
        val body = (ReplyToCodec.bodyOf("no link here", null, preview) as JSONObject).toString()

        val split = ReplyToCodec.splitBody(body)

        assertEquals("no link here", split.text)
        assertNull(split.linkPreview)
    }

    @Test
    fun `a link_preview that is not an object is no preview and no reply either`() {
        val body = """{"text":"hi","link_preview":"x"}"""

        assertEquals(ReplyToCodec.SplitBody(body, null), ReplyToCodec.splitBody(body))
    }

    @Test
    fun `isOverBudget measures the whole serialised object, not the text alone`() {
        val big = LinkPreview("https://example.org/a", "T", thumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(LinkPreviewCodec.MAX_THUMB_BYTES - 3))
        val nearly = "https://example.org/a " + "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES - 22 - 100)

        assertFalse(MessageText.isOverChatBudget(nearly))
        assertFalse(ReplyToCodec.isOverBudget("short https://example.org/a", null, big))
        assertTrue(ReplyToCodec.isOverBudget(nearly, null, big))
        assertFalse(ReplyToCodec.isOverBudget(nearly, null, null))
    }
}
