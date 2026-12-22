package com.nyx.nyxchat.desktop.media

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.io.IOException

internal interface MfReadWrite : Library {
    fun MFCreateSourceReaderFromURL(url: WString, attributes: Pointer?, reader: PointerByReference): Int

    fun MFCreateSinkWriterFromURL(url: WString, byteStream: Pointer?, attributes: Pointer?, writer: PointerByReference): Int
}

private val mfReadWrite by lazy { Native.load("mfreadwrite", MfReadWrite::class.java) }

private val ADVANCED_VIDEO_PROCESSING = guid("0f81da2c-b537-4672-a8b2-a681b17307a3")
private val DISABLE_THROTTLING = guid("08b845d8-2b74-4afe-9d53-be16d2d5ae4f")
private val ENABLE_HARDWARE_TRANSFORMS = guid("a634a91c-822b-41b9-a494-4de4643612b0")
private val AVG_BITRATE = guid("20332624-fb0d-4d9e-bd0d-cbf6786c102e")
private val MPEG2_PROFILE = guid("ad76a80b-2d5c-4e0b-b375-64e520137036")
private val PIXEL_ASPECT_RATIO = guid("c6376a1e-8d0a-4027-be45-6d9a0ad39bb6")
private val VIDEO_ROTATION = guid("c380465d-2271-428c-9b83-ecea3b4a85c1")
private val TRANSFER_FUNCTION = guid("5fb0fce9-be5c-4935-a811-ec838f8eed93")
private val PD_DURATION = guid("6c990d33-bb8e-477a-8598-0d5d96fcd88a")
private val H264_ENCODER = guid("6ca50344-051a-4ded-9779-a43305165e35")

private const val FIRST_VIDEO_STREAM = 0xFFFFFFFC.toInt()
private const val FIRST_AUDIO_STREAM = 0xFFFFFFFD.toInt()
private const val ALL_STREAMS = 0xFFFFFFFE.toInt()
private const val MEDIA_SOURCE = 0xFFFFFFFF.toInt()
private const val END_OF_STREAM = 0x2
private const val TRANSFER_2084 = 15
private const val TRANSFER_HLG = 16
private const val H264_HIGH_PROFILE = 100
private const val FALLBACK_FRAME_RATE = 30
private const val AAC_BYTES_PER_SECOND = 16_000
private const val PROPVARIANT_BYTES = 24L
private const val VT_UI8 = 21
private const val PCM_BITS = 16
private const val PCM_CHANNELS = 2

private const val SET_STREAM_SELECTION = 4
private const val GET_NATIVE_MEDIA_TYPE = 5
private const val SET_CURRENT_MEDIA_TYPE = 7
private const val GET_CURRENT_MEDIA_TYPE = 6
private const val READ_SAMPLE = 9
private const val GET_PRESENTATION_ATTRIBUTE = 12
private const val ADD_STREAM = 3
private const val SET_INPUT_MEDIA_TYPE = 4
private const val BEGIN_WRITING = 5
private const val WRITE_SAMPLE = 6
private const val FINALIZE = 11

/** What the probe of a picked file found: the coded size, the clockwise turn, the length, and whether it is high dynamic range. */
internal class WindowsProbe(val width: Int, val height: Int, val rotation: Int, val durationMs: Long, val hdr: Boolean)

/**
 * The Windows end of the video pipeline (`docs/protocols/attachments.md`): Media Foundation's source reader and sink writer, which read
 * any container and codec Windows has and write the H.264 and AAC MP4 Nyx sends. They run in the transcode child, in an AppContainer
 * that may read the one file copied beside it and write its own folder, and nowhere else.
 */
internal object MediaFoundationTranscode {
    private val nv12 = NV12.getByteArray(0, 16)

    /** Whether this Windows has the H.264 decoder and encoder MFTs; a Windows N edition without the Media Feature Pack has neither. */
    fun codecs(): Pair<Boolean, Boolean> {
        val decoder = exists(H264_DECODER)
        val encoder = exists(H264_ENCODER)
        return decoder to encoder
    }

    private fun exists(clsid: Pointer): Boolean = try {
        Transform(clsid).use { true }
    } catch (e: IOException) {
        false
    }

