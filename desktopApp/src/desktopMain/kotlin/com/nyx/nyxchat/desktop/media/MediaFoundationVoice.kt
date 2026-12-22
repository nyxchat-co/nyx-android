package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.EncodedAudioSink
import com.nyx.nyxchat.data.attachments.media.VoiceEncoder
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import com.nyx.nyxchat.data.attachments.media.voiceNoteConfig
import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal interface Ole32 : Library {
    fun CoInitializeEx(reserved: Pointer?, options: Int): Int

    fun CoCreateInstance(clsid: Pointer, outer: Pointer?, context: Int, iid: Pointer, instance: PointerByReference): Int
}

internal interface MfPlat : Library {
    fun MFStartup(version: Int, flags: Int): Int

    fun MFShutdown(): Int

    fun MFCreateMediaType(type: PointerByReference): Int

    fun MFCreateAttributes(attributes: PointerByReference, initialSize: Int): Int

    fun MFCreateSample(sample: PointerByReference): Int

    fun MFCreateMemoryBuffer(bytes: Int, buffer: PointerByReference): Int
}

internal val ole32 by lazy { Native.load("ole32", Ole32::class.java) }
internal val mfPlat by lazy { Native.load("mfplat", MfPlat::class.java) }

internal fun guid(text: String): Memory {
    val parts = text.split("-")
    return Memory(16).apply {
        setInt(0, parts[0].toLong(16).toInt())
        setShort(4, parts[1].toInt(16).toShort())
        setShort(6, parts[2].toInt(16).toShort())
        (parts[3] + parts[4]).chunked(2).forEachIndexed { i, hex -> setByte(8L + i, hex.toInt(16).toByte()) }
    }
}

internal val MAJOR_TYPE = guid("48eba18e-f8c9-4687-bf11-0a74c9f96a8f")
internal val SUBTYPE = guid("f7e34c9a-42e8-4714-b74b-cb29d72c35e5")
internal val CHANNELS = guid("37e48bf5-645e-4c5b-89de-ada9e29b696a")
internal val SAMPLE_RATE = guid("5faeeae7-0290-4c31-9e8a-c534f68d9dba")
internal val BYTES_PER_SECOND = guid("1aab75c8-cfef-451c-ab95-ac034b8e1731")
internal val BLOCK_ALIGNMENT = guid("322de230-9eeb-43bd-ab7a-ff412251541d")
internal val BITS_PER_SAMPLE = guid("f2deb57f-40fa-4764-aa33-ed4f2d1ff669")
internal val AAC_PAYLOAD_TYPE = guid("bfbabe79-7434-4d1c-94f0-72a3b9e17188")
internal val AAC_PROFILE_LEVEL = guid("7632f0e6-9538-4d61-acda-ea29c8c14456")
internal val USER_DATA = guid("b6bc765f-4c3b-40a4-bd51-2535b66fe09d")
internal val AUDIO = guid("73647561-0000-0010-8000-00aa00389b71")
internal val AAC = guid("00001610-0000-0010-8000-00aa00389b71")
internal val PCM = guid("00000001-0000-0010-8000-00aa00389b71")
internal val AAC_ENCODER = guid("93af0c51-2275-45d2-a35b-f2ba21caed00")
internal val AAC_DECODER = guid("32d186a7-218f-4c75-8876-dd77273a8999")
internal val TRANSFORM = guid("bf94c121-5b05-4e6f-8000-ba598961414d")

internal const val MF_VERSION = 0x20070
internal const val COM_MULTITHREADED = 0
internal const val IN_PROCESS_SERVER = 1
internal const val AAC_LC_LEVEL_2 = 0x29
internal const val HNS_PER_SECOND = 10_000_000L
private const val MICROS_PER_SECOND = 1_000_000L
private const val SAMPLES_PER_FRAME = VoiceNoteDecoder.SAMPLES_PER_FRAME
internal const val OUTPUT_BUFFER_BYTES = 16_384
internal const val NEED_MORE_INPUT = 0xC00D6D72.toInt()
internal const val STREAM_CHANGE = 0xC00D6D61.toInt()
internal const val NOT_ACCEPTING = 0xC00D36B5.toInt()
internal const val MESSAGE_DRAIN = 1
internal const val MESSAGE_BEGIN_STREAMING = 0x10000000
internal const val MESSAGE_END_OF_STREAM = 0x10000002
internal const val MESSAGE_START_OF_STREAM = 0x10000003
internal const val STALL_LIMIT = 1_000

