package com.nyx.nyxchat.data.attachments.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The MP4 half of `ContainerMetadataGuard` (`docs/protocols/attachments.md`, "On the device"): the
 * creation and modification times in mvhd, and in every track's tkhd and mdhd, are zero in either
 * version of those boxes, and no `udta`, `meta` or `uuid` box sits anywhere in the tree. A file that
 * is cut off or does not parse is refused. The inputs are written box by box ([TestMp4]).
 */
class ContainerMetadataGuardMp4Test {

    @get:Rule
    val folder = TemporaryFolder()

    private fun check(bytes: ByteArray): GuardResult = ContainerMetadataGuard.checkMp4(write(bytes))

    private fun write(bytes: ByteArray): File = folder.newFile().apply { writeBytes(bytes) }

    // what passes

    @Test
    fun `should pass a file whose every time is zero, in version 0 boxes`() {
        assertEquals(GuardResult.Clean, check(TestMp4.file(version = 0)))
    }

    @Test
    fun `should pass a file whose every time is zero, in version 1 boxes`() {
        assertEquals(GuardResult.Clean, check(TestMp4.file(version = 1)))
    }

    @Test
    fun `should pass two tracks with zero times, a free box and an mdat with a 64-bit size`() {
        // Given - the layout the muxer writes, with its mdat first and the moov at the end
        val moov = TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak(), TestMp4.audioTrak(tkhd = TestMp4.tkhd(trackId = 2)))
        val file = TestMp4.concat(TestMp4.ftyp(), TestMp4.box("free", ByteArray(32)), TestMp4.largeMdat(ByteArray(100) { 9 }), moov)

