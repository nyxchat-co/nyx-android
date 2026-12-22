package com.nyx.nyxchat.domain.model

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
import java.util.Base64

/** The `link_preview` object and the rules a receiver holds it to (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Robolectric supplies org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkPreviewCodecTest {

    private val url = "https://example.org/a"
    private val text = "look: $url"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16, 74, 70)

    private fun json(
        url: String? = this.url,
        title: Any? = "Example",
        description: Any? = "A page",
        thumb: Any? = Base64.getEncoder().encodeToString(jpeg),
    ) = JSONObject().apply {
        url?.let { put("url", it) }
        title?.let { put("title", it) }
        description?.let { put("description", it) }
        thumb?.let { put("thumb", it) }
    }

    @Test
    fun `a preview survives toJson and decode`() {
        val preview = LinkPreview(url, "Example", "A page", jpeg)

        val back = LinkPreviewCodec.decode(LinkPreviewCodec.toJson(preview), text, isWhistle = false)

        assertEquals(preview, back)
    }

    @Test
    fun `toJson sends no site and leaves out what the preview lacks`() {
        val wire = LinkPreviewCodec.toJson(LinkPreview(url, "Example"))

        assertEquals(setOf("url", "title"), wire.keys().asSequence().toSet())
    }

    @Test
    fun `toJson cuts the title and description to their limits by code points`() {
        val title = "😀".repeat(250)
        val description = "d".repeat(400)

        val wire = LinkPreviewCodec.toJson(LinkPreview(url, title, description))

        assertEquals(200, wire.getString("title").codePointCount(0, wire.getString("title").length))
        assertEquals(300, wire.getString("description").length)
    }

    @Test
    fun `toJson removes U+0000 from every string`() {
        val wire = LinkPreviewCodec.toJson(LinkPreview("https://exam\u0000ple.org/a", "Ti\u0000tle", "de\u0000sc"))

        assertEquals("https://example.org/a", wire.getString("url"))
        assertEquals("Title", wire.getString("title"))
        assertEquals("desc", wire.getString("description"))
    }

    @Test
    fun `a receiver removes U+0000 from every string too`() {
        val preview = LinkPreviewCodec.decode(json(title = "Ti\u0000tle", description = "de\u0000sc"), text, false)

        assertEquals("Title", preview?.title)
        assertEquals("desc", preview?.description)
    }

    @Test
    fun `toJson leaves out a thumbnail over the limit or that is not a JPEG`() {
        val big = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(LinkPreviewCodec.MAX_THUMB_BYTES)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0)

        assertFalse(LinkPreviewCodec.toJson(LinkPreview(url, "T", thumb = big)).has("thumb"))
        assertFalse(LinkPreviewCodec.toJson(LinkPreview(url, "T", thumb = png)).has("thumb"))
    }

    @Test
    fun `a whistle thread drops the whole preview`() {
        assertNull(LinkPreviewCodec.decode(json(), text, isWhistle = true))
    }

    @Test
    fun `a url that is not https is dropped`() {
        listOf("http://example.org/a", "ftp://example.org/a", "example.org/a", "https://", "javascript:alert(1)").forEach { bad ->
            assertNull(bad, LinkPreviewCodec.decode(json(url = bad), "x $bad y", false))
        }
    }

    @Test
    fun `a url that does not occur verbatim in the text is dropped`() {
        assertNull(LinkPreviewCodec.decode(json(), "see https://example.org/b", false))
        assertNull(LinkPreviewCodec.decode(json(), "see HTTPS://EXAMPLE.ORG/A", false))
    }

    @Test
    fun `a url over 2048 characters is dropped`() {
        val long = "https://example.org/" + "a".repeat(2_040)

        assertNull(LinkPreviewCodec.decode(json(url = long), long, false))
    }

    @Test
    fun `a blank or missing title drops the preview`() {
        assertNull(LinkPreviewCodec.decode(json(title = "   "), text, false))
        assertNull(LinkPreviewCodec.decode(json(title = null), text, false))
        assertNull(LinkPreviewCodec.decode(json(title = 5), text, false))
    }

    @Test
    fun `an over-long title or description is cut, not dropped`() {
        val preview = LinkPreviewCodec.decode(json(title = "t".repeat(500), description = "d".repeat(900)), text, false)

        assertEquals(200, preview?.title?.length)
        assertEquals(300, preview?.description?.length)
    }

    @Test
    fun `a thumbnail over 32768 bytes drops the whole preview`() {
        val big = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(32_768)

        assertNull(LinkPreviewCodec.decode(json(thumb = Base64.getEncoder().encodeToString(big)), text, false))
    }

    @Test
    fun `a thumbnail of exactly 32768 bytes is kept`() {
        val exact = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(32_768 - 3)

        val preview = LinkPreviewCodec.decode(json(thumb = Base64.getEncoder().encodeToString(exact)), text, false)

        assertNotNull(preview)
        assertArrayEquals(exact, preview?.thumb)
    }

    @Test
    fun `a thumbnail that is not a JPEG or not base64 drops the whole preview`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        assertNull(LinkPreviewCodec.decode(json(thumb = Base64.getEncoder().encodeToString(png)), text, false))
        assertNull(LinkPreviewCodec.decode(json(thumb = "not base64 !!"), text, false))
        assertNull(LinkPreviewCodec.decode(json(thumb = 12), text, false))
    }

    @Test
    fun `a missing thumbnail and description are fine`() {
        val preview = LinkPreviewCodec.decode(json(thumb = null, description = null), text, false)

        assertNull(preview?.thumb)
        assertNull(preview?.description)
        assertEquals("Example", preview?.title)
    }

    @Test
    fun `the database keeps the url, title, description and whether there is a thumbnail, but not the thumbnail`() {
        val preview = LinkPreview(url, "Example", "A page", jpeg)

        val stored = LinkPreviewCodec.encodeStored(preview)

        assertFalse(JSONObject(stored).has("thumb"))
        val back = LinkPreviewCodec.decodeStored(stored)
        assertEquals(url, back?.url)
        assertEquals("Example", back?.title)
        assertEquals("A page", back?.description)
        assertNull(back?.thumb)
        assertTrue(back?.hasThumb == true)
        assertFalse(LinkPreviewCodec.decodeStored(LinkPreviewCodec.encodeStored(LinkPreview(url, "Example")))?.hasThumb == true)
        assertNull(LinkPreviewCodec.decodeStored(null))
        assertNull(LinkPreviewCodec.decodeStored("garbage"))
    }

    @Test
    fun `a url with a backslash or user info is dropped, by the receiver and the sender's check`() {
        listOf(
            "https://evil.com\\@bank.com",
            "https://evil.com\\bank.com/x",
            "https://bank.com@evil.example/x",
            "https://user:pw@example.org/a",
            "https://example.org/a\\b",
        ).forEach { bad ->
            assertFalse(bad, LinkPreviewCodec.isPreviewableUrl(bad))
            assertNull(bad, LinkPreviewCodec.decode(json(url = bad), "x $bad y", false))
        }
        // An @ after the authority is only a path
        assertTrue(LinkPreviewCodec.isPreviewableUrl("https://example.org/@user"))
        assertTrue(LinkPreviewCodec.isPreviewableUrl("https://example.org/a?e=a@b"))
    }

    @Test
    fun `strips bidi and format characters from the title and description, and turns controls into spaces`() {
        val preview = LinkPreviewCodec.decode(json(title = "Pay\u202Epal\u200B\u2066x\uFEFF", description = "a\nb\u202Ec"), text, false)

        assertEquals("Paypalx", preview?.title)
        assertEquals("a bc", preview?.description)
    }

    @Test
    fun `toString says nothing about the page`() {
        val text = LinkPreview(url, "Secret title", "Secret description", jpeg).toString()

        assertFalse(text.contains("example"))
        assertFalse(text.contains("Secret"))
    }
}