/** A COM object called through its vtable: [slot] counts from `IUnknown::QueryInterface` as 0. */
internal class Com(val pointer: Pointer) {
    fun call(slot: Int, vararg arguments: Any?): Int {
        val function = Function.getFunction(pointer.getPointer(0).getPointer(slot.toLong() * Native.POINTER_SIZE), Function.ALT_CONVENTION)
        return function.invokeInt(arrayOf<Any?>(pointer, *arguments))
    }

    fun release() {
        call(RELEASE)
    }

    fun setInt(key: Pointer, value: Int) = ok(call(SET_UINT32, key, value), "SetUINT32")

    fun setGuid(key: Pointer, value: Pointer) = ok(call(SET_GUID, key, value), "SetGUID")

    fun setBlob(key: Pointer, value: ByteArray) = ok(call(SET_BLOB, key, Memory(value.size.toLong()).also { it.write(0, value, 0, value.size) }, value.size), "SetBlob")

    fun setLong(key: Pointer, value: Long) = ok(call(SET_UINT64, key, value), "SetUINT64")

    fun getLong(key: Pointer): Long? {
        val value = LongByReference()
        return if (call(GET_UINT64, key, value) >= 0) value.value else null
    }

    fun getInt(key: Pointer): Int? {
        val value = IntByReference()
        return if (call(GET_UINT32, key, value) >= 0) value.value else null
    }

    fun getGuid(key: Pointer): ByteArray? {
        val value = Memory(16)
        return if (call(GET_GUID, key, value) >= 0) value.getByteArray(0, 16) else null
    }

    private companion object {
        const val RELEASE = 2
        const val GET_UINT32 = 7
        const val GET_UINT64 = 8
        const val GET_GUID = 10
        const val SET_UINT32 = 21
        const val SET_UINT64 = 22
        const val SET_GUID = 24
        const val SET_BLOB = 26
    }
}

internal fun ok(result: Int, what: String) {
    if (result < 0) throw IOException("Media Foundation failed at $what: 0x${result.toUInt().toString(16)}")
}

internal fun created(what: String, create: (PointerByReference) -> Int): Com {
    val out = PointerByReference()
    ok(create(out), what)
    return Com(out.value)
}

/** One AAC encoder or decoder of Windows, the `IMFTransform` with the calls both need. */
internal class Transform(clsid: Pointer) : AutoCloseable {
    private val com: Com

    init {
        ole32.CoInitializeEx(null, COM_MULTITHREADED)
        ok(mfPlat.MFStartup(MF_VERSION, 0), "MFStartup")
        com = created("CoCreateInstance") { ole32.CoCreateInstance(clsid, null, IN_PROCESS_SERVER, TRANSFORM, it) }
    }

    fun mediaType(subtype: Pointer, rate: Int, bits: Int, bytesPerSecond: Int, blockAlignment: Int, channels: Int = 1): Com = created("MFCreateMediaType", mfPlat::MFCreateMediaType).also {
        it.setGuid(MAJOR_TYPE, AUDIO)
        it.setGuid(SUBTYPE, subtype)
        it.setInt(SAMPLE_RATE, rate)
        it.setInt(CHANNELS, channels)
        it.setInt(BITS_PER_SAMPLE, bits)
        it.setInt(BYTES_PER_SECOND, bytesPerSecond)
        it.setInt(BLOCK_ALIGNMENT, blockAlignment)
    }

    fun setInputType(type: Com) = ok(com.call(SET_INPUT_TYPE, 0, type.pointer, 0), "SetInputType")

