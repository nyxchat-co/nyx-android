package com.nyx.nyxchat.data.attachments.decode

import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.util.zip.CRC32

class ChildImageDecoderTest {
    private val workDir = Files.createTempDirectory("decode-test").toFile()
    private val decoder = ChildImageDecoder(DecodeChildLauncher(workDir)::start, 20_000)

    @After
    fun cleanUp() {
        workDir.deleteRecursively()
    }

    private fun solid(width: Int, height: Int, format: EncodedImageFormat): ByteArray = Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(Color.makeRGB(200, 30, 60))
        surface.makeImageSnapshot().use { image -> image.encodeToData(format, 90)!!.use { it.bytes } }
    }

    /** A PNG that is only a header and the start of its data: enough for a decoder to read the size it names, and no more. */
    private fun pngClaiming(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val body = type.toByteArray(Charsets.US_ASCII) + data
            DataOutputStream(out).apply {
                writeInt(data.size)
                write(body)
                writeInt(CRC32().also { it.update(body) }.value.toInt())
            }
        }
        chunk(
            "IHDR",
            ByteArrayOutputStream().also {
                DataOutputStream(it).apply {
                    writeInt(width)
                    writeInt(height)
                    write(byteArrayOf(8, 2, 0, 0, 0))
                }
            }.toByteArray(),
        )
        chunk("IDAT", ByteArray(8))
        return out.toByteArray()
    }

    private fun decode(bytes: ByteArray, kind: DecodeKind = DecodeKind.IMAGE, format: ImageFormat = ImageFormat.PNG, box: Int = 4_096) = runBlocking { decoder.decode(bytes, DecodeRequest(kind, format, box, box)) }

    private fun pixelsOf(outcome: PictureDecode): PictureDecode.Pixels = outcome as? PictureDecode.Pixels ?: error("Not decoded: $outcome")

    @Test
    fun `a PNG comes back as the pixels of the picture`() {
        val picture = pixelsOf(decode(solid(40, 30, EncodedImageFormat.PNG)))

        assertEquals(40, picture.width)
        assertEquals(30, picture.height)
        assertEquals(40 * 30 * 4, picture.bytes.size)
    }

    @Test
    fun `a picture larger than the box is scaled down inside it`() {
        val picture = pixelsOf(decode(solid(400, 200, EncodedImageFormat.PNG), box = 100))

        assertEquals(100, picture.width)
        assertEquals(50, picture.height)
    }

    @Test
    fun `a JPEG thumbnail decodes`() {
        pixelsOf(decode(solid(64, 64, EncodedImageFormat.JPEG), DecodeKind.THUMBNAIL, ImageFormat.JPEG, DecodeKind.THUMBNAIL.maxSide))
    }

    @Test
    fun `a malformed image ends only the child and the next one decodes`() {
        val broken = pngClaiming(10, 10).copyOf(40).also { it.fill(7, 33, 40) }

        assertEquals(PictureDecode.Failed(DecodeFailure.UNDECODABLE), decode(broken))
        pixelsOf(decode(solid(8, 8, EncodedImageFormat.PNG)))
    }

    @Test
    fun `bytes that are not the format asked for are refused`() {
        assertEquals(PictureDecode.Failed(DecodeFailure.REFUSED_FORMAT), decode(solid(8, 8, EncodedImageFormat.JPEG)))
    }

    @Test
    fun `a header naming more than 16384 px on a side is refused before any pixel exists`() {
        assertEquals(PictureDecode.Failed(DecodeFailure.REFUSED_DIMENSIONS), decode(pngClaiming(16_385, 1)))
    }

    @Test
    fun `a header naming more than 50 megapixels is refused`() {
        assertEquals(PictureDecode.Failed(DecodeFailure.REFUSED_DIMENSIONS), decode(pngClaiming(10_000, 5_001)))
    }

    @Test
    fun `a thumbnail wider than 128 px is refused`() {
        assertEquals(
            PictureDecode.Failed(DecodeFailure.REFUSED_DIMENSIONS),
            decode(solid(129, 10, EncodedImageFormat.JPEG), DecodeKind.THUMBNAIL, ImageFormat.JPEG, DecodeKind.THUMBNAIL.maxSide),
        )
    }

    @Test
    fun `input past the byte cap of its kind is refused`() {
        val jpeg = solid(64, 64, EncodedImageFormat.JPEG).copyOf(DecodeKind.THUMBNAIL.maxInputBytes + 1)

        assertEquals(PictureDecode.Failed(DecodeFailure.REFUSED_SIZE), decode(jpeg, DecodeKind.THUMBNAIL, ImageFormat.JPEG, DecodeKind.THUMBNAIL.maxSide))
    }

    @Test
    fun `a request the limits cannot hold is refused without starting a child`() {
        var started = 0
        val refusing = ChildImageDecoder({
            started++
            throw java.io.IOException()
        }, 1_000)

        val outcome = runBlocking { refusing.decode(ByteArray(0), DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 16_384, 16_384)) }

        assertEquals(PictureDecode.Failed(DecodeFailure.BAD_REQUEST), outcome)
        assertEquals(0, started)
    }

    @Test
    fun `a child that dies before it answers is a dead service`() {
        val dying = ChildImageDecoder({ ProcessBuilder("sh", "-c", "exit 3").start() }, 5_000)

        val outcome = runBlocking { dying.decode(solid(8, 8, EncodedImageFormat.PNG), DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 64, 64)) }

        assertEquals(PictureDecode.Failed(DecodeFailure.SERVICE_DIED), outcome)
    }

    @Test
    fun `a child that never answers is killed at the timeout`() {
        lateinit var child: Process
        val hanging = ChildImageDecoder({ ProcessBuilder("sleep", "60").start().also { child = it } }, 300)

        val outcome = runBlocking { hanging.decode(solid(8, 8, EncodedImageFormat.PNG), DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 64, 64)) }

        assertEquals(PictureDecode.Failed(DecodeFailure.TIMEOUT), outcome)
        child.waitFor()
        assertFalse(child.isAlive)
    }

    @Test
    fun `a child that answers with something else than a reply is a bad reply`() {
        val babbling = ChildImageDecoder({ ProcessBuilder("sh", "-c", "head -c 64 /dev/zero").start() }, 5_000)

        val outcome = runBlocking { babbling.decode(solid(8, 8, EncodedImageFormat.PNG), DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 64, 64)) }

        assertEquals(PictureDecode.Failed(DecodeFailure.BAD_REPLY), outcome)
    }

    @Test
    fun `the decode leaves nothing in its folder but the JNA library the launcher put there`() {
        decode(solid(8, 8, EncodedImageFormat.PNG))

        assertEquals(emptyList<String>(), workDir.list().orEmpty().filter { it != "jnidispatch.dll" })
    }
}
