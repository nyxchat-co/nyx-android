package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.EncodedAudioSink
import com.nyx.nyxchat.data.attachments.media.VoiceEncoder
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import com.nyx.nyxchat.data.attachments.media.voiceNoteConfig
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface AudioToolbox : Library {
    fun AudioConverterNew(inFormat: Pointer, outFormat: Pointer, converter: PointerByReference): Int

    fun AudioConverterSetProperty(converter: Pointer, property: Int, size: Int, data: Pointer): Int

    fun AudioConverterFillComplexBuffer(converter: Pointer, inputProc: ConverterInput, userData: Pointer?, packets: IntByReference, output: Pointer, descriptions: Pointer?): Int

    fun AudioConverterDispose(converter: Pointer): Int

    fun AudioConverterReset(converter: Pointer): Int
}

internal fun interface ConverterInput : Callback {
    fun invoke(converter: Pointer?, packets: Pointer, data: Pointer, descriptions: Pointer?, user: Pointer?): Int
}

private val audioToolbox by lazy { Native.load("AudioToolbox", AudioToolbox::class.java) }

private const val FORMAT_AAC = 0x61616320
private const val FORMAT_PCM = 0x6C70636D
private const val PCM_SIGNED_PACKED = 0xC
private const val AAC_LC_OBJECT = 2
private const val PROPERTY_BIT_RATE = 0x62726174
private const val NO_DATA_YET = 0x6E6F6474
private const val SAMPLES_PER_FRAME = VoiceNoteDecoder.SAMPLES_PER_FRAME
private const val MICROS_PER_SECOND = 1_000_000L
private const val PACKET_DESCRIPTION_BYTES = 16
private const val OUTPUT_PACKETS = 16

/** An `AudioStreamBasicDescription`: [channels] channels, [rate] Hz, of AAC-LC packets or of 16-bit PCM. */
private fun format(rate: Int, aac: Boolean, channels: Int = 1): Memory = Memory(40).apply {
    clear()
    setDouble(0, rate.toDouble())
    setInt(8, if (aac) FORMAT_AAC else FORMAT_PCM)
    setInt(12, if (aac) AAC_LC_OBJECT else PCM_SIGNED_PACKED)
    setInt(16, if (aac) 0 else Short.SIZE_BYTES * channels)
    setInt(20, if (aac) SAMPLES_PER_FRAME else 1)
    setInt(24, if (aac) 0 else Short.SIZE_BYTES * channels)
    setInt(28, channels)
    setInt(32, if (aac) 0 else Short.SIZE_BITS)
}

private fun newConverter(from: Memory, to: Memory): Pointer {
    val converter = PointerByReference()
    val status = audioToolbox.AudioConverterNew(from, to, converter)
    if (status != 0) throw IOException("AudioToolbox has no converter for this note: $status")
    return converter.value
}

/** An `AudioBufferList` of one buffer. */
private fun bufferList(bytes: Pointer, size: Int): Memory = Memory(24).apply {
    setInt(0, 1)
    setInt(8, 1)
    setInt(12, size)
    setPointer(16, bytes)
}

/**
 * [VoiceEncoder] over AudioToolbox's `AudioConverter`: AAC-LC at [VoiceEncoder.BIT_RATE], mono, raw access units as
 * the phones' encoders hand them over. The converter pulls its input from a callback, so [encode] queues the samples
 * and lets it pull them once; the input then runs dry on purpose and what the converter holds back waits for the next
 * call. [finish] ends the input, which flushes it. The configuration is the one the phones write for the rate.
 */
class CoreAudioVoiceEncoder : VoiceEncoder {
    private var converter: Pointer? = null
    private var sampleRate = 0
    private var baseUs = -1L
    private var frames = 0L
    private var configSent = false
    private var queued: Memory? = null
    private var queuedSamples = 0
    private var ending = false
    private val output = Memory(OUTPUT_PACKETS * MAX_PACKET_BYTES.toLong())
    private val descriptions = Memory(OUTPUT_PACKETS * PACKET_DESCRIPTION_BYTES.toLong())