    fun setOutputType(type: Com) = ok(com.call(SET_OUTPUT_TYPE, 0, type.pointer, 0), "SetOutputType")

    /** The types the transform offers for its output, in its own order. */
    fun outputTypes(): Sequence<Com> = generateSequence(0) { it + 1 }
        .map { index ->
            val out = PointerByReference()
            if (com.call(GET_OUTPUT_AVAILABLE_TYPE, 0, index, out) >= 0) Com(out.value) else null
        }
        .takeWhile { it != null }
        .filterNotNull()

    fun message(type: Int) = ok(com.call(PROCESS_MESSAGE, type, 0L), "ProcessMessage")

    /** Queues [data]; false when the transform wants its output taken first. */
    fun input(data: ByteArray, timeHns: Long): Boolean {
        val buffer = created("MFCreateMemoryBuffer") { mfPlat.MFCreateMemoryBuffer(data.size, it) }
        val bytes = PointerByReference()
        ok(buffer.call(LOCK, bytes, null, null), "Lock")
        bytes.value.write(0, data, 0, data.size)
        ok(buffer.call(UNLOCK), "Unlock")
        ok(buffer.call(SET_CURRENT_LENGTH, data.size), "SetCurrentLength")
        val sample = created("MFCreateSample", mfPlat::MFCreateSample)
        try {
            ok(sample.call(ADD_BUFFER, buffer.pointer), "AddBuffer")
            ok(sample.call(SET_SAMPLE_TIME, timeHns), "SetSampleTime")
            val result = com.call(PROCESS_INPUT, 0, sample.pointer, 0)
            if (result == NOT_ACCEPTING) return false
            ok(result, "ProcessInput")
            return true
        } finally {
            sample.release()
            buffer.release()
        }
    }

    /** Hands [consume] every output that is ready; [onTypeChange] runs when the transform changes its output type. */
    fun output(onTypeChange: () -> Unit, consume: (ByteArray) -> Unit) = outputTimed(onTypeChange) { bytes, _ -> consume(bytes) }

    /** As [output], with the time of each output in 100 ns units. */
    fun outputTimed(onTypeChange: () -> Unit, consume: (ByteArray, Long) -> Unit) {
        repeat(TYPE_CHANGE_LIMIT) {
            if (!pull(consume)) return
            onTypeChange()
        }
        throw IOException("Media Foundation kept changing its output type")
    }

    /** Takes every output that is ready, with buffers sized for the current output type; true when the transform asks for a new type instead. */
    private fun pull(consume: (ByteArray, Long) -> Unit): Boolean {
        val info = Memory(OUTPUT_INFO_BYTES.toLong())
        ok(com.call(GET_OUTPUT_STREAM_INFO, 0, info), "GetOutputStreamInfo")
        val provides = info.getInt(0) and PROVIDES_SAMPLES != 0
        val size = maxOf(info.getInt(4), OUTPUT_BUFFER_BYTES)
        val outputs = Memory(OUTPUT_STRUCT_BYTES.toLong())
        repeat(STALL_LIMIT) {
            // A decoder wants an empty sample for every call: one that already holds a picture makes the next call fail.
            val own = if (provides) null else created("MFCreateSample", mfPlat::MFCreateSample)
            val buffer = if (provides) null else created("MFCreateMemoryBuffer") { mfPlat.MFCreateMemoryBuffer(size, it) }
            try {
                if (own != null && buffer != null) ok(own.call(ADD_BUFFER, buffer.pointer), "AddBuffer")
                outputs.clear()
                if (own != null) outputs.setPointer(8, own.pointer)
                val result = com.call(PROCESS_OUTPUT, 0, 1, outputs, IntByReference())
                if (result == NEED_MORE_INPUT) return false
                if (result == STREAM_CHANGE || outputs.getInt(16) and FORMAT_CHANGE != 0) return true
                ok(result, "ProcessOutput flags=0x${info.getInt(0).toString(16)} cb=${info.getInt(4)} status=0x${outputs.getInt(16).toString(16)} iter=$it")
                val produced = outputs.getPointer(8) ?: return@repeat
                val sample = Com(produced)
                try {
                    val contiguous = created("ConvertToContiguousBuffer") { sample.call(CONVERT_TO_CONTIGUOUS, it) }
                    val bytes = PointerByReference()
                    val length = IntByReference()
                    ok(contiguous.call(LOCK, bytes, null, length), "Lock")
                    val time = LongByReference()
                    if (sample.call(GET_SAMPLE_TIME, time) < 0) time.value = 0
                    if (length.value > 0) consume(bytes.value.getByteArray(0, length.value), time.value)
                    ok(contiguous.call(UNLOCK), "Unlock")
                    contiguous.release()
                } finally {
                    if (provides) sample.release()
                }
            } finally {
                own?.release()
                buffer?.release()
            }
        }
        throw IOException("Media Foundation never ran out of output")
    }