    fun probe(path: String): WindowsProbe = Session().use { session ->
        val reader = session.reader(path, advanced = false)
        val type = nativeType(reader, FIRST_VIDEO_STREAM) ?: throw IOException("The file has no video")
        val size = type.getLong(FRAME_SIZE) ?: throw IOException("The video has no size")
        val transfer = type.getInt(TRANSFER_FUNCTION)
        val duration = LongByReference()
        val variant = Memory(PROPVARIANT_BYTES).also { it.clear() }
        ok(reader.call(GET_PRESENTATION_ATTRIBUTE, MEDIA_SOURCE, PD_DURATION, variant), "GetPresentationAttribute")
        if (variant.getShort(0).toInt() != VT_UI8) throw IOException("The length is not a number")
        duration.value = variant.getLong(8)
        WindowsProbe(
            width = (size ushr 32).toInt(),
            height = size.toInt(),
            rotation = (type.getInt(VIDEO_ROTATION) ?: 0).let { if (it in setOf(0, 90, 180, 270)) it else 0 },
            durationMs = duration.value / HNS_PER_MILLI,
            hdr = transfer == TRANSFER_2084 || transfer == TRANSFER_HLG,
        )
    }

    /**
     * Reads [source], the video at [width] by [height] in its coded orientation as NV12 and the sound as 16-bit stereo PCM, and writes
     * [output]: H.264 High at [bitRate], with the turn of the source in its header, and AAC-LC at 128 kbit/s when there is sound.
     */
    fun transcode(source: String, output: String, width: Int, height: Int, bitRate: Int) = Session().use { session ->
        val reader = session.reader(source, advanced = true)
        val nativeVideo = nativeType(reader, FIRST_VIDEO_STREAM) ?: throw IOException("The file has no video")
        val nativeAudio = nativeType(reader, FIRST_AUDIO_STREAM)
        ok(reader.call(SET_STREAM_SELECTION, ALL_STREAMS, 0), "SetStreamSelection")
        ok(reader.call(SET_STREAM_SELECTION, FIRST_VIDEO_STREAM, 1), "SetStreamSelection")
        if (nativeAudio != null) ok(reader.call(SET_STREAM_SELECTION, FIRST_AUDIO_STREAM, 1), "SetStreamSelection")
        val rate = nativeVideo.getLong(FRAME_RATE) ?: packed(FALLBACK_FRAME_RATE, 1)

        val wanted = session.type().also {
            it.setGuid(MAJOR_TYPE, VIDEO)
            it.setGuid(SUBTYPE, NV12)
            it.setLong(FRAME_SIZE, packed(width, height))
            it.setInt(INTERLACE_MODE, PROGRESSIVE)
        }
        ok(reader.call(SET_CURRENT_MEDIA_TYPE, FIRST_VIDEO_STREAM, null, wanted.pointer), "SetCurrentMediaType")
        val sound = nativeAudio?.let { audioTypes(session, it) }
        if (sound != null) ok(reader.call(SET_CURRENT_MEDIA_TYPE, FIRST_AUDIO_STREAM, null, sound.first.pointer), "SetCurrentMediaType")

        val writer = session.writer(output)
        val videoOut = session.type().also {
            it.setGuid(MAJOR_TYPE, VIDEO)
            it.setGuid(SUBTYPE, H264)
            it.setInt(AVG_BITRATE, bitRate)
            it.setLong(FRAME_SIZE, packed(width, height))
            it.setLong(FRAME_RATE, rate)
            it.setLong(PIXEL_ASPECT_RATIO, packed(1, 1))
            it.setInt(INTERLACE_MODE, PROGRESSIVE)
            it.setInt(MPEG2_PROFILE, H264_HIGH_PROFILE)
            nativeVideo.getInt(VIDEO_ROTATION)?.let { turn -> it.setInt(VIDEO_ROTATION, turn) }
        }
        val videoIndex = addStream(writer, videoOut)
        val videoIn = currentType(reader, FIRST_VIDEO_STREAM)
        ok(writer.call(SET_INPUT_MEDIA_TYPE, videoIndex, videoIn.pointer, null), "SetInputMediaType")
        val audioIndex = sound?.let { addStream(writer, it.second).also { index -> ok(writer.call(SET_INPUT_MEDIA_TYPE, index, currentType(reader, FIRST_AUDIO_STREAM).pointer, null), "SetInputMediaType") } }
        ok(writer.call(BEGIN_WRITING), "BeginWriting")

        var videoDone = false
        var audioDone = audioIndex == null
        var videoAt = 0L
        var audioAt = 0L
        while (!videoDone || !audioDone) {
            val takeVideo = !videoDone && (audioDone || videoAt <= audioAt)
            val stream = if (takeVideo) FIRST_VIDEO_STREAM else FIRST_AUDIO_STREAM
            val flags = IntByReference()
            val time = LongByReference()
            val sample = PointerByReference()
            ok(reader.call(READ_SAMPLE, stream, 0, IntByReference(), flags, time, sample), "ReadSample")
            val got = sample.value?.let { Com(it) }
            try {
                if (got != null) ok(writer.call(WRITE_SAMPLE, if (takeVideo) videoIndex else checkNotNull(audioIndex), got.pointer), "WriteSample")
            } finally {
                got?.release()
            }
            if (flags.value and END_OF_STREAM != 0) {
                if (takeVideo) videoDone = true else audioDone = true
            } else if (takeVideo) {
                videoAt = time.value
            } else {
                audioAt = time.value
            }
        }
        ok(writer.call(FINALIZE), "Finalize")
    }