    private val input = ConverterInput { _, packets, data, _, _ ->
        val pending = queued
        when {
            pending != null -> {
                data.setInt(0, 1)
                data.setInt(8, 1)
                data.setInt(12, queuedSamples * Short.SIZE_BYTES)
                data.setPointer(16, pending)
                packets.setInt(0, queuedSamples)
                queued = null
                0
            }
            ending -> {
                packets.setInt(0, 0)
                0
            }
            else -> {
                packets.setInt(0, 0)
                NO_DATA_YET
            }
        }
    }

    override fun start(sampleRate: Int) {
        this.sampleRate = sampleRate
        val created = newConverter(format(sampleRate, aac = false), format(sampleRate, aac = true))
        converter = created
        val bitRate = Memory(Int.SIZE_BYTES.toLong()).apply { setInt(0, VoiceEncoder.BIT_RATE) }
        val status = audioToolbox.AudioConverterSetProperty(created, PROPERTY_BIT_RATE, Int.SIZE_BYTES, bitRate)
        if (status != 0) throw IOException("AudioToolbox does not encode at the voice note's bit rate: $status")
    }

    override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) {
        if (baseUs < 0) baseUs = presentationTimeUs
        queued = Memory(count * Short.SIZE_BYTES.toLong()).also { it.write(0, samples, 0, count) }
        queuedSamples = count
        drain(sink)
    }

    override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) {
        ending = true
        drain(sink)
    }

    private fun drain(sink: EncodedAudioSink) {
        val active = checkNotNull(converter) { "Encoder not started" }
        val abl = bufferList(output, output.size().toInt())
        while (true) {
            val packets = IntByReference(OUTPUT_PACKETS)
            val status = audioToolbox.AudioConverterFillComplexBuffer(active, input, null, packets, abl, descriptions)
            if (status != 0 && status != NO_DATA_YET) throw IOException("AudioToolbox failed to encode: $status")
            for (i in 0 until packets.value) deliver(i, sink)
            if (packets.value == 0 || status != 0) return
        }
    }

    private fun deliver(index: Int, sink: EncodedAudioSink) {
        if (!configSent) {
            configSent = true
            sink.onConfig(voiceNoteConfig(sampleRate))
        }
        val offset = descriptions.getLong(index.toLong() * PACKET_DESCRIPTION_BYTES).toInt()
        val size = descriptions.getInt(index.toLong() * PACKET_DESCRIPTION_BYTES + 12)
        val timeUs = baseUs + frames++ * SAMPLES_PER_FRAME * MICROS_PER_SECOND / sampleRate
        sink.onFrame(output.getByteBuffer(offset.toLong(), size.toLong()), timeUs)
    }

    override fun release() {
        val active = converter ?: return
        converter = null
        audioToolbox.AudioConverterDispose(active)
    }

    private companion object {
        const val MAX_PACKET_BYTES = 8_192
    }
}