    override fun close() {
        com.release()
        mfPlat.MFShutdown()
    }

    private companion object {
        const val GET_OUTPUT_STREAM_INFO = 7
        const val CONVERT_TO_CONTIGUOUS = 41
        const val OUTPUT_INFO_BYTES = 12
        const val PROVIDES_SAMPLES = 0x100
        const val FORMAT_CHANGE = 0x100
        const val SET_INPUT_TYPE = 15
        const val SET_OUTPUT_TYPE = 16
        const val GET_OUTPUT_AVAILABLE_TYPE = 14
        const val PROCESS_MESSAGE = 23
        const val PROCESS_INPUT = 24
        const val PROCESS_OUTPUT = 25
        const val TYPE_CHANGE_LIMIT = 8
        const val GET_SAMPLE_TIME = 35
        const val SET_SAMPLE_TIME = 36
        const val ADD_BUFFER = 42
        const val LOCK = 3
        const val UNLOCK = 4
        const val GET_CURRENT_LENGTH = 5
        const val SET_CURRENT_LENGTH = 6
        const val OUTPUT_STRUCT_BYTES = 32
    }
}

/**
 * [VoiceEncoder] over the AAC encoder of Media Foundation: AAC-LC, mono, raw access units. That encoder takes 44.1 and
 * 48 kHz only and offers fixed bit rates, so [start] fails for any other rate and takes the offered rate nearest
 * [VoiceEncoder.BIT_RATE]. The configuration is the one the phones write for the rate.
 */
class MediaFoundationVoiceEncoder : VoiceEncoder {
    private var transform: Transform? = null
    private var sampleRate = 0
    private var baseUs = -1L
    private var frames = 0L
    private var configSent = false

    override fun start(sampleRate: Int) {
        this.sampleRate = sampleRate
        val created = Transform(AAC_ENCODER)
        transform = created
        val offered = created.outputTypes().toList()
        val chosen = offered
            .filter { it.getInt(SAMPLE_RATE) == sampleRate && it.getInt(CHANNELS) == 1 }
            .minByOrNull { abs((it.getInt(BYTES_PER_SECOND) ?: 0) * Byte.SIZE_BITS - VoiceEncoder.BIT_RATE) }
            ?: throw IOException("The Windows AAC encoder does not take $sampleRate Hz mono")
        created.setOutputType(chosen)
        offered.forEach { it.release() }
        val pcm = created.mediaType(PCM, sampleRate, Short.SIZE_BITS, sampleRate * Short.SIZE_BYTES, Short.SIZE_BYTES)
        created.setInputType(pcm)
        pcm.release()
        created.message(MESSAGE_BEGIN_STREAMING)
        created.message(MESSAGE_START_OF_STREAM)
    }

