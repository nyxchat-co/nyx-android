package com.nyx.nyxchat.data.attachments.media

import java.io.IOException
import java.nio.ByteBuffer

/** The one AAC track of a voice note: its AudioSpecificConfig, the access units in order, and the header's own figures. */
class VoiceTrack(
    val config: ByteArray,
    val frames: List<ByteArray>,
    /** The sample rate the AudioSpecificConfig names. */
    val sampleRate: Int,
    val channels: Int,
    /** The track's duration in the `mdhd` box, in milliseconds. */
    val durationMs: Long,
)

/**
 * Reads the `audio/mp4` a voice note travels in (`docs/protocols/attachments.md`): one AAC-LC track, the moov
 * before or after the mdat. It reads only what playback needs, from memory, and refuses a file whose boxes run
 * past its end, whose sample tables disagree, or that holds no AAC track, with an [IOException].
 */
object Mp4VoiceReader {
    fun read(file: ByteArray): VoiceTrack = try {
        parse(file)
    } catch (e: IndexOutOfBoundsException) {
        throw IOException("A box is shorter than its fields", e)
    }

    private fun parse(file: ByteArray): VoiceTrack {
        val buffer = ByteBuffer.wrap(file)
        val moov = children(buffer, 0, file.size).firstOrNull { it.type == "moov" } ?: throw IOException("No moov")
        val track = children(buffer, moov.content, moov.end).firstOrNull { it.type == "trak" } ?: throw IOException("No track")
        val mdia = child(buffer, track, "mdia")
        val (timescale, duration) = mediaHeader(buffer, child(buffer, mdia, "mdhd"))
        val stbl = child(buffer, child(buffer, mdia, "minf"), "stbl")
        val entry = audioSampleEntry(buffer, child(buffer, stbl, "stsd"))
        val config = entry.config
        if (config.size < 2 || config[0].toInt() shr 3 != AAC_LC || rateIndex(config) >= AdtsFraming.RATE_COUNT) throw IOException("Not an AAC-LC configuration")
        return VoiceTrack(config, samples(buffer, stbl), AdtsFraming.sampleRate(config), entry.channels, duration * MILLIS_PER_SECOND / timescale)
    }

    internal class Box(val type: String, val content: Int, val end: Int)

    private class AudioEntry(val channels: Int, val config: ByteArray)

