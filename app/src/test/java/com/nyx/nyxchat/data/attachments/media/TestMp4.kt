package com.nyx.nyxchat.data.attachments.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * MP4 files built and read in the tests, box by box, independently of `ContainerMetadataGuard`:
 * each case carries exactly the box, version or time it names, and a file the muxer wrote can be
 * read, patched or extended without the code under test.
 */
internal object TestMp4 {

    /** The boxes [boxes] descends into, with the bytes of their own fields before the first child. */
    private val CONTAINERS = mapOf(
        "moov" to 0, "trak" to 0, "mdia" to 0, "minf" to 0, "dinf" to 0, "stbl" to 0, "edts" to 0,
        "udta" to 0, "meta" to 4, "dref" to 8, "stsd" to 8, "mp4a" to 28, "avc1" to 78,
    )

    // building

    /** A box of [type] holding [payload]: a 32-bit size, the type, then the payload. */
    fun box(type: String, payload: ByteArray): ByteArray = ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray(Charsets.US_ASCII)).put(payload).array()

    /** A container of [type] holding [children] in order. */
    fun container(type: String, vararg children: ByteArray): ByteArray = box(type, concat(*children))

    /** A full box: [version], 24 bits of [flags], then [fields]. */
    fun fullBox(type: String, version: Int, fields: ByteArray, flags: Int = 0): ByteArray = box(type, byteArrayOf(version.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()) + fields)

    fun ftyp(): ByteArray = box("ftyp", "isom".toByteArray() + int(0x200) + "isommp41".toByteArray())

    /** Version 0 writes the times in 32 bits, version 1 in 64. */
    fun mvhd(version: Int = 0, creation: Long = 0, modification: Long = 0): ByteArray = fullBox("mvhd", version, times(version, creation, modification) + int(1_000) + duration(version, 5_000) + ByteArray(80))

    fun tkhd(version: Int = 0, creation: Long = 0, modification: Long = 0, trackId: Int = 1): ByteArray = fullBox("tkhd", version, times(version, creation, modification) + int(trackId) + int(0) + duration(version, 5_000) + ByteArray(60), flags = 3)

    fun mdhd(version: Int = 0, creation: Long = 0, modification: Long = 0): ByteArray = fullBox("mdhd", version, times(version, creation, modification) + int(16_000) + duration(version, 80_000) + ByteArray(4))

    /** An audio track as the muxer writes one: tkhd, then mdia with mdhd, hdlr and minf down to an `mp4a` sample entry. */
    fun audioTrak(version: Int = 0, tkhd: ByteArray = tkhd(version), mdhd: ByteArray = mdhd(version), sampleEntryExtra: ByteArray = ByteArray(0)): ByteArray = container(
        "trak",
        tkhd,
        container(
            "mdia",
            mdhd,
            fullBox("hdlr", 0, int(0) + "soun".toByteArray() + ByteArray(12) + "SoundHandle\u0000".toByteArray()),
            container(
                "minf",
                fullBox("smhd", 0, ByteArray(4)),
                container("dinf", fullBox("dref", 0, int(1) + fullBox("url ", 0, ByteArray(0), flags = 1))),
                container(
                    "stbl",
                    fullBox("stsd", 0, int(1) + box("mp4a", ByteArray(6) + short(1) + ByteArray(8) + short(1) + short(16) + ByteArray(4) + int(16_000 shl 16) + fullBox("esds", 0, ByteArray(27)) + sampleEntryExtra)),
                    fullBox("stts", 0, int(1) + int(4) + int(1_024)),
                    fullBox("stsc", 0, int(1) + int(1) + int(4) + int(1)),
                    fullBox("stsz", 0, int(0) + int(4) + int(16) + int(16) + int(16) + int(16)),
                    fullBox("stco", 0, int(1) + int(0)),
                ),
            ),
        ),
    )

    /**
     * A video track as the muxer writes one: tkhd, then mdia with mdhd, hdlr and minf down to an
     * `avc1` sample entry of [width] x [height] holding its avcC, a pasp and [sampleEntryExtra].
     */
    fun videoTrak(
        version: Int = 0,
        tkhd: ByteArray = tkhd(version, trackId = 1),
        mdhd: ByteArray = mdhd(version),
        width: Int = 1_280,
        height: Int = 720,
        sampleEntryExtra: ByteArray = ByteArray(0),
    ): ByteArray = container(
        "trak",
        tkhd,
        container(
            "mdia",
            mdhd,
            fullBox("hdlr", 0, int(0) + "vide".toByteArray() + ByteArray(12) + "VideoHandle\u0000".toByteArray()),
            container(
                "minf",
                fullBox("vmhd", 0, ByteArray(8), flags = 1),
                container("dinf", fullBox("dref", 0, int(1) + fullBox("url ", 0, ByteArray(0), flags = 1))),
                container(
                    "stbl",
                    fullBox(
                        "stsd",
                        0,
                        int(1) + box(
                            "avc1",
                            ByteArray(6) + short(1) + ByteArray(16) + short(width) + short(height) + int(0x0048_0000) + int(0x0048_0000) + int(0) + short(1) + ByteArray(32) + short(0x18) + short(-1) +
                                box("avcC", byteArrayOf(1, 0x42, 0xC0.toByte(), 0x1F, 0xFF.toByte(), 0xE1.toByte()) + short(4) + byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1F) + byteArrayOf(1) + short(2) + byteArrayOf(0x68, 0xCE.toByte())) +
                                box("pasp", int(1) + int(1)) + sampleEntryExtra,
                        ),
                    ),
                    fullBox("stts", 0, int(1) + int(4) + int(3_000)),
                    fullBox("stss", 0, int(1) + int(1)),
                    fullBox("stsc", 0, int(1) + int(1) + int(4) + int(1)),
                    fullBox("stsz", 0, int(0) + int(4) + int(32) + int(32) + int(32) + int(32)),
                    fullBox("stco", 0, int(1) + int(0)),
                ),
            ),
        ),
    )

    /** ftyp, moov with mvhd and [traks], then an mdat of [mdat]; every time zero unless given. */
    fun file(version: Int = 0, mvhd: ByteArray = mvhd(version), traks: List<ByteArray> = listOf(audioTrak(version)), mdat: ByteArray = ByteArray(64) { 7 }): ByteArray = concat(ftyp(), container("moov", mvhd, *traks.toTypedArray()), box("mdat", mdat))

    /**
     * A video as the transcoder's muxer lays it out with the streamable layout on: ftyp, moov with
     * a video and an audio track, the rest of the space kept for the moov as a zeroed `free` box,
     * then an mdat of [mdat] with a 64-bit size. Every time zero unless given.
     */
    fun streamableVideo(
        mvhd: ByteArray = mvhd(),
        traks: List<ByteArray> = listOf(videoTrak(), audioTrak(tkhd = tkhd(trackId = 2))),
        free: Int = 400,
        mdat: ByteArray = ByteArray(256) { 5 },
    ): ByteArray = concat(ftyp(), container("moov", mvhd, *traks.toTypedArray()), box("free", ByteArray(free)), largeMdat(mdat))

    /** An mdat of [payload] with a 64-bit size: a 32-bit size of 1, the type, then the size. */
    fun largeMdat(payload: ByteArray): ByteArray = ByteBuffer.allocate(16 + payload.size).putInt(1).put("mdat".toByteArray()).putLong(16L + payload.size).put(payload).array()

    // reading

    /** One box of a file: its path from the top (`moov/trak/tkhd`), where it starts and how long it is. */
    data class Box(val path: String, val offset: Int, val size: Long, val headerSize: Int) {
        val type: String get() = path.substringAfterLast('/')
    }

    /** Every box of [bytes], parents before their children, descending into the containers a muxer writes. */
    fun boxes(bytes: ByteArray): List<Box> = ArrayList<Box>().also { walk(bytes, 0, bytes.size, "", it) }

    /** The types of the top-level boxes of [bytes], in order. */
    fun topLevel(bytes: ByteArray): List<String> = boxes(bytes).filter { '/' !in it.path }.map { it.type }

    /**
     * Each track's samples, in file order, read where its tables put them: the chunk offsets of its
     * `stco` or `co64`, the samples per chunk of its `stsc` and the sizes of its `stsz`, as a
     * player's extractor reads them.
     */
    fun samples(bytes: ByteArray): List<List<ByteArray>> {
        val all = boxes(bytes)
        val buffer = ByteBuffer.wrap(bytes)
        return all.filter { it.path == "moov/trak" }.map { trak ->
            val inTrak = all.filter { it.path.startsWith("moov/trak/") && it.offset > trak.offset && it.offset < trak.offset + trak.size }
            fun content(type: String): Int = inTrak.single { it.type == type }.let { it.offset + it.headerSize }
            val chunks = inTrak.singleOrNull { it.type == "stco" }?.let {
                val at = it.offset + it.headerSize
                List(buffer.getInt(at + 4)) { index -> buffer.getInt(at + 8 + 4 * index).toLong() and 0xFFFF_FFFFL }
            } ?: content("co64").let { at -> List(buffer.getInt(at + 4)) { index -> buffer.getLong(at + 8 + 8 * index) } }
            // First chunk (from 1) and samples per chunk of each run of chunks
            val runs = content("stsc").let { at -> List(buffer.getInt(at + 4)) { index -> buffer.getInt(at + 8 + 12 * index) to buffer.getInt(at + 12 + 12 * index) } }
            val sizes = content("stsz").let { at ->
                val fixed = buffer.getInt(at + 4)
                List(buffer.getInt(at + 8)) { index -> if (fixed != 0) fixed else buffer.getInt(at + 12 + 4 * index) }
            }
            val samples = ArrayList<ByteArray>(sizes.size)
            for ((index, offset) in chunks.withIndex()) {
                var at = offset.toInt()
                repeat(runs.last { it.first <= index + 1 }.second) {
                    val size = sizes[samples.size]
                    samples += bytes.copyOfRange(at, at + size)
                    at += size
                }
            }
            check(samples.size == sizes.size) { "${samples.size} samples in the chunks, ${sizes.size} in stsz" }
            samples
        }
    }

    /** The creation and modification times of each [type] box (mvhd, tkhd or mdhd), in file order. */
    fun times(bytes: ByteArray, type: String): List<Pair<Long, Long>> = boxes(bytes).filter { it.type == type }.map { box ->
        val buffer = ByteBuffer.wrap(bytes, box.offset + box.headerSize, (box.size - box.headerSize).toInt())
        val version = buffer.get().toInt()
        buffer.position(buffer.position() + 3)
        if (version == 1) buffer.long to buffer.long else (buffer.int.toLong() and 0xFFFF_FFFFL) to (buffer.int.toLong() and 0xFFFF_FFFFL)
    }

    /** [bytes] with the creation time of the [index]th [type] box set to [creation] (version 0: 32 bits). */
    fun withCreationTime(bytes: ByteArray, type: String, creation: Long, index: Int = 0): ByteArray {
        val box = boxes(bytes).filter { it.type == type }[index]
        val patched = bytes.copyOf()
        val at = box.offset + box.headerSize + 4
        if (bytes[box.offset + box.headerSize].toInt() == 1) ByteBuffer.wrap(patched).putLong(at, creation) else ByteBuffer.wrap(patched).putInt(at, creation.toInt())
        return patched
    }

    /** [bytes] with the modification time of the [index]th [type] box set to [modification]. */
    fun withModificationTime(bytes: ByteArray, type: String, modification: Long, index: Int = 0): ByteArray {
        val box = boxes(bytes).filter { it.type == type }[index]
        val patched = bytes.copyOf()
        val version = bytes[box.offset + box.headerSize].toInt()
        val at = box.offset + box.headerSize + 4 + if (version == 1) 8 else 4
        if (version == 1) ByteBuffer.wrap(patched).putLong(at, modification) else ByteBuffer.wrap(patched).putInt(at, modification.toInt())
        return patched
    }

    /**
     * [bytes] with [child] added as the last child of the first box at [path], and the 32-bit sizes
     * of that box and of each box around it grown to match.
     */
    fun insertInto(bytes: ByteArray, path: String, child: ByteArray): ByteArray {
        val all = boxes(bytes)
        val target = all.first { it.path == path }
        val at = target.offset + target.size.toInt()
        val grown = concat(bytes.copyOfRange(0, at), child, bytes.copyOfRange(at, bytes.size))
        val buffer = ByteBuffer.wrap(grown)
        for (box in all.filter { it.offset <= target.offset && target.offset < it.offset + it.size }) {
            check(box.headerSize == 8) { "a box with a 64-bit size around the insertion" }
            buffer.putInt(box.offset, (box.size + child.size).toInt())
        }
        return grown
    }

    private fun walk(bytes: ByteArray, from: Int, to: Int, parent: String, out: MutableList<Box>) {
        var position = from
        while (position + 8 <= to) {
            val buffer = ByteBuffer.wrap(bytes)
            val size32 = buffer.getInt(position).toLong() and 0xFFFF_FFFFL
            val type = String(bytes, position + 4, 4, Charsets.ISO_8859_1)
            val (size, header) = when (size32) {
                1L -> buffer.getLong(position + 8) to 16
                0L -> (to - position).toLong() to 8
                else -> size32 to 8
            }
            val path = if (parent.isEmpty()) type else "$parent/$type"
            out += Box(path, position, size, header)
            CONTAINERS[type]?.let { fields -> walk(bytes, position + header + fields, position + size.toInt(), path, out) }
            position += size.toInt()
        }
    }

    fun concat(vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()

    private fun times(version: Int, creation: Long, modification: Long): ByteArray = if (version == 1) long(creation) + long(modification) else int(creation.toInt()) + int(modification.toInt())

    private fun duration(version: Int, value: Long): ByteArray = if (version == 1) long(value) else int(value.toInt())

    fun int(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun long(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()

    private fun short(value: Int): ByteArray = ByteBuffer.allocate(2).putShort(value.toShort()).array()
}