    override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) {
        val active = checkNotNull(transform) { "Encoder not started" }
        if (baseUs < 0) baseUs = presentationTimeUs
        val bytes = ByteBuffer.allocate(count * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(samples, 0, count) }.array()
        while (!active.input(bytes, presentationTimeUs * HNS_PER_SECOND / MICROS_PER_SECOND)) drain(active, sink)
        drain(active, sink)
    }

    override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) {
        val active = checkNotNull(transform) { "Encoder not started" }
        active.message(MESSAGE_END_OF_STREAM)
        active.message(MESSAGE_DRAIN)
        drain(active, sink)
    }

    private fun drain(active: Transform, sink: EncodedAudioSink) = active.output(onTypeChange = {}) { frame ->
        if (!configSent) {
            configSent = true
            sink.onConfig(voiceNoteConfig(sampleRate))
        }
        sink.onFrame(ByteBuffer.wrap(frame), baseUs + frames++ * SAMPLES_PER_FRAME * MICROS_PER_SECOND / sampleRate)
    }

    override fun release() {
        val active = transform ?: return
        transform = null
        active.close()
    }
}

/**
 * [VoiceNoteDecoder] over the AAC decoder of Media Foundation, fed the raw access units of the track one by one. The decoder may offer
 * only a higher rate, as the 16 kHz notes get 32 kHz stereo: each sample of the note is the mean of the frames and channels it spans.
 */
class MediaFoundationVoiceNoteDecoder : VoiceNoteDecoder {
    override fun decode(track: VoiceTrack): DecodedVoice {
        val capacity = VoiceNoteDecoder.maxSamples(track)
        Transform(AAC_DECODER).use { decoder ->
            val aac = decoder.mediaType(AAC, track.sampleRate, Short.SIZE_BITS, 0, 1)
            aac.setInt(AAC_PAYLOAD_TYPE, 0)
            aac.setInt(AAC_PROFILE_LEVEL, AAC_LC_LEVEL_2)
            aac.setBlob(USER_DATA, ByteArray(HEAAC_INFO_BYTES).also { it[2] = AAC_LC_LEVEL_2.toByte() } + track.config)
            decoder.setInputType(aac)
            aac.release()
            val samples = ShortArray(capacity)
            var written = 0
            var sum = 0
            var pending = 0
            var outputRate = track.sampleRate
            var outputChannels = 1
            val chooseOutput = {
                val offered = decoder.outputTypes().toList()
                val chosen = offered.firstOrNull { it.getGuid(SUBTYPE)?.contentEquals(PCM.getByteArray(0, 16)) == true && it.getInt(BITS_PER_SAMPLE) == Short.SIZE_BITS && it.getInt(SAMPLE_RATE)?.rem(track.sampleRate) == 0 }
                    ?: throw IOException("The Windows AAC decoder offers no 16-bit PCM at a multiple of the note's rate")
                outputRate = chosen.getInt(SAMPLE_RATE) ?: track.sampleRate
                outputChannels = chosen.getInt(CHANNELS) ?: 1
                decoder.setOutputType(chosen)
                offered.forEach { it.release() }
            }
            chooseOutput()
            decoder.message(MESSAGE_BEGIN_STREAMING)
            decoder.message(MESSAGE_START_OF_STREAM)
            val take = { chunk: ByteArray ->
                val span = outputRate / track.sampleRate * outputChannels
                val interleaved = ByteBuffer.wrap(chunk, 0, chunk.size and 1.inv()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (interleaved.hasRemaining()) {
                    sum += interleaved.get()
                    if (++pending == span) {
                        if (written == capacity) throw IOException("The decoder wrote more than the frames hold")
                        samples[written++] = (sum / span).toShort()
                        sum = 0
                        pending = 0
                    }
                }
            }
            track.frames.forEachIndexed { index, frame ->
                val time = index * SAMPLES_PER_FRAME * HNS_PER_SECOND / track.sampleRate
                while (!decoder.input(frame, time)) decoder.output(chooseOutput, take)
                decoder.output(chooseOutput, take)
            }
            decoder.message(MESSAGE_END_OF_STREAM)
            decoder.message(MESSAGE_DRAIN)
            decoder.output(chooseOutput, take)
            return DecodedVoice(track.sampleRate, if (written == capacity) samples else samples.copyOf(written))
        }
    }

    private companion object {
        const val HEAAC_INFO_BYTES = 12
    }
}
