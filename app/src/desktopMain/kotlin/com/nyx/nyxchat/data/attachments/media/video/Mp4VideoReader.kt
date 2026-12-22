package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.media.AdtsFraming
import com.nyx.nyxchat.data.attachments.media.Mp4MoovFirst
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Where the samples of one track are and when they play: [offsets] and [sizes] of each in the file, in decode order, with the time each
 * is decoded at ([dtsUs]) and shown at ([ptsUs], after the track's edit list), in microseconds. [syncs] are the samples
 * that start a run that decodes alone, in order; null when every sample does.
 */
class SampleTable(val offsets: LongArray, val sizes: IntArray, val dtsUs: LongArray, val ptsUs: LongArray, val syncs: IntArray?) {
    val count: Int get() = sizes.size
}

/** The one H.264 track: its parameter sets, the size of the length that starts each NAL unit, the coded size, and the turn a player gives the frame. */
class AvcTrack(
    val sps: List<ByteArray>,
    val pps: List<ByteArray>,
    val nalLengthSize: Int,
    val codedWidth: Int,
    val codedHeight: Int,
    /** The clockwise turn, 0, 90, 180 or 270, from the track header's matrix. */
    val rotation: Int,
    val samples: SampleTable,
) {
    val displayWidth: Int get() = if (rotation % 180 == 0) codedWidth else codedHeight
    val displayHeight: Int get() = if (rotation % 180 == 0) codedHeight else codedWidth

    /**
     * The sample a run from [targetUs] starts at: the last sync sample shown at or before it whose first slice is an IDR picture, or the
     * first sample when none is.
     */
    fun idrAtOrBefore(source: RandomBytes, targetUs: Long, current: () -> Boolean = { true }): Int {
        val syncs = samples.syncs ?: IntArray(samples.count) { it }
        var low = 0
        var high = syncs.size - 1
        var found = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (samples.ptsUs[syncs[middle]] <= targetUs) {
                found = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        for (index in found downTo 0) {
            if (!current()) return 0
            if (startsWithIdr(source, syncs[index])) return syncs[index]
        }
        return 0
    }

    private fun startsWithIdr(source: RandomBytes, sample: Int): Boolean {
        val size = samples.sizes[sample]
        val start = samples.offsets[sample]
        val header = ByteArray(nalLengthSize + 1)
        var at = 0L
        var units = 0
        while (units++ < MAX_NAL_UNITS_LOOKED_AT && at < MAX_BYTES_LOOKED_AT && at + header.size <= size) {
            source.read(start + at, header, 0, header.size)
            var length = 0L
            for (i in 0 until nalLengthSize) length = (length shl 8) or (header[i].toLong() and 0xFF)
            val type = header[nalLengthSize].toInt() and NAL_TYPE_MASK
            if (type in FIRST_SLICE..IDR_SLICE) return type == IDR_SLICE
            at += nalLengthSize + length
        }
        return false
    }

    private companion object {
        const val NAL_TYPE_MASK = 0x1F
        const val FIRST_SLICE = 1
        const val IDR_SLICE = 5

        /** How much of a sample is read to find its first slice: parameter sets and SEI come first, and a file that pads past this has no seek point there. */
        const val MAX_NAL_UNITS_LOOKED_AT = 16
        const val MAX_BYTES_LOOKED_AT = 4_096
    }
}

/** The one AAC-LC track, its AudioSpecificConfig and the frames' places and times. */
class AacTrack(val config: ByteArray, val sampleRate: Int, val channels: Int, val samples: SampleTable)

/** What playback needs of an MP4: the video, the sound when there is one a player can play, and the length in milliseconds. */
class Mp4Video(val video: AvcTrack, val audio: AacTrack?, val durationMs: Long)

/**
 * Reads the structure of an H.264 video's MP4 through positional reads (`docs/protocols/attachments.md`): the moov, which
 * it holds in memory, and nothing else. It refuses a file, with an [IOException], whose boxes run past their parents or the
 * file, whose moov is larger than [Mp4MoovFirst.MAX_MOOV_BYTES], whose coded sides pass [MAX_SIDE], that has more than
 * [MAX_SAMPLES] samples or a sample larger than [MAX_SAMPLE_BYTES], whose sample tables disagree, whose first video track is not H.264,
 * or that has none, whose parameter set gives another size than its sample entry, that runs past [MAX_DURATION_MS] or has a sample time that
 * does not fit (a [TooLongException] for the length). An audio track that is not AAC-LC, or has more than two channels, is left out: the video then plays without sound.
 */
object Mp4VideoReader {

    /** A video that runs longer than [MAX_DURATION_MS]. */
    class TooLongException : IOException("The video is longer than the player takes")

    fun read(source: RandomBytes): Mp4Video = try {
        parse(source)
    } catch (e: IndexOutOfBoundsException) {
        throw IOException("A box is shorter than its fields", e)
    } catch (e: EOFException) {
        throw IOException("The file ends inside a box", e)
    } catch (e: ArithmeticException) {
        throw IOException("A time that does not fit", e)
    }

    private fun parse(source: RandomBytes): Mp4Video {
        val moov = readMoov(source)
        val buffer = ByteBuffer.wrap(moov)
        var video: AvcTrack? = null
        var videoTimescale = 0L
        var videoDuration = 0L
        var shift = 0L
        var audio: AacTrack? = null
        for (track in Mp4VoiceReader.children(buffer, 0, moov.size).filter { it.type == "trak" }) {
            val mdia = Mp4VoiceReader.child(buffer, track, "mdia")
            val handler = String(moov, Mp4VoiceReader.child(buffer, mdia, "hdlr").content + HANDLER_TYPE, 4, Charsets.ISO_8859_1)
            when {
                handler == "vide" && video == null -> {
                    val (timescale, duration) = Mp4VoiceReader.mediaHeader(buffer, Mp4VoiceReader.child(buffer, mdia, "mdhd"))
                    shift = firstMediaTime(buffer, track)
                    video = avcTrack(source, buffer, track, mdia, timescale, shift)
                    videoTimescale = timescale
                    videoDuration = duration
                }
                handler == "soun" && audio == null -> audio = aacTrack(source, buffer, track, mdia)
            }
        }
        val avc = video ?: throw IOException("No video track")
        val durationMs = Math.multiplyExact(Math.subtractExact(videoDuration, shift), MILLIS_PER_SECOND) / videoTimescale
        if (durationMs > MAX_DURATION_MS) throw TooLongException()
        return Mp4Video(avc, audio, durationMs.coerceAtLeast(1))
    }

    /** The content of the moov box of [source], held in memory. */
    private fun readMoov(source: RandomBytes): ByteArray {
        val header = ByteArray(LARGE_HEADER)
        var position = 0L
        var boxes = 0
        while (position < source.size) {
            if (++boxes > MAX_TOP_LEVEL_BOXES || source.size - position < HEADER) throw IOException("Not an MP4")
            source.read(position, header, 0, HEADER)
            val buffer = ByteBuffer.wrap(header)
            val (size, headerSize) = when (val size32 = buffer.getInt(0).toLong() and UINT32_MAX) {
                1L -> {
                    if (source.size - position < LARGE_HEADER) throw IOException("A box runs past the file")
                    source.read(position + HEADER, header, HEADER, LARGE_HEADER - HEADER)
                    buffer.getLong(HEADER) to LARGE_HEADER
                }
                0L -> (source.size - position) to HEADER
                else -> size32 to HEADER
            }
            if (size < headerSize || size > source.size - position) throw IOException("A box runs past the file")
            if (String(header, 4, 4, Charsets.ISO_8859_1) == "moov") {
                if (size > Mp4MoovFirst.MAX_MOOV_BYTES) throw IOException("The moov is too large")
                return ByteArray((size - headerSize).toInt()).also { source.read(position + headerSize, it, 0, it.size) }
            }
            position += size
        }
        throw IOException("No moov")
    }

    private fun avcTrack(source: RandomBytes, buffer: ByteBuffer, track: Mp4VoiceReader.Box, mdia: Mp4VoiceReader.Box, timescale: Long, shift: Long): AvcTrack {
        val stbl = Mp4VoiceReader.child(buffer, Mp4VoiceReader.child(buffer, mdia, "minf"), "stbl")
        val stsd = Mp4VoiceReader.child(buffer, stbl, "stsd")
        val entry = Mp4VoiceReader.children(buffer, stsd.content + FULL_BOX_AND_COUNT, stsd.end).firstOrNull() ?: throw IOException("No sample entry")
        if (entry.type != "avc1") throw IOException("Not H.264")
        val width = buffer.getShort(entry.content + VISUAL_SIZE_OFFSET).toInt() and 0xFFFF
        val height = buffer.getShort(entry.content + VISUAL_SIZE_OFFSET + 2).toInt() and 0xFFFF
        if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE) throw IOException("A frame size the player does not take")
        val avcC = Mp4VoiceReader.children(buffer, entry.content + VISUAL_ENTRY_FIELDS, entry.end).firstOrNull { it.type == "avcC" } ?: throw IOException("No avcC box")
        val (sps, pps, lengthSize) = parameterSets(buffer, avcC)
        if (H264Sps.shownSize(sps[0]) != width to height) throw IOException("The parameter set does not say the size of the sample entry")
        val samples = sampleTable(buffer, stbl, timescale, shift, source.size)
        return AvcTrack(sps, pps, lengthSize, width, height, rotation(buffer, Mp4VoiceReader.child(buffer, track, "tkhd")), samples)
    }

    private fun aacTrack(source: RandomBytes, buffer: ByteBuffer, track: Mp4VoiceReader.Box, mdia: Mp4VoiceReader.Box): AacTrack? {
        val stbl = Mp4VoiceReader.child(buffer, Mp4VoiceReader.child(buffer, mdia, "minf"), "stbl")
        val stsd = Mp4VoiceReader.child(buffer, stbl, "stsd")
        val entry = Mp4VoiceReader.children(buffer, stsd.content + FULL_BOX_AND_COUNT, stsd.end).firstOrNull()
        if (entry == null || entry.type != "mp4a") return null
        val channels = buffer.getShort(entry.content + AUDIO_CHANNELS_OFFSET).toInt() and 0xFFFF
        val esds = Mp4VoiceReader.children(buffer, entry.content + AUDIO_ENTRY_FIELDS, entry.end).firstOrNull { it.type == "esds" } ?: return null
        val config = Mp4VoiceReader.decoderSpecificInfo(buffer, esds.content + 4, esds.end)
        if (channels !in 1..2 || config.size < 2 || config[0].toInt() shr 3 != AAC_LC || Mp4VoiceReader.rateIndex(config) >= AdtsFraming.RATE_COUNT) return null
        val (timescale, _) = Mp4VoiceReader.mediaHeader(buffer, Mp4VoiceReader.child(buffer, mdia, "mdhd"))
        return AacTrack(config, AdtsFraming.sampleRate(config), channels, sampleTable(buffer, stbl, timescale, firstMediaTime(buffer, track), source.size))
    }

    private fun parameterSets(buffer: ByteBuffer, avcC: Mp4VoiceReader.Box): Triple<List<ByteArray>, List<ByteArray>, Int> {
        if (avcC.end - avcC.content < AVCC_FIXED) throw IOException("An avcC box that is too short")
        val lengthSize = (buffer.get(avcC.content + 4).toInt() and 3) + 1
        if (lengthSize == 3) throw IOException("A NAL length size the player does not take")
        var at = avcC.content + 5
        fun sets(count: Int): List<ByteArray> = List(count) {
            if (at + 2 > avcC.end) throw IOException("A parameter set runs past its box")
            val length = buffer.getShort(at).toInt() and 0xFFFF
            if (length == 0 || length > MAX_PARAMETER_SET_BYTES || at + 2 + length > avcC.end) throw IOException("A parameter set the player does not take")
            ByteArray(length).also { buffer.get(at + 2, it) }.also { at += 2 + length }
        }
        val sps = sets(buffer.get(at++).toInt() and 0x1F)
        if (at >= avcC.end) throw IOException("An avcC box without picture parameter sets")
        val pps = sets(buffer.get(at++).toInt() and 0xFF)
        if (sps.isEmpty() || pps.isEmpty()) throw IOException("An avcC box without parameter sets")
        return Triple(sps, pps, lengthSize)
    }

    /** The clockwise turn of the track header's matrix: its a, b, c and d of 16.16, as a quarter turn; anything else is refused. */
    private fun rotation(buffer: ByteBuffer, tkhd: Mp4VoiceReader.Box): Int {
        val matrix = tkhd.content + if (buffer.get(tkhd.content).toInt() == 1) MATRIX_V1 else MATRIX_V0
        if (matrix + MATRIX_BYTES > tkhd.end) throw IOException("A tkhd box that is too short")
        val abcd = intArrayOf(buffer.getInt(matrix), buffer.getInt(matrix + 4), buffer.getInt(matrix + 12), buffer.getInt(matrix + 16))
        return when (abcd.toList()) {
            listOf(ONE, 0, 0, ONE) -> 0
            listOf(0, ONE, -ONE, 0) -> 90
            listOf(-ONE, 0, 0, -ONE) -> 180
            listOf(0, -ONE, ONE, 0) -> 270
            else -> throw IOException("A turn the player does not take")
        }
    }

    /** The samples of the track whose `stbl` is [stbl], times in microseconds with [shift] ticks of the timescale taken off, as its edit list does. */
    private fun sampleTable(buffer: ByteBuffer, stbl: Mp4VoiceReader.Box, timescale: Long, shift: Long, fileSize: Long): SampleTable {
        val sizes = Mp4VoiceReader.sampleSizes(buffer, Mp4VoiceReader.child(buffer, stbl, "stsz"), MAX_SAMPLES)
        if (sizes.isEmpty()) throw IOException("A track without samples")
        if (sizes.any { it <= 0 || it > MAX_SAMPLE_BYTES }) throw IOException("A sample the player does not take")
        val offsets = offsets(buffer, stbl, sizes)
        for (index in sizes.indices) if (offsets[index] < 0 || offsets[index] > fileSize - sizes[index]) throw IOException("A sample runs past the file")

        val dts = decodeTimes(buffer, Mp4VoiceReader.child(buffer, stbl, "stts"), sizes.size)
        val children = Mp4VoiceReader.children(buffer, stbl.content, stbl.end)
        val composition = children.firstOrNull { it.type == "ctts" }?.let { compositionOffsets(buffer, it, sizes.size) }
        val dtsUs = LongArray(sizes.size) { microseconds(dts[it], shift, timescale) }
        val ptsUs = LongArray(sizes.size) { microseconds(Math.addExact(dts[it], composition?.get(it) ?: 0L), shift, timescale) }
        val syncs = children.firstOrNull { it.type == "stss" }?.let { syncSamples(buffer, it, sizes.size) }
        return SampleTable(offsets, sizes, dtsUs, ptsUs, syncs)
    }

    /** [ticks] of [timescale] with [shift] taken off, in microseconds; a time before the start by more than [MAX_LEAD_US] or past [MAX_DURATION_MS] is refused. */
    private fun microseconds(ticks: Long, shift: Long, timescale: Long): Long {
        val time = Math.multiplyExact(Math.subtractExact(ticks, shift), MICROS_PER_SECOND) / timescale
        if (time < -MAX_LEAD_US || time > MAX_DURATION_MS * MICROS_PER_MILLI) throw IOException("A sample time the player does not take")
        return time
    }

    private fun offsets(buffer: ByteBuffer, stbl: Mp4VoiceReader.Box, sizes: IntArray): LongArray {
        val chunkOffsets = Mp4VoiceReader.chunkOffsets(buffer, stbl)
        val runs = Mp4VoiceReader.sampleToChunk(buffer, Mp4VoiceReader.child(buffer, stbl, "stsc"))
        val offsets = LongArray(sizes.size)
        var sample = 0
        var run = -1
        for ((index, chunk) in chunkOffsets.withIndex()) {
            while (run + 1 < runs.size && runs[run + 1].firstChunk <= index + 1) run++
            val inChunk = runs.getOrNull(run)?.samplesPerChunk?.takeIf { it >= 0 } ?: throw IOException("A chunk without a run")
            var at = chunk
            repeat(inChunk) {
                if (sample >= sizes.size) return offsets
                offsets[sample] = at
                at += sizes[sample++]
            }
        }
        if (sample != sizes.size) throw IOException("Fewer chunks than samples")
        return offsets
    }

    /** The decoding time of each of [count] samples, in the track's timescale, from the `stts` box. */
    private fun decodeTimes(buffer: ByteBuffer, stts: Mp4VoiceReader.Box, count: Int): LongArray {
        val entries = buffer.getInt(stts.content + 4)
        if (entries < 0 || entries.toLong() * 8 > stts.end - stts.content - FULL_BOX_AND_COUNT) throw IOException("A time table longer than its box")
        val times = LongArray(count)
        var sample = 0
        var time = 0L
        for (entry in 0 until entries) {
            val runLength = buffer.getInt(stts.content + FULL_BOX_AND_COUNT + entry * 8)
            val delta = buffer.getInt(stts.content + FULL_BOX_AND_COUNT + entry * 8 + 4).toLong() and UINT32_MAX
            if (runLength < 0 || runLength > count - sample) throw IOException("The time table has more samples than the size table")
            repeat(runLength) {
                times[sample++] = time
                time = Math.addExact(time, delta)
            }
        }
        if (sample != count) throw IOException("The time table has fewer samples than the size table")
        return times
    }

    /** The composition offset of each of [count] samples from the `ctts` box, in the track's timescale; read signed whichever the version. */
    private fun compositionOffsets(buffer: ByteBuffer, ctts: Mp4VoiceReader.Box, count: Int): LongArray {
        val entries = buffer.getInt(ctts.content + 4)
        if (entries < 0 || entries.toLong() * 8 > ctts.end - ctts.content - FULL_BOX_AND_COUNT) throw IOException("A composition table longer than its box")
        val offsets = LongArray(count)
        var sample = 0
        for (entry in 0 until entries) {
            val runLength = buffer.getInt(ctts.content + FULL_BOX_AND_COUNT + entry * 8)
            val offset = buffer.getInt(ctts.content + FULL_BOX_AND_COUNT + entry * 8 + 4).toLong()
            if (runLength < 0 || runLength > count - sample) throw IOException("The composition table has more samples than the size table")
            repeat(runLength) { offsets[sample++] = offset }
        }
        return offsets
    }

    /** The media time the first edit of [track] starts at, which the first sample shown is at; 0 for a track without an edit list. */
    private fun firstMediaTime(buffer: ByteBuffer, track: Mp4VoiceReader.Box): Long {
        val edts = Mp4VoiceReader.children(buffer, track.content, track.end).firstOrNull { it.type == "edts" } ?: return 0
        val elst = Mp4VoiceReader.children(buffer, edts.content, edts.end).firstOrNull { it.type == "elst" } ?: return 0
        val wide = buffer.get(elst.content).toInt() == 1
        val entries = buffer.getInt(elst.content + 4)
        val entrySize = if (wide) 20 else 12
        if (entries < 0 || entries.toLong() * entrySize > elst.end - elst.content - FULL_BOX_AND_COUNT) throw IOException("An edit list longer than its box")
        for (entry in 0 until entries) {
            val at = elst.content + FULL_BOX_AND_COUNT + entry * entrySize
            val mediaTime = if (wide) buffer.getLong(at + 8) else buffer.getInt(at + 4).toLong()
            if (mediaTime >= 0) return mediaTime
        }
        return 0
    }

    private fun syncSamples(buffer: ByteBuffer, stss: Mp4VoiceReader.Box, count: Int): IntArray {
        val entries = buffer.getInt(stss.content + 4)
        if (entries < 0 || entries.toLong() * 4 > stss.end - stss.content - FULL_BOX_AND_COUNT) throw IOException("A sync table longer than its box")
        var last = 0
        return IntArray(entries) {
            val number = buffer.getInt(stss.content + FULL_BOX_AND_COUNT + it * 4)
            if (number <= last || number > count) throw IOException("A sync table that does not rise")
            last = number
            number - 1
        }
    }

    private const val HEADER = 8
    private const val LARGE_HEADER = 16
    private const val UINT32_MAX = 0xFFFF_FFFFL
    private const val FULL_BOX_AND_COUNT = 8
    private const val HANDLER_TYPE = 8
    private const val VISUAL_SIZE_OFFSET = 24
    private const val VISUAL_ENTRY_FIELDS = 78
    private const val AUDIO_ENTRY_FIELDS = 28
    private const val AUDIO_CHANNELS_OFFSET = 16
    private const val AVCC_FIXED = 7
    private const val MAX_PARAMETER_SET_BYTES = 4_096
    private const val MATRIX_V0 = 40
    private const val MATRIX_V1 = 52
    private const val MATRIX_BYTES = 36
    private const val ONE = 0x10000
    private const val AAC_LC = 2
    private const val MAX_TOP_LEVEL_BOXES = 64
    private const val MILLIS_PER_SECOND = 1_000L
    private const val MICROS_PER_SECOND = 1_000_000L
    private const val MICROS_PER_MILLI = 1_000L

    /** How far before the first shown picture a sample may be decoded or played: the delay of B-frames and the priming of AAC. */
    private const val MAX_LEAD_US = 10_000_000L

    /** The most a coded side may be: 2048 px, past the 1080p of a phone's best output. */
    const val MAX_SIDE = 2_048

    const val MAX_SAMPLES = 1_000_000

    /** The longest video the descriptor takes: 3 h. */
    const val MAX_DURATION_MS = 10_800_000L

    /** The most one access unit may be: 8 MiB. */
    const val MAX_SAMPLE_BYTES = 8 * 1024 * 1024
}