        // When / Then
        assertEquals(GuardResult.Clean, check(file))
    }

    @Test
    fun `should pass a video in every layout the streamable muxer writes, the moov before or after the mdat`() {
        // Given - a video and an audio track, as the transcoder's muxer writes them
        val moov = TestMp4.container("moov", TestMp4.mvhd(), TestMp4.videoTrak(), TestMp4.audioTrak(tkhd = TestMp4.tkhd(trackId = 2)))
        val ftyp = TestMp4.ftyp()
        val free = TestMp4.box("free", ByteArray(400))
        val mdat = TestMp4.largeMdat(ByteArray(256) { 5 })
        val layouts = mapOf(
            "ftyp, moov, mdat" to TestMp4.concat(ftyp, moov, mdat),
            "ftyp, free, moov, mdat" to TestMp4.concat(ftyp, free, moov, mdat),
            // The moov in its reserve, and what is left of the reserve after it
            "ftyp, moov, free, mdat" to TestMp4.concat(ftyp, moov, free, mdat),
            // A moov that outgrew its reserve goes after the samples, the reserve left empty
            "ftyp, free, mdat, moov" to TestMp4.concat(ftyp, free, mdat, moov),
        )

        // When / Then
        for ((layout, file) in layouts) {
            assertEquals(layout, GuardResult.Clean, check(file))
        }
        assertEquals(GuardResult.Clean, check(TestMp4.streamableVideo()))
    }

    @Test
    fun `should refuse a time in the video track's tkhd or mdhd, and a udta in its sample entry`() {
        val tkhd = TestMp4.streamableVideo(traks = listOf(TestMp4.videoTrak(tkhd = TestMp4.tkhd(creation = 3_900_000_000))))
        val mdhd = TestMp4.streamableVideo(traks = listOf(TestMp4.videoTrak(mdhd = TestMp4.mdhd(modification = 9))))
        val udta = TestMp4.streamableVideo(traks = listOf(TestMp4.videoTrak(sampleEntryExtra = TestMp4.container("udta", TestMp4.box("©mod", "Pixel 9".toByteArray())))))

        assertEquals(GuardResult.Rejected("tkhd time"), check(tkhd))
        assertEquals(GuardResult.Rejected("mdhd time"), check(mdhd))
        assertEquals(GuardResult.Rejected("udta"), check(udta))
    }

    @Test
    fun `should refuse a free box that holds anything but zeros, wherever it sits`() {
        // Given - an earlier moov left in the reserve, with the clock in it, and a byte in a
        // free box inside the movie
        val moovLeftBehind = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak()), TestMp4.box("free", TestMp4.mvhd(creation = 3_900_000_000)), TestMp4.box("mdat", ByteArray(16)))
        val inMoov = TestMp4.insertInto(TestMp4.file(), "moov", TestMp4.box("free", ByteArray(64).also { it[63] = 1 }))
        val skip = TestMp4.concat(TestMp4.file(), TestMp4.box("skip", "Lavf61".toByteArray()))

        // When / Then
        assertEquals(GuardResult.Rejected("free"), check(moovLeftBehind))
        assertEquals(GuardResult.Rejected("free"), check(inMoov))
        assertEquals(GuardResult.Rejected("skip"), check(skip))
        // ...while an empty one, and one of zeros, pass
        assertEquals(GuardResult.Clean, check(TestMp4.concat(TestMp4.ftyp(), TestMp4.box("free", ByteArray(0)), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak()), TestMp4.box("mdat", ByteArray(8)))))
        assertEquals(GuardResult.Clean, check(TestMp4.insertInto(TestMp4.file(), "moov", TestMp4.box("skip", ByteArray(100_000)))))
    }

    @Test
    fun `should pass a last box whose size runs to the end of the file`() {
        // Given - an mdat of size 0, which the format reads as "to the end"
        val file = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak()), TestMp4.int(0), "mdat".toByteArray(), ByteArray(40))

        // When / Then
        assertEquals(GuardResult.Clean, check(file))
    }

    // the times

    @Test
    fun `should refuse a creation or a modification time in mvhd, in either version`() {
        for (version in 0..1) {
            val creation = TestMp4.file(version, mvhd = TestMp4.mvhd(version, creation = 3_800_000_000))
            val modification = TestMp4.file(version, mvhd = TestMp4.mvhd(version, modification = 1))

            assertEquals("version $version creation", GuardResult.Rejected("mvhd time"), check(creation))
            assertEquals("version $version modification", GuardResult.Rejected("mvhd time"), check(modification))
        }
    }

    @Test
    fun `should refuse a time in the tkhd or the mdhd of any track, in either version`() {
        for (version in 0..1) {
            val tkhd = TestMp4.file(version, traks = listOf(TestMp4.audioTrak(version), TestMp4.audioTrak(version, tkhd = TestMp4.tkhd(version, modification = 42, trackId = 2))))
            val mdhd = TestMp4.file(version, traks = listOf(TestMp4.audioTrak(version, mdhd = TestMp4.mdhd(version, creation = 42))))

            assertEquals("version $version tkhd", GuardResult.Rejected("tkhd time"), check(tkhd))
            assertEquals("version $version mdhd", GuardResult.Rejected("mdhd time"), check(mdhd))
        }
    }

    @Test
    fun `should refuse a time in only the upper half of a version 1 time`() {
        // Given - a 64-bit time whose low 32 bits are zero
        val file = TestMp4.file(1, mvhd = TestMp4.mvhd(1, creation = 1L shl 32))

        // When / Then
        assertEquals(GuardResult.Rejected("mvhd time"), check(file))
    }

    @Test
    fun `should refuse a version of mvhd, tkhd or mdhd that it cannot read`() {
        val mvhd = TestMp4.file(mvhd = TestMp4.fullBox("mvhd", 2, ByteArray(108)))
        val tkhd = TestMp4.file(traks = listOf(TestMp4.audioTrak(tkhd = TestMp4.fullBox("tkhd", 2, ByteArray(92)))))

        assertEquals(GuardResult.Rejected("mvhd version"), check(mvhd))
        assertEquals(GuardResult.Rejected("tkhd version"), check(tkhd))
    }

    // the metadata boxes

    @Test
    fun `should refuse a udta, meta or uuid box at any depth`() {
        val udta = TestMp4.container("udta", TestMp4.box("©xyz", "+48.8577+002.2950/".toByteArray()))
        val meta = TestMp4.fullBox("meta", 0, TestMp4.fullBox("hdlr", 0, ByteArray(20)))
        val uuid = TestMp4.box("uuid", ByteArray(16) + "<x:xmpmeta/>".toByteArray())
        val file = TestMp4.file()

        val cases = mapOf(
            "udta at the top" to (TestMp4.concat(file, udta) to "udta"),
            "udta in moov" to (TestMp4.insertInto(file, "moov", udta) to "udta"),
            "udta in a track" to (TestMp4.insertInto(file, "moov/trak", udta) to "udta"),
            "meta in moov" to (TestMp4.insertInto(file, "moov", meta) to "meta"),
            "meta in minf" to (TestMp4.insertInto(file, "moov/trak/mdia/minf", meta) to "meta"),
            "meta in the sample table" to (TestMp4.insertInto(file, "moov/trak/mdia/minf/stbl", meta) to "meta"),
            "uuid at the top" to (TestMp4.concat(file, uuid) to "uuid"),
            "uuid in a track" to (TestMp4.insertInto(file, "moov/trak", uuid) to "uuid"),
        )
        for ((case, input) in cases) {
            assertEquals(case, GuardResult.Rejected(input.second), check(input.first))
        }
    }

    @Test
    fun `should refuse a udta inside the audio sample entry`() {
        // Given - the box after the esds, inside the mp4a entry
        val udta = TestMp4.container("udta", TestMp4.box("name", "Pixel".toByteArray()))
        val file = TestMp4.file(traks = listOf(TestMp4.audioTrak(sampleEntryExtra = udta)))

        // When / Then
        assertEquals(GuardResult.Rejected("udta"), check(file))
    }

    // what does not parse

    @Test
    fun `should refuse a file cut off at any point`() {
        val whole = TestMp4.file()
        for (length in 0 until whole.size) {
            val result = check(whole.copyOf(length))

            assertTrue("cut at $length: $result", result is GuardResult.Rejected)
        }
    }

    @Test
    fun `should refuse a file that does not start with ftyp`() {
        val file = TestMp4.file()
        val ftyp = TestMp4.ftyp()
        val moovFirst = file.copyOfRange(ftyp.size, file.size) + ftyp

        assertEquals(GuardResult.Rejected("no ftyp"), check(moovFirst))
    }

    @Test
    fun `should refuse a file with no moov, no mvhd, no track, a track without its headers, or no mdat`() {
        val noMoov = TestMp4.concat(TestMp4.ftyp(), TestMp4.box("mdat", ByteArray(8)))
        val noMdat = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak()))
        val noMvhd = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.audioTrak()))
        val noTrack = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd()))
        val noTkhd = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.container("trak", TestMp4.container("mdia", TestMp4.mdhd()))))
        val noMdhd = TestMp4.concat(TestMp4.ftyp(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.container("trak", TestMp4.tkhd(), TestMp4.container("mdia"))))
        val twoMoov = TestMp4.concat(TestMp4.file(), TestMp4.container("moov", TestMp4.mvhd(), TestMp4.audioTrak()))

        assertEquals(GuardResult.Rejected("no moov"), check(noMoov))
        assertEquals(GuardResult.Rejected("no mdat"), check(noMdat))
        assertEquals(GuardResult.Rejected("no mvhd"), check(noMvhd))
        assertEquals(GuardResult.Rejected("no track"), check(noTrack))
        assertEquals(GuardResult.Rejected("no tkhd"), check(noTkhd))
        assertEquals(GuardResult.Rejected("no mdhd"), check(noMdhd))
        assertEquals(GuardResult.Rejected("second moov"), check(twoMoov))
    }

    @Test
    fun `should refuse a box shorter than its header or longer than its parent`() {
        // Given - a child of moov whose size runs past moov's end, and a box that claims 4 bytes
        val file = TestMp4.file()
        val mvhd = TestMp4.boxes(file).first { it.type == "mvhd" }
        val overrun = file.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(mvhd.offset, 100_000) }
        val tooShort = file.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(mvhd.offset, 4) }

        // When / Then
        assertNotEquals(GuardResult.Clean, check(overrun))
        assertEquals(GuardResult.Rejected("malformed box"), check(overrun))
        assertEquals(GuardResult.Rejected("malformed box"), check(tooShort))
    }

    @Test
    fun `should refuse a sample entry it does not know`() {
        // Given - the mp4a entry renamed
        val file = TestMp4.file()
        val entry = TestMp4.boxes(file).first { it.type == "mp4a" }
        val renamed = file.copyOf().also { "lpcm".toByteArray().copyInto(it, entry.offset + 4) }

        // When / Then
        assertEquals(GuardResult.Rejected("sample entry"), check(renamed))
    }

    @Test
    fun `should refuse something that is not an MP4 at all`() {
        assertTrue(check("not a movie at all, just text".toByteArray()) is GuardResult.Rejected)
        assertTrue(check(ByteArray(0)) is GuardResult.Rejected)
    }
}
