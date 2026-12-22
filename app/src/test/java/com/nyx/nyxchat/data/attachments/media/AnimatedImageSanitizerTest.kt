package com.nyx.nyxchat.data.attachments.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** [AnimatedImageSanitizer] (`docs/protocols/attachments.md`, "Animated images"): what each format keeps and drops. */
class AnimatedImageSanitizerTest {

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun bytes(vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> parts.forEach(out::write) }.toByteArray()

    private fun ints(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    // GIF

    private val gifHeader = ascii("GIF89a") + ints(4, 0, 3, 0, 0x81, 0, 0) + ByteArray(12) { 7 }
    private val gce = ints(0x21, 0xF9, 4, 0, 10, 0, 0, 0)
    private val frame = ints(0x2C, 0, 0, 0, 0, 4, 0, 3, 0, 0, 2, 3, 1, 2, 3, 0)
    private val loop = ints(0x21, 0xFF, 11) + ascii("NETSCAPE2.0") + ints(3, 1, 0, 0, 0)
    private val comment = ints(0x21, 0xFE, 5) + ascii("hello") + ints(0)
    private val xmp = ints(0x21, 0xFF, 11) + ascii("XMP DataXMP") + ints(4) + ascii("<x/>") + ints(0)
    private val plainText = ints(0x21, 0x01, 12) + ByteArray(12) + ints(2) + ascii("hi") + ints(0)
    private val trailer = ints(0x3B)

    private fun gif(vararg blocks: ByteArray) = bytes(gifHeader, *blocks, trailer)

    @Test
    fun `should rewrite a GIF to the parts a decoder needs`() {
        val clean = gif(loop, gce, frame, gce, frame)
        listOf(
            "comment, XMP and plain text dropped" to gif(comment, xmp, loop, plainText, gce, frame, comment, gce, frame, xmp),
            "already clean" to clean,
            "data after the trailer ignored" to bytes(clean, ascii("trailing")),
        ).forEach { (name, input) ->
            val out = AnimatedImageSanitizer.sanitize(input)
            assertArrayEquals(name, clean, out?.bytes)
            assertEquals(name, "image/gif", out?.mediaType)
            assertEquals(name, 4 to 3, out?.width to out?.height)
        }
    }

    @Test
    fun `should write the graphic control with its reserved bits cleared`() {
        val loud = ints(0x21, 0xF9, 4, 0xFF, 10, 0, 7, 0)
        val out = AnimatedImageSanitizer.sanitize(gif(loud, frame))
        assertArrayEquals(gif(ints(0x21, 0xF9, 4, 0x1F, 10, 0, 7, 0), frame), out?.bytes)
    }

    @Test
    fun `should drop a loop extension that is not one three-byte sub-block`() {
        val split = ints(0x21, 0xFF, 11) + ascii("NETSCAPE2.0") + ints(1, 1, 2, 0, 0, 0)
        val out = AnimatedImageSanitizer.sanitize(bytes(gifHeader, split, gce, frame, trailer))
        assertArrayEquals(gif(gce, frame), out?.bytes)
    }

    @Test
    fun `should refuse a GIF that breaks off, has no frame or names too large a canvas`() {
        val tooWide = gifHeader.copyOf().also {
            it[6] = 0
            it[7] = 0x50
        }
        listOf(
            "no trailer" to bytes(gifHeader, gce, frame),
            "cut inside a frame" to bytes(gifHeader, gce, frame.copyOf(frame.size - 4)),
            "no frame" to bytes(gifHeader, trailer),
            "unknown block" to bytes(gifHeader, ints(0x55), trailer),
            "canvas over 16 384 px" to bytes(tooWide, gce, frame, trailer),
            "frame wider than the screen" to bytes(gifHeader, gce, frame.copyOf().also { it[5] = 5 }, trailer),
            "frame past the bottom of the screen" to bytes(gifHeader, gce, frame.copyOf().also { it[3] = 1 }, trailer),
            "graphic control of another size" to bytes(gifHeader, ints(0x21, 0xF9, 5, 0, 10, 0, 0, 0, 0), frame, trailer),
        ).forEach { (name, input) -> assertNull(name, AnimatedImageSanitizer.sanitize(input)) }
    }

    // WebP

    private fun riff(type: String, payload: ByteArray) = ascii(type) + le32(payload.size) + payload + (if (payload.size % 2 == 1) ints(0) else ByteArray(0))

    private fun le32(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = bytes(*chunks)
        return ascii("RIFF") + le32(4 + body.size) + ascii("WEBP") + body
    }

    private fun vp8x(flags: Int) = riff("VP8X", ints(flags, 0, 0, 0, 9, 0, 0, 4, 0, 0))
    private val anim = riff("ANIM", ints(255, 255, 255, 255, 0, 0))
    private val picture = riff("VP8L", ints(0x2F, 9, 0, 0, 0, 1, 2, 3))
    private val alpha = riff("ALPH", ints(0, 1, 2))
    private val anmfHeader = ByteArray(16)
    private val exif = riff("EXIF", ascii("Exif\u0000\u0000GPS"))
    private val xmpChunk = riff("XMP ", ascii("<x:xmpmeta/>"))
    private val icc = riff("ICCP", ByteArray(20) { 1 })

    @Test
    fun `should rewrite a WebP to the parts a decoder needs and clear the metadata flags`() {
        val clean = webp(vp8x(0x12), anim, riff("ANMF", bytes(anmfHeader, alpha, picture)), riff("ANMF", bytes(anmfHeader, picture)))
        val dirty = webp(
            vp8x(0x3E),
            icc,
            anim,
            riff("ANMF", bytes(anmfHeader, riff("XXXX", ByteArray(5)), alpha, picture)),
            exif,
            riff("ANMF", bytes(anmfHeader, picture, riff("EXIF", ByteArray(3)))),
            xmpChunk,
        )
        listOf("metadata chunks and flags" to dirty, "already clean" to clean).forEach { (name, input) ->
            val out = AnimatedImageSanitizer.sanitize(input)
            assertArrayEquals(name, clean, out?.bytes)
            assertEquals(name, "image/webp", out?.mediaType)
            assertEquals(name, 10 to 5, out?.width to out?.height)
        }
    }

    @Test
    fun `should refuse a WebP frame outside the canvas or with more than one bitstream`() {
        fun frame(x: Int, w: Int, vararg parts: ByteArray) = webp(vp8x(0x02), anim, riff("ANMF", bytes(ints(x, 0, 0, 0, 0, 0, w - 1, 0, 0, 0, 0, 0, 0, 0, 0, 0), *parts)))
        listOf(
            "frame past the right edge" to frame(5, 6, picture),
            "two bitstreams in a frame" to frame(0, 1, picture, picture),
            "no bitstream in a frame" to frame(0, 1, alpha),
            "frame before VP8X" to webp(anim, riff("ANMF", bytes(anmfHeader, picture))),
            "VP8X after another chunk" to webp(alpha, vp8x(0x02), anim, riff("ANMF", bytes(anmfHeader, picture))),
            "second VP8X" to webp(vp8x(0x02), vp8x(0x02), anim, riff("ANMF", bytes(anmfHeader, picture))),
            "VP8X of 12 bytes" to webp(riff("VP8X", ints(2, 0, 0, 0, 9, 0, 0, 4, 0, 0, 0, 0)), anim, riff("ANMF", bytes(anmfHeader, picture))),
            "ANIM without VP8X" to webp(anim, picture),
            "second ANIM" to webp(vp8x(0x02), anim, anim, riff("ANMF", bytes(anmfHeader, picture))),
            "ANIM of 8 bytes" to webp(vp8x(0x02), riff("ANIM", ByteArray(8)), riff("ANMF", bytes(anmfHeader, picture))),
            "a still beside an animated frame" to webp(vp8x(0x02), anim, picture, riff("ANMF", bytes(anmfHeader, picture))),
        ).forEach { (name, input) -> assertNull(name, AnimatedImageSanitizer.sanitize(input)) }
        assertEquals(10 to 5, AnimatedImageSanitizer.sanitize(frame(2, 6, picture))?.let { it.width to it.height })
    }

    @Test
    fun `should clear the reserved bits of an animation frame header`() {
        val loud = anmfHeader.copyOf().also { it[15] = 0xFF.toByte() }
        val out = AnimatedImageSanitizer.sanitize(webp(vp8x(0x02), anim, riff("ANMF", bytes(loud, picture))))
        assertArrayEquals(webp(vp8x(0x02), anim, riff("ANMF", bytes(anmfHeader.copyOf().also { it[15] = 3 }, picture))), out?.bytes)
    }

    @Test
    fun `should size a WebP with no VP8X from its picture and refuse one that breaks off`() {
        val still = AnimatedImageSanitizer.sanitize(webp(picture, exif))
        assertArrayEquals(webp(picture), still?.bytes)
        assertEquals(10 to 1, still?.width to still?.height)

        val whole = webp(vp8x(0x02), anim, riff("ANMF", bytes(anmfHeader, picture)))
        listOf(
            "cut inside a chunk" to whole.copyOf(whole.size - 6),
            "no picture" to webp(vp8x(0x02), anim),
            "short VP8X" to webp(riff("VP8X", ints(2, 0, 0)), picture),
        ).forEach { (name, input) -> assertNull(name, AnimatedImageSanitizer.sanitize(input)) }
    }

    // APNG

    private fun png(type: String, payload: ByteArray = ByteArray(0)) = ByteBuffer.allocate(4).putInt(payload.size).array() + ascii(type) + payload + ints(1, 2, 3, 4)

    private val signature = ints(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ihdr = png("IHDR", ByteBuffer.allocate(13).putInt(6).putInt(8).put(ints(8, 6, 0, 0, 0)).array())
    private val actl = png("acTL", ByteArray(8) { 1 })
    private fun fctl(width: Int = 6, height: Int = 8, left: Int = 0, top: Int = 0) = png("fcTL", ByteBuffer.allocate(26).putInt(0).putInt(width).putInt(height).putInt(left).putInt(top).array())
    private val fctl = fctl()
    private val idat = png("IDAT", ByteArray(9) { 3 })
    private val fdat = png("fdAT", ByteArray(12) { 4 })
    private val iend = png("IEND")

    @Test
    fun `should rewrite an APNG to the chunks a decoder needs`() {
        val clean = bytes(signature, ihdr, actl, png("PLTE", ByteArray(6)), png("tRNS", ByteArray(2)), fctl, idat, fctl, fdat, iend)
        val dirty = bytes(
            signature, ihdr, png("tEXt", ascii("Author\u0000me")), actl, png("iCCP", ByteArray(8)), png("tIME", ByteArray(7)),
            png("PLTE", ByteArray(6)), png("tRNS", ByteArray(2)), png("zTXt", ByteArray(5)), fctl, idat, png("eXIf", ByteArray(6)),
            fctl, fdat, png("iTXt", ByteArray(9)), png("gAMA", ByteArray(4)), png("prVt", ByteArray(2)), iend,
        )
        listOf("metadata chunks" to dirty, "already clean" to clean).forEach { (name, input) ->
            val out = AnimatedImageSanitizer.sanitize(input)
            assertArrayEquals(name, clean, out?.bytes)
            assertEquals(name, "image/apng", out?.mediaType)
            assertEquals(name, 6 to 8, out?.width to out?.height)
        }
    }

    @Test
    fun `should refuse an APNG that breaks off, lacks its data or starts with another chunk`() {
        listOf(
            "no IEND" to bytes(signature, ihdr, actl, fctl, idat),
            "cut inside a chunk" to bytes(signature, ihdr, actl, idat.copyOf(idat.size - 5)),
            "no IDAT" to bytes(signature, ihdr, actl, iend),
            "no IHDR first" to bytes(signature, actl, ihdr, idat, iend),
            "frame past the right edge" to bytes(signature, ihdr, actl, fctl(left = 1), idat, iend),
            "frame taller than the image" to bytes(signature, ihdr, actl, fctl(height = 9), idat, iend),
            "fcTL of another size" to bytes(signature, ihdr, actl, png("fcTL", ByteArray(25)), idat, iend),
            "second IHDR of another size" to bytes(signature, ihdr, png("IHDR", ByteArray(2)), actl, fctl, idat, iend),
            "second IHDR" to bytes(signature, ihdr, ihdr, actl, fctl, idat, iend),
            "no acTL, a still PNG" to bytes(signature, ihdr, idat, iend),
            "acTL after IDAT" to bytes(signature, ihdr, idat, actl, iend),
            "second acTL" to bytes(signature, ihdr, actl, actl, fctl, idat, iend),
            "IEND with data" to bytes(signature, ihdr, actl, fctl, idat, png("IEND", ByteArray(2))),
        ).forEach { (name, input) -> assertNull(name, AnimatedImageSanitizer.sanitize(input)) }
    }

    @Test
    fun `should refuse bytes of one format claimed as another`() {
        val gifBytes = gif(gce, frame)
        listOf(
            "image/gif" to true,
            "image/webp" to false,
            "image/apng" to false,
        ).forEach { (claimed, accepted) ->
            assertEquals(claimed, accepted, AnimatedImageSanitizer.sanitize(gifBytes, claimedMediaType = claimed) != null)
        }
    }

    @Test
    fun `should refuse bytes that are none of the three formats`() {
        listOf(
            "text" to ascii("not an image at all, only text"),
            "empty" to ByteArray(0),
            "JPEG" to ints(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(40),
        ).forEach { (name, input) -> assertNull(name, AnimatedImageSanitizer.sanitize(input)) }
    }
}