    internal fun children(buffer: ByteBuffer, from: Int, end: Int): List<Box> {
        val boxes = mutableListOf<Box>()
        var at = from
        while (at + BOX_HEADER <= end) {
            val size = buffer.getInt(at).toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4) { buffer.get(at + 4 + it) }, Charsets.ISO_8859_1)
            val (header, length) = when (size) {
                0L -> BOX_HEADER to (end - at).toLong()
                1L -> if (at + EXTENDED_HEADER <= end) EXTENDED_HEADER to buffer.getLong(at + 8) else throw IOException("A box runs past its parent")
                else -> BOX_HEADER to size
            }
            if (length < header || length > end - at) throw IOException("A box runs past its parent")
            boxes += Box(type, at + header, at + length.toInt())
            at += length.toInt()
        }
        return boxes
    }

    internal fun child(buffer: ByteBuffer, parent: Box, type: String): Box = children(buffer, parent.content, parent.end).firstOrNull { it.type == type } ?: throw IOException("No $type box")

    internal fun mediaHeader(buffer: ByteBuffer, mdhd: Box): Pair<Long, Long> {
        val version = buffer.get(mdhd.content).toInt()
        val at = mdhd.content + 4
        val timescale: Long
        val duration: Long
        if (version == 1) {
            timescale = buffer.getInt(at + 16).toLong() and 0xFFFFFFFFL
            duration = buffer.getLong(at + 20)
        } else {
            timescale = buffer.getInt(at + 8).toLong() and 0xFFFFFFFFL
            duration = buffer.getInt(at + 12).toLong() and 0xFFFFFFFFL
        }
        if (timescale == 0L) throw IOException("A zero timescale")
        return timescale to duration
    }

    private fun audioSampleEntry(buffer: ByteBuffer, stsd: Box): AudioEntry {
        val first = stsd.content + 8
        val entry = children(buffer, first, stsd.end).firstOrNull() ?: throw IOException("No sample entry")
        if (entry.type != "mp4a") throw IOException("Not an AAC track")
        val channels = buffer.getShort(entry.content + 16).toInt() and 0xFFFF
        val esds = children(buffer, entry.content + AUDIO_ENTRY_FIELDS, entry.end).firstOrNull { it.type == "esds" } ?: throw IOException("No esds box")
        return AudioEntry(channels, decoderSpecificInfo(buffer, esds.content + 4, esds.end))
    }

    /** The AudioSpecificConfig inside the elementary stream descriptor that starts at [from]. */
    internal fun decoderSpecificInfo(buffer: ByteBuffer, from: Int, end: Int): ByteArray {
        var at = from
        while (at < end) {
            val tag = buffer.get(at++).toInt() and 0xFF
            var length = 0
            var lengthBytes = 0
            do {
                val next = buffer.get(at++).toInt() and 0xFF
                length = (length shl 7) or (next and 0x7F)
                if (++lengthBytes > MAX_LENGTH_BYTES) throw IOException("A descriptor length is too long")
            } while (next and 0x80 != 0 && at < end)
            if (length < 0 || length > end - at) throw IOException("A descriptor runs past its box")
            when (tag) {
                ES_DESCRIPTOR -> at += esDescriptorFields(buffer, at)
                DECODER_CONFIG -> at += DECODER_CONFIG_FIELDS
                DECODER_SPECIFIC_INFO -> return ByteArray(length).also { buffer.get(at, it) }
                else -> at += length
            }
        }
        throw IOException("No AudioSpecificConfig")
    }

    /** How many bytes of an elementary stream descriptor at [at] come before its nested descriptors: the id, the flags and what they announce. */
    private fun esDescriptorFields(buffer: ByteBuffer, at: Int): Int {
        val flags = buffer.get(at + 2).toInt() and 0xFF
        var size = ES_DESCRIPTOR_FIELDS
        if (flags and STREAM_DEPENDENCE != 0) size += 2
        if (flags and URL_PRESENT != 0) size += 1 + (buffer.get(at + size).toInt() and 0xFF)
        if (flags and OCR_PRESENT != 0) size += 2
        return size
    }

    private fun samples(buffer: ByteBuffer, stbl: Box): List<ByteArray> {
        val sizes = sampleSizes(buffer, child(buffer, stbl, "stsz"))
        if (sizes.any { it < 0 || it > MAX_FRAME_BYTES } || sizes.sumOf { it.toLong() } > buffer.limit()) throw IOException("Sample sizes the file cannot hold")
        val chunkOffsets = chunkOffsets(buffer, stbl)
        val runs = sampleToChunk(buffer, child(buffer, stbl, "stsc"))
        val frames = ArrayList<ByteArray>(sizes.size)
        var sample = 0
        var run = -1
        for ((index, offset) in chunkOffsets.withIndex()) {
            while (run + 1 < runs.size && runs[run + 1].firstChunk <= index + 1) run++
            val inChunk = runs.getOrNull(run)?.samplesPerChunk?.takeIf { it >= 0 } ?: throw IOException("A chunk without a run")
            var at = offset
            repeat(inChunk) {
                if (sample >= sizes.size) return frames
                val size = sizes[sample++]
                if (at < 0 || at + size > buffer.limit()) throw IOException("A sample runs past the file")
                frames += ByteArray(size).also { buffer.get(at.toInt(), it) }
                at += size
            }
        }
        if (sample != sizes.size) throw IOException("Fewer chunks than samples")
        return frames
    }

    internal fun sampleSizes(buffer: ByteBuffer, stsz: Box, maxSamples: Int = MAX_SAMPLES): IntArray {
        val fixed = buffer.getInt(stsz.content + 4)
        val count = buffer.getInt(stsz.content + 8)
        if (count !in 0..maxSamples || count.toLong() * (if (fixed == 0) 4 else 0) > stsz.end - stsz.content) throw IOException("A sample table longer than its box")
        return IntArray(count) { if (fixed != 0) fixed else buffer.getInt(stsz.content + 12 + it * 4) }
    }

    internal fun chunkOffsets(buffer: ByteBuffer, stbl: Box): LongArray {
        val children = children(buffer, stbl.content, stbl.end)
        val stco = children.firstOrNull { it.type == "stco" }
        val co64 = children.firstOrNull { it.type == "co64" }
        val box = stco ?: co64 ?: throw IOException("No chunk offsets")
        val count = buffer.getInt(box.content + 4)
        val width = if (stco != null) 4 else 8
        if (count < 0 || count.toLong() * width > box.end - box.content) throw IOException("A chunk table longer than its box")
        return LongArray(count) {
            val at = box.content + 8 + it * width
            if (stco != null) buffer.getInt(at).toLong() and 0xFFFFFFFFL else buffer.getLong(at)
        }
    }

    internal class Run(val firstChunk: Int, val samplesPerChunk: Int)

    internal fun sampleToChunk(buffer: ByteBuffer, stsc: Box): List<Run> {
        val count = buffer.getInt(stsc.content + 4)
        if (count < 0 || count.toLong() * 12 > stsc.end - stsc.content) throw IOException("A run table longer than its box")
        return List(count) { Run(buffer.getInt(stsc.content + 8 + it * 12), buffer.getInt(stsc.content + 12 + it * 12)) }
    }

    internal fun rateIndex(config: ByteArray): Int = ((config[0].toInt() and 7) shl 1) or ((config[1].toInt() shr 7) and 1)

    private const val BOX_HEADER = 8
    private const val EXTENDED_HEADER = 16
    private const val AAC_LC = 2
    private const val MAX_LENGTH_BYTES = 4
    private const val MAX_SAMPLES = 100_000
    private const val MAX_FRAME_BYTES = 8_184
    private const val AUDIO_ENTRY_FIELDS = 28
    private const val ES_DESCRIPTOR = 0x03
    private const val DECODER_CONFIG = 0x04
    private const val DECODER_SPECIFIC_INFO = 0x05
    private const val ES_DESCRIPTOR_FIELDS = 3
    private const val DECODER_CONFIG_FIELDS = 13
    private const val STREAM_DEPENDENCE = 0x80
    private const val URL_PRESENT = 0x40
    private const val OCR_PRESENT = 0x20
    private const val MILLIS_PER_SECOND = 1_000L
}
