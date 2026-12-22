package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The pipe protocol between [ChildVoiceNoteDecoder] and the voice decode child. The request is [REQUEST_MAGIC], the sample
 * rate, the channel count, the AudioSpecificConfig and the access units of the track, each with its length; the reply is
 * [REPLY_MAGIC], a status, the sample rate and the sample count, then that many 16-bit samples. Every length is checked
 * against its cap before anything is allocated for it.
 */
internal object VoiceDecodeWire {
    private const val REQUEST_MAGIC = 0x4E595856
    private const val REPLY_MAGIC = 0x4E595857
    private const val MAX_CONFIG_BYTES = 64
    private const val MAX_FRAME_BYTES = 8_192
    private const val MAX_FRAMES = 100_000
    private const val MAX_INPUT_BYTES = 32 * 1024 * 1024
    private const val CHUNK_SAMPLES = 8_192
    private const val STATUS_OK = 0
    private const val STATUS_REFUSED = 1

    fun writeRequest(output: OutputStream, track: VoiceTrack) {
        DataOutputStream(output).run {
            writeInt(REQUEST_MAGIC)
            writeInt(track.sampleRate)
            writeInt(track.channels)
            writeInt(track.config.size)
            write(track.config)
            writeInt(track.frames.size)
            track.frames.forEach {
                writeInt(it.size)
                write(it)
            }
            flush()
        }
    }

    /** The track at the start of [input], or null when the input is short, has another magic or breaks a cap. */
    fun readRequest(input: InputStream): VoiceTrack? {
        val data = DataInputStream(input)
        return try {
            if (data.readInt() != REQUEST_MAGIC) return null
            val sampleRate = data.readInt()
            val channels = data.readInt()
            val configSize = data.readInt()
            if (configSize !in 1..MAX_CONFIG_BYTES) return null
            val config = ByteArray(configSize).also { data.readFully(it) }
            val frameCount = data.readInt()
            if (frameCount !in 1..MAX_FRAMES) return null
            var total = 0L
            val frames = List(frameCount) {
                val size = data.readInt()
                total += size
                if (size !in 1..MAX_FRAME_BYTES || total > MAX_INPUT_BYTES) return null
                ByteArray(size).also { data.readFully(it) }
            }
            VoiceTrack(config, frames, sampleRate, channels, durationMs = 0)
        } catch (e: IOException) {
            null
        }
    }

    /** A refusal when [samples] is null. */
    fun writeReply(output: OutputStream, sampleRate: Int, samples: ShortArray?) {
        DataOutputStream(output).run {
            writeInt(REPLY_MAGIC)
            writeInt(if (samples == null) STATUS_REFUSED else STATUS_OK)
            writeInt(sampleRate)
            writeInt(samples?.size ?: 0)
            if (samples != null) {
                val chunk = ByteBuffer.allocate(CHUNK_SAMPLES * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                for (start in samples.indices step CHUNK_SAMPLES) {
                    val count = minOf(CHUNK_SAMPLES, samples.size - start)
                    chunk.clear()
                    chunk.asShortBuffer().put(samples, start, count)
                    write(chunk.array(), 0, count * Short.SIZE_BYTES)
                }
            }
            flush()
        }
    }

    /** The samples of a reply to a request for [sampleRate] that may hold at most [capacity]; anything else the child sent is an [IOException]. */
    fun readReply(input: InputStream, sampleRate: Int, capacity: Int): ShortArray {
        val data = DataInputStream(input)
        try {
            if (data.readInt() != REPLY_MAGIC) throw IOException("The voice decoder broke the protocol")
            if (data.readInt() != STATUS_OK) throw IOException("The voice decoder refused the note")
            val rate = data.readInt()
            val count = data.readInt()
            if (rate != sampleRate || count !in 1..capacity) throw IOException("The voice decoder answered with a note the request did not ask for")
            val samples = ShortArray(count)
            val chunk = ByteArray(CHUNK_SAMPLES * Short.SIZE_BYTES)
            for (start in 0 until count step CHUNK_SAMPLES) {
                val size = minOf(CHUNK_SAMPLES, count - start)
                data.readFully(chunk, 0, size * Short.SIZE_BYTES)
                ByteBuffer.wrap(chunk, 0, size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples, start, size)
            }
            return samples
        } catch (e: EOFException) {
            throw IOException("The voice decoder ended before its reply was whole", e)
        }
    }
}
