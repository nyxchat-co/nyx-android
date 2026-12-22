package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer

/**
 * [Mp4MoovFirst] (`docs/protocols/attachments.md`, "On the device": a video plays while it downloads only with its moov
 * ahead of its samples), on files Media3's own muxers wrote: the transcoder's, whose 400 000-byte
 * moov reserve a long video's sample tables outgrow, and the plain `Mp4Muxer` with its moov at the
 * end. Every sample is read back where the moved moov says it is ([TestMp4.samples]), and the
 * guard still passes the file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class Mp4MoovFirstTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `should move the moov of a 15-minute 60 fps video ahead of its samples, every sample where the moov says`() {
        // Given - the transcoder's muxer fed the longest video it takes, at a phone camera's 60 fps
        val file = TestRecordings.muxStreamable(newFile(), seconds = 900, fps = 60)
        val written = file.readBytes()
        // ...whose moov outgrew Media3's reserve, so that Media3 wrote it after the samples
        assertEquals(listOf("ftyp", "free", "mdat", "moov"), TestMp4.topLevel(written))
        assertTrue(top(written, "moov").size > 400_000)
        val before = TestMp4.samples(written)
        assertEquals(listOf(54_000, TestRecordings.audioFrames(900, 60)), before.map { it.size })

        // When
        val moovFirst = Mp4MoovFirst.moveMoovFirst(file, {})

        // Then - ftyp, moov, mdat, the reserve gone
        assertTrue(moovFirst)
        val rewritten = file.readBytes()
        assertEquals(listOf("ftyp", "moov", "mdat"), TestMp4.topLevel(rewritten))
        assertEquals(written.size - top(written, "free").size, rewritten.size.toLong())
        // ...every sample read where the moved moov puts it, and the rest of the moov as it was
        assertSameSamples(before, TestMp4.samples(rewritten))
        assertArrayEquals(content(written, "mdat"), content(rewritten, "mdat"))
        assertArrayEquals(moovWithoutChunkOffsets(written), moovWithoutChunkOffsets(rewritten))
        // ...and the guard passes it
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(file))
    }

    @Test
    fun `should leave a moov that fits its reserve where it is`() {
        // Given - ten seconds, whose moov the transcoder's muxer writes ahead of the samples
        val file = TestRecordings.muxStreamable(newFile(), seconds = 10, fps = 30)
        val written = file.readBytes()
        assertEquals(listOf("ftyp", "moov", "free", "mdat"), TestMp4.topLevel(written))

        // When
        val moovFirst = Mp4MoovFirst.moveMoovFirst(file, { error("nothing to move") })

        // Then
        assertTrue(moovFirst)
        assertArrayEquals(written, file.readBytes())
    }

    @Test
    fun `should move a moov written after the samples with nothing between the ftyp and the mdat`() {
        // Given - ftyp, mdat, moov: the samples move up by the whole moov, less than their own
        // length, so that the old and the new place overlap across many pieces
        val file = TestRecordings.muxMoovLast(newFile(), seconds = 20, fps = 30, frameBytes = 64)
        val written = file.readBytes()
        assertEquals(listOf("ftyp", "mdat", "moov"), TestMp4.topLevel(written))
        assertTrue(top(written, "moov").size < top(written, "mdat").size - 4 * 4_096)
        val before = TestMp4.samples(written)

        // When
        assertTrue(Mp4MoovFirst.moveMoovFirst(file, {}, chunkBytes = 4_096))

        // Then
        val rewritten = file.readBytes()
        assertEquals(listOf("ftyp", "moov", "mdat"), TestMp4.topLevel(rewritten))
        assertEquals(written.size, rewritten.size)
        assertSameSamples(before, TestMp4.samples(rewritten))
        assertArrayEquals(moovWithoutChunkOffsets(written), moovWithoutChunkOffsets(rewritten))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(file))
    }

    @Test
    fun `should move the samples down when the padding ahead of them is larger than the moov`() {
        // Given - ftyp, 200 000 bytes of free, mdat, a moov of a few kilobytes: the samples move
        // down by less than their own length, so that the old and the new place overlap
        val file = TestRecordings.muxMoovLast(newFile(), seconds = 20, fps = 30, freeAfterFtyp = 200_000, frameBytes = 512)
        val written = file.readBytes()
        assertEquals(listOf("ftyp", "free", "mdat", "moov"), TestMp4.topLevel(written))
        val down = top(written, "free").size - top(written, "moov").size
        assertTrue(down in 1 until top(written, "mdat").size - 4 * 4_096)
        val before = TestMp4.samples(written)

        // When
        assertTrue(Mp4MoovFirst.moveMoovFirst(file, {}, chunkBytes = 4_096))

        // Then
        val rewritten = file.readBytes()
        assertEquals(listOf("ftyp", "moov", "mdat"), TestMp4.topLevel(rewritten))
        assertEquals(written.size - top(written, "free").size, rewritten.size.toLong())
        assertSameSamples(before, TestMp4.samples(rewritten))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(file))
    }

    @Test
    fun `should run the checkpoint before each piece of the samples it moves, and stop when it throws`() {
        // Given
        val file = TestRecordings.muxMoovLast(newFile(), seconds = 20, fps = 30)
        val pieces = (top(file.readBytes(), "mdat").size + 4_095) / 4_096
        var checks = 0

        // When - every piece moved
        assertTrue(Mp4MoovFirst.moveMoovFirst(file, { checks++ }, chunkBytes = 4_096))

        // Then
        assertEquals(pieces.toInt(), checks)

        // Given / When - the third checkpoint stops the move
        val stopped = TestRecordings.muxMoovLast(newFile(), seconds = 20, fps = 30)
        checks = 0
        val thrown = runCatching { Mp4MoovFirst.moveMoovFirst(stopped, { if (++checks == 3) throw IllegalStateException("Session not usable") }, chunkBytes = 4_096) }.exceptionOrNull()

        // Then - its exception goes on, and nothing more is moved
        assertEquals("Session not usable", thrown?.message)
        assertEquals(3, checks)
    }

    @Test
    fun `should refuse a layout the muxer does not write, and leave the file as it was`() {
        val base = TestRecordings.muxMoovLast(newFile(), seconds = 2, fps = 30).readBytes()
        val mdat = top(base, "mdat")
        val moov = top(base, "moov")
        val ftypEnd = top(base, "ftyp").size.toInt()
        val cases = mapOf(
            "a box after the moov" to TestMp4.concat(base, TestMp4.box("free", ByteArray(16))),
            "two mdats" to TestMp4.concat(base.copyOfRange(0, moov.offset), TestMp4.box("mdat", ByteArray(16)), base.copyOfRange(moov.offset, base.size)),
            "a box other than padding before the mdat" to TestMp4.concat(base.copyOfRange(0, ftypEnd), TestMp4.box("uuid", ByteArray(16)), base.copyOfRange(ftypEnd, base.size)),
            "no ftyp first" to TestMp4.concat(TestMp4.box("free", ByteArray(8)), base),
            "no moov" to base.copyOfRange(0, moov.offset),
            "no mdat" to TestMp4.concat(base.copyOfRange(0, ftypEnd), base.copyOfRange(moov.offset, base.size)),
            "a chunk offset outside the mdat" to withFirstChunkOffset(base, mdat.offset.toLong()),
            "a chunk offset past the mdat" to withFirstChunkOffset(base, mdat.offset + mdat.size + 1),
            "a track with no chunk offsets" to withFirstChunkOffsetsRenamed(base, "co6x"),
            "a truncated file" to base.copyOf(base.size - 1),
            "an empty file" to ByteArray(0),
        )
        for ((case, bytes) in cases) {
            val file = newFile().apply { writeBytes(bytes) }

            assertFalse(case, Mp4MoovFirst.moveMoovFirst(file, { error("$case: nothing to move") }))
            assertArrayEquals(case, bytes, file.readBytes())
        }
    }

    private fun newFile(): File = File(folder.newFolder(), "out.mp4")

    private fun top(bytes: ByteArray, type: String): TestMp4.Box = TestMp4.boxes(bytes).single { it.path == type }

    /** What the top-level box of [type] holds, after its header. */
    private fun content(bytes: ByteArray, type: String): ByteArray = top(bytes, type).let { bytes.copyOfRange(it.offset + it.headerSize, it.offset + it.size.toInt()) }

    /** The moov's bytes with the entries of every `stco` and `co64` zeroed: what moving the samples leaves as it was. */
    private fun moovWithoutChunkOffsets(bytes: ByteArray): ByteArray {
        val moov = top(bytes, "moov")
        val copy = bytes.copyOfRange(moov.offset, moov.offset + moov.size.toInt())
        for (table in TestMp4.boxes(bytes).filter { it.type == "stco" || it.type == "co64" }) {
            copy.fill(0, table.offset - moov.offset + table.headerSize + 8, table.offset - moov.offset + table.size.toInt())
        }
        return copy
    }

    /** The first track's chunk offsets: a `co64`, as Media3's muxer writes every one, or an `stco`. */
    private fun firstChunkOffsets(bytes: ByteArray): TestMp4.Box = TestMp4.boxes(bytes).first { it.type == "co64" || it.type == "stco" }

    /** [bytes] with the first chunk offset of the first track set to [offset]. */
    private fun withFirstChunkOffset(bytes: ByteArray, offset: Long): ByteArray {
        val table = firstChunkOffsets(bytes)
        val at = table.offset + table.headerSize + 8
        return bytes.copyOf().also { if (table.type == "co64") ByteBuffer.wrap(it).putLong(at, offset) else ByteBuffer.wrap(it).putInt(at, offset.toInt()) }
    }

    /** [bytes] with the first track's chunk offsets renamed to [type], which nothing reads as chunk offsets. */
    private fun withFirstChunkOffsetsRenamed(bytes: ByteArray, type: String): ByteArray {
        val table = firstChunkOffsets(bytes)
        return bytes.copyOf().also { type.toByteArray(Charsets.US_ASCII).copyInto(it, table.offset + 4) }
    }

    private fun assertSameSamples(expected: List<List<ByteArray>>, actual: List<List<ByteArray>>) {
        assertEquals(expected.map { it.size }, actual.map { it.size })
        for ((track, samples) in expected.withIndex()) {
            // Each sample is its own, so one read from the wrong place shows
            assertEquals("track $track", samples.size, samples.map { it.toList() }.toSet().size)
            for ((index, sample) in samples.withIndex()) assertArrayEquals("track $track, sample $index", sample, actual[track][index])
        }
    }
}