    private fun nativeType(reader: Com, stream: Int): Com? {
        val out = PointerByReference()
        return if (reader.call(GET_NATIVE_MEDIA_TYPE, stream, 0, out) >= 0) Com(out.value) else null
    }

    private fun currentType(reader: Com, stream: Int): Com {
        val out = PointerByReference()
        ok(reader.call(GET_CURRENT_MEDIA_TYPE, stream, out), "GetCurrentMediaType")
        return Com(out.value)
    }

    private fun addStream(writer: Com, type: Com): Int {
        val index = IntByReference()
        ok(writer.call(ADD_STREAM, type.pointer, index), "AddStream")
        return index.value
    }

    /** The reader's PCM type for the sound and the writer's AAC type: stereo, at 48 kHz when the source is and 44.1 kHz otherwise. */
    private fun audioTypes(session: Session, native: Com): Pair<Com, Com> {
        val rate = if (native.getInt(SAMPLE_RATE) == 48_000) 48_000 else 44_100
        val pcm = session.type().also {
            it.setGuid(MAJOR_TYPE, AUDIO)
            it.setGuid(SUBTYPE, PCM)
            it.setInt(SAMPLE_RATE, rate)
            it.setInt(CHANNELS, PCM_CHANNELS)
            it.setInt(BITS_PER_SAMPLE, PCM_BITS)
            it.setInt(BLOCK_ALIGNMENT, PCM_CHANNELS * PCM_BITS / Byte.SIZE_BITS)
            it.setInt(BYTES_PER_SECOND, rate * PCM_CHANNELS * PCM_BITS / Byte.SIZE_BITS)
        }
        val aac = session.type().also {
            it.setGuid(MAJOR_TYPE, AUDIO)
            it.setGuid(SUBTYPE, AAC)
            it.setInt(SAMPLE_RATE, rate)
            it.setInt(CHANNELS, PCM_CHANNELS)
            it.setInt(BITS_PER_SAMPLE, PCM_BITS)
            it.setInt(BYTES_PER_SECOND, AAC_BYTES_PER_SECOND)
            it.setInt(BLOCK_ALIGNMENT, 1)
            it.setInt(AAC_PAYLOAD_TYPE, 0)
            it.setInt(AAC_PROFILE_LEVEL, AAC_LC_LEVEL_2)
        }
        return pcm to aac
    }

    private const val HNS_PER_MILLI = 10_000L

    /** Media Foundation and COM for the length of one operation, and the objects made in it. */
    private class Session : AutoCloseable {
        private val made = ArrayList<Com>()

        init {
            ole32.CoInitializeEx(null, COM_MULTITHREADED)
            ok(mfPlat.MFStartup(MF_VERSION, 0), "MFStartup")
        }

        fun type(): Com = created("MFCreateMediaType", mfPlat::MFCreateMediaType).also { made += it }

        private fun attributes(vararg flags: Pair<Pointer, Int>): Com {
            val com = created("MFCreateAttributes") { mfPlat.MFCreateAttributes(it, flags.size) }.also { made += it }
            flags.forEach { (key, value) -> com.setInt(key, value) }
            return com
        }

        /** A source reader of [path]; with [advanced], the video processor scales and converts what the decoder makes, and no hardware is used. */
        fun reader(path: String, advanced: Boolean): Com {
            val flags: Array<Pair<Pointer, Int>> = if (advanced) arrayOf(ADVANCED_VIDEO_PROCESSING to 1, ENABLE_HARDWARE_TRANSFORMS to 0) else emptyArray()
            val attributes = attributes(*flags)
            return created("MFCreateSourceReaderFromURL") { mfReadWrite.MFCreateSourceReaderFromURL(WString(path), attributes.pointer, it) }.also { made += it }
        }

        /** A sink writer of [path], an MP4 by its extension, without throttling and without hardware transforms. */
        fun writer(path: String): Com {
            val attributes = attributes(DISABLE_THROTTLING to 1, ENABLE_HARDWARE_TRANSFORMS to 0)
            return created("MFCreateSinkWriterFromURL") { mfReadWrite.MFCreateSinkWriterFromURL(WString(path), null, attributes.pointer, it) }.also { made += it }
        }

        override fun close() {
            made.asReversed().forEach { it.release() }
            mfPlat.MFShutdown()
        }
    }
}