/** [VoiceNoteDecoder] over AudioToolbox's `AudioConverter`: the whole note is the converter's input once, and the PCM is read out in chunks. */
class CoreAudioVoiceNoteDecoder : VoiceNoteDecoder {
    override fun decode(track: VoiceTrack): DecodedVoice {
        val capacity = VoiceNoteDecoder.maxSamples(track)
        val total = track.frames.sumOf { it.size }
        val data = Memory(total.toLong())
        val descriptions = Memory(track.frames.size.toLong() * PACKET_DESCRIPTION_BYTES)
        var offset = 0
        track.frames.forEachIndexed { index, frame ->
            data.write(offset.toLong(), frame, 0, frame.size)
            descriptions.setLong(index.toLong() * PACKET_DESCRIPTION_BYTES, offset.toLong())
            descriptions.setInt(index.toLong() * PACKET_DESCRIPTION_BYTES + 12, frame.size)
            offset += frame.size
        }
        var fed = false
        val input = ConverterInput { _, packets, buffers, packetDescriptions, _ ->
            if (fed) {
                packets.setInt(0, 0)
            } else {
                fed = true
                buffers.setInt(0, 1)
                buffers.setInt(8, 1)
                buffers.setInt(12, total)
                buffers.setPointer(16, data)
                packets.setInt(0, track.frames.size)
                packetDescriptions?.setPointer(0, descriptions)
            }
            0
        }
        val converter = newConverter(format(track.sampleRate, aac = true), format(track.sampleRate, aac = false))
        try {
            val samples = ShortArray(capacity)
            var filled = 0
            val chunk = Memory((CHUNK_FRAMES * SAMPLES_PER_FRAME * Short.SIZE_BYTES).toLong())
            val abl = bufferList(chunk, chunk.size().toInt())
            while (true) {
                val frames = IntByReference(CHUNK_FRAMES * SAMPLES_PER_FRAME)
                val status = audioToolbox.AudioConverterFillComplexBuffer(converter, input, null, frames, abl, null)
                if (status != 0) throw IOException("AudioToolbox failed to decode: $status")
                if (frames.value == 0) break
                if (frames.value > capacity - filled) throw IOException("The decoder wrote more than the frames hold")
                chunk.read(0, samples, filled, frames.value)
                filled += frames.value
            }
            return DecodedVoice(track.sampleRate, if (filled == capacity) samples else samples.copyOf(filled))
        } finally {
            audioToolbox.AudioConverterDispose(converter)
        }
    }

    private companion object {
        const val CHUNK_FRAMES = 16
    }
}

/**
 * A video's sound, one AAC-LC access unit at a time: [decode] gives the PCM of the frame it is handed, 16-bit interleaved at the rate and channel count
 * of the track, and [reset] forgets the frames before a seek. The converter pulls its input from a callback that has the one frame and then says
 * there is no more for now, so what it needs of the frames before stays inside it.
 */
class CoreAudioAacStream(sampleRate: Int, private val channels: Int) : AutoCloseable {
    private val converter = newConverter(format(sampleRate, aac = true, channels = channels), format(sampleRate, aac = false, channels = channels))
    private val output = Memory((SAMPLES_PER_FRAME * channels * Short.SIZE_BYTES).toLong())
    private val packet = Memory(PACKET_DESCRIPTION_BYTES.toLong())
    private var frame: Memory? = null
    private var frameSize = 0

    private val input = ConverterInput { _, packets, data, descriptions, _ ->
        val pending = frame
        if (pending == null) {
            packets.setInt(0, 0)
            NO_DATA_YET
        } else {
            data.setInt(0, 1)
            data.setInt(8, channels)
            data.setInt(12, frameSize)
            data.setPointer(16, pending)
            packet.clear()
            packet.setInt(12, frameSize)
            descriptions?.setPointer(0, packet)
            packets.setInt(0, 1)
            frame = null
            0
        }
    }

    fun decode(aac: ByteArray): ByteArray {
        frame = Memory(aac.size.toLong()).also { it.write(0, aac, 0, aac.size) }
        frameSize = aac.size
        val abl = bufferList(output, output.size().toInt())
        val frames = IntByReference(SAMPLES_PER_FRAME)
        val status = audioToolbox.AudioConverterFillComplexBuffer(converter, input, null, frames, abl, null)
        if (status != 0 && status != NO_DATA_YET) throw IOException("AudioToolbox failed to decode a frame of the video's sound: $status")
        return output.getByteArray(0, frames.value * channels * Short.SIZE_BYTES)
    }

    fun reset() {
        audioToolbox.AudioConverterReset(converter)
    }

    override fun close() {
        audioToolbox.AudioConverterDispose(converter)
    }
}
