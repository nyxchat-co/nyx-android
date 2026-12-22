package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.decode.TestPng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The image half of `ContainerMetadataGuard` (`docs/protocols/attachments.md`, "On the device"): a
 * JPEG holds only the segments a picture needs, wherever a segment sits, and a PNG holds none of
 * the text, EXIF or time chunks. The inputs are written byte by byte ([TestJpeg], [TestPng],
 * [TestImages]), so each case carries exactly the segment or chunk it names.
 */
class ContainerMetadataGuardTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** SOI, a JFIF APP0, DQT, SOF0, SOS, two entropy-coded bytes, EOI. */
    private val jpeg = TestJpeg.header(64, 48)

    /** The signature, IHDR, one IDAT and IEND. */
    private val png = TestPng.header(64, 48)

    // JPEG

    @Test
    fun `should pass a JPEG of only the segments a picture needs`() {
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(jpeg))
    }

    @Test
    fun `should pass a JPEG whose scans hold stuffed bytes and restart markers`() {
        // Given - a restart interval, Huffman tables, and two scans
        val scan = TestImages.segment(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0))
        val entropy = byteArrayOf(0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD0.toByte(), 0x56, 0xFF.toByte(), 0xFF.toByte(), 0xD7.toByte(), 0x78)
        val image = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            TestImages.segment(0xE0, "JFIF".toByteArray() + byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 0, 0)) +
            TestImages.segment(0xDB, byteArrayOf(0) + ByteArray(64) { 1 }) +
            TestImages.segment(0xDD, byteArrayOf(0, 4)) +
            TestImages.segment(0xC2, byteArrayOf(8, 0, 48, 0, 64, 1, 1, 0x11, 0)) +
            TestImages.segment(0xC4, byteArrayOf(0) + ByteArray(16) + byteArrayOf()) +
            scan + entropy +
            TestImages.segment(0xC4, byteArrayOf(0x10) + ByteArray(16)) +
            scan + entropy +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        // When / Then
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(image))
    }

    @Test
    fun `should refuse each of APP1 to APP15`() {
        for (n in 1..15) {
            val image = TestImages.withSegmentAfterSoi(jpeg, TestImages.segment(0xE0 + n, "Exif\u0000\u0000".toByteArray()))

            assertEquals("APP$n", GuardResult.Rejected("APP$n"), ContainerMetadataGuard.checkImage(image))
        }
    }

    @Test
    fun `should refuse a comment`() {
        val image = TestImages.withSegmentAfterSoi(jpeg, TestImages.segment(0xFE, "Taken at home".toByteArray()))

        assertEquals(GuardResult.Rejected("COM"), ContainerMetadataGuard.checkImage(image))
    }

    @Test
    fun `should find a segment that follows a scan`() {
        // Given - a comment and an APP1 between the entropy-coded data and EOI
        listOf(0xFE to "COM", 0xE1 to "APP1").forEach { (marker, name) ->
            val image = jpeg.copyOfRange(0, jpeg.size - 2) + TestImages.segment(marker, ByteArray(8)) + jpeg.copyOfRange(jpeg.size - 2, jpeg.size)

            // When / Then
            assertEquals(name, GuardResult.Rejected(name), ContainerMetadataGuard.checkImage(image))
        }
    }

    @Test
    fun `should refuse an APP0 that is more than a bare JFIF header`() {
        // Given - a JFIF header carrying a 1 x 1 thumbnail, and a JFXX extension
        val withThumbnail = TestImages.segment(0xE0, "JFIF".toByteArray() + byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 1, 1, 9, 9, 9))
        val extension = TestImages.segment(0xE0, "JFXX".toByteArray() + byteArrayOf(0, 0x10) + ByteArray(8))

        listOf(withThumbnail, extension).forEach { app0 ->
            val image = TestImages.withSegmentAfterSoi(jpeg, app0)

            // When / Then
            assertEquals(GuardResult.Rejected("APP0"), ContainerMetadataGuard.checkImage(image))
        }
    }

    @Test
    fun `should refuse every marker outside the allowlist`() {
        // DAC, JPG, DNL, DHP, EXP, JPG0 and JPG13
        listOf(0xCC, 0xC8, 0xDC, 0xDE, 0xDF, 0xF0, 0xFD).forEach { marker ->
            val image = TestImages.withSegmentAfterSoi(jpeg, TestImages.segment(marker, ByteArray(4)))

            val result = ContainerMetadataGuard.checkImage(image)

            assertEquals(Integer.toHexString(marker), GuardResult.Rejected("FF" + Integer.toHexString(marker).uppercase()), result)
        }
    }

    @Test
    fun `should refuse anything after EOI`() {
        assertEquals(GuardResult.Rejected("data after EOI"), ContainerMetadataGuard.checkImage(jpeg + byteArrayOf(0x47, 0x50, 0x53)))
    }

    @Test
    fun `should refuse a JPEG that ends early or holds no picture`() {
        // Given - one cut before EOI, one cut inside a segment, and one without a frame
        val cases = listOf(
            jpeg.copyOfRange(0, jpeg.size - 2),
            jpeg.copyOfRange(0, 24),
            TestJpeg.header(64, 48, withFrame = false),
        )

        cases.forEach { image ->
            // When
            val result = ContainerMetadataGuard.checkImage(image)

            // Then
            assertTrue("$result", result is GuardResult.Rejected)
        }
    }

    // PNG

    @Test
    fun `should pass a PNG of only the chunks a picture needs`() {
        // Given - the colour chunks the platform encoder writes, and two more a picture can use
        val image = listOf("sRGB" to byteArrayOf(0), "sBIT" to byteArrayOf(8, 8, 8, 8), "pHYs" to ByteArray(9), "gAMA" to ByteArray(4))
            .fold(png) { acc, (type, data) -> TestImages.withChunkAfterIhdr(acc, type, data) }

        // When / Then
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(png))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(image))
    }

    @Test
    fun `should refuse each text, EXIF and time chunk`() {
        listOf("tEXt", "iTXt", "zTXt", "eXIf", "tIME").forEach { type ->
            val image = TestImages.withChunkAfterIhdr(png, type, "Comment\u0000Taken at home".toByteArray())

            assertEquals(type, GuardResult.Rejected(type), ContainerMetadataGuard.checkImage(image))
        }
    }

    @Test
    fun `should find a forbidden chunk after the image data`() {
        // Given - a tEXt chunk between IDAT and IEND
        val iend = png.size - 12
        val image = png.copyOfRange(0, iend) + TestImages.chunk("tEXt", "Author\u0000Me".toByteArray()) + png.copyOfRange(iend, png.size)

        // When / Then
        assertEquals(GuardResult.Rejected("tEXt"), ContainerMetadataGuard.checkImage(image))
    }

    @Test
    fun `should refuse a PNG that ends early, carries data after IEND, or does not start with IHDR`() {
        val cases = listOf(
            png.copyOfRange(0, png.size - 12),
            png.copyOfRange(0, 20),
            png + byteArrayOf(1, 2, 3),
            png.copyOfRange(0, 8) + TestImages.chunk("sRGB", byteArrayOf(0)) + png.copyOfRange(8, png.size),
        )

        cases.forEachIndexed { index, image ->
            val result = ContainerMetadataGuard.checkImage(image)

            assertTrue("case $index: $result", result is GuardResult.Rejected)
        }
    }

    // both

    @Test
    fun `should refuse what is neither a JPEG nor a PNG`() {
        listOf("GIF89a".toByteArray() + ByteArray(16), "%PDF-1.7".toByteArray(), ByteArray(0)).forEach { bytes ->
            assertTrue(ContainerMetadataGuard.checkImage(bytes) is GuardResult.Rejected)
        }
    }

    @Test
    fun `should read a file the way it reads bytes`() {
        // Given
        val clean = folder.newFile("clean.jpg").apply { writeBytes(jpeg) }
        val tagged = folder.newFile("tagged.png").apply { writeBytes(TestImages.withChunkAfterIhdr(png, "eXIf", ByteArray(12))) }

        // When / Then
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(clean))
        assertEquals(GuardResult.Rejected("eXIf"), ContainerMetadataGuard.checkImage(tagged))
    }
}
