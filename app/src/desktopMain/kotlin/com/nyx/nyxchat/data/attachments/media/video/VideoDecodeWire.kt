package com.nyx.nyxchat.data.attachments.media.video

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** What the parent asks of the video decode child. */
sealed interface DecodeCommand {
    class Open(val config: DecodeConfig) : DecodeCommand

    class Video(val epoch: Int, val ptsUs: Long, val avcc: ByteArray) : DecodeCommand

    class Audio(val epoch: Int, val ptsUs: Long, val aac: ByteArray) : DecodeCommand

    class Reset(val epoch: Int) : DecodeCommand

    class Drain(val epoch: Int) : DecodeCommand
}

/**
 * The pipe protocol between [ChildMediaDecodeSession] and the video decode child: commands down, outputs up, each a tag byte and
 * its fields in big-endian. Every length is checked against its cap before anything is allocated for it, on both sides,
 * since each distrusts the other: the child reads a peer's access units, and the parent reads what a decoder that ran on them made.
 */
object VideoDecodeWire {
    private const val OPEN = 1
    private const val VIDEO = 2
    private const val AUDIO = 3
    private const val RESET = 4
    private const val DRAIN = 5

    private const val READY = 1
    private const val FRAME = 2
    private const val PCM = 3
    private const val DRAINED = 4
    private const val FAILED = 5

    private const val MAX_PARAMETER_SETS = 8
    private const val MAX_PARAMETER_SET_BYTES = 4_096
    private const val MAX_AUDIO_CONFIG_BYTES = 64
    private const val MAX_PCM_BYTES = 1 shl 20
    private const val MIN_EDGE = 16

    /** An AAC frame of at most 8 KiB, a little over what one channel's 6144 bits come to. */
    private const val MAX_AUDIO_FRAME_BYTES = 8_192

    fun writeCommand(output: OutputStream, command: DecodeCommand) {
        val out = DataOutputStream(output)
        when (command) {
            is DecodeCommand.Open -> {
                val config = command.config
                out.writeByte(OPEN)
                out.writeInt(config.nalLengthSize)
                out.writeInt(config.codedWidth)
                out.writeInt(config.codedHeight)
                out.writeInt(config.maxEdge)
                out.writeSets(config.sps)
                out.writeSets(config.pps)
                out.writeBoolean(config.audio != null)
                config.audio?.let {
                    out.writeInt(it.sampleRate)
                    out.writeInt(it.channels)
                    out.writeInt(it.config.size)
                    out.write(it.config)
                }
            }
            is DecodeCommand.Video -> out.writeUnit(VIDEO, command.epoch, command.ptsUs, command.avcc)
            is DecodeCommand.Audio -> out.writeUnit(AUDIO, command.epoch, command.ptsUs, command.aac)
            is DecodeCommand.Reset -> {
                out.writeByte(RESET)
                out.writeInt(command.epoch)
            }
            is DecodeCommand.Drain -> {
                out.writeByte(DRAIN)
                out.writeInt(command.epoch)
            }
        }
        out.flush()
    }

    /** The next command of [input], null at its end; a command that breaks a cap or a tag that is not one is an [IOException]. */
    fun readCommand(input: InputStream): DecodeCommand? {
        val data = DataInputStream(input)
        val tag = data.read()
        if (tag < 0) return null
        return try {
            when (tag) {
                OPEN -> DecodeCommand.Open(readConfig(data))
                VIDEO -> data.readUnit(Mp4VideoReader.MAX_SAMPLE_BYTES).let { DecodeCommand.Video(it.epoch, it.ptsUs, it.bytes) }
                AUDIO -> data.readUnit(MAX_AUDIO_FRAME_BYTES).let { DecodeCommand.Audio(it.epoch, it.ptsUs, it.bytes) }
                RESET -> DecodeCommand.Reset(data.readInt())
                DRAIN -> DecodeCommand.Drain(data.readInt())
                else -> throw IOException("A command tag the child does not know")
            }
        } catch (e: EOFException) {
            throw IOException("The parent ended in the middle of a command", e)
        }
    }

    fun writeOutput(output: OutputStream, value: DecodeOutput) {
        val out = DataOutputStream(output)
        when (value) {
            DecodeOutput.Ready -> out.writeByte(READY)
            is DecodeOutput.Frame -> {
                out.writeByte(FRAME)
                out.writeInt(value.epoch)
                out.writeLong(value.ptsUs)
                out.writeInt(value.width)
                out.writeInt(value.height)
                out.write(value.bgra)
            }
            is DecodeOutput.Pcm -> {
                out.writeByte(PCM)
                out.writeInt(value.epoch)
                out.writeLong(value.ptsUs)
                out.writeInt(value.samples.size)
                out.write(value.samples)
            }
            is DecodeOutput.Drained -> {
                out.writeByte(DRAINED)
                out.writeInt(value.epoch)
            }
            is DecodeOutput.Failed -> {
                out.writeByte(FAILED)
                out.writeInt(value.reason.ordinal)
            }
        }
        out.flush()
    }

    /** The next output of [input]; null at its end. Anything the child sent that breaks a cap is an [IOException]. */
    fun readOutput(input: InputStream): DecodeOutput? {
        val data = DataInputStream(input)
        val tag = data.read()
        if (tag < 0) return null
        return try {
            when (tag) {
                READY -> DecodeOutput.Ready
                FRAME -> {
                    val epoch = data.readInt()
                    val ptsUs = data.readLong()
                    val width = data.readInt()
                    val height = data.readInt()
                    if (width !in 1..Mp4VideoReader.MAX_SIDE || height !in 1..Mp4VideoReader.MAX_SIDE) throw IOException("A frame size the decoder was not asked for")
                    DecodeOutput.Frame(epoch, ptsUs, width, height, ByteArray(width * height * 4).also { data.readFully(it) })
                }
                PCM -> {
                    val epoch = data.readInt()
                    val ptsUs = data.readLong()
                    val size = data.readInt()
                    if (size !in 0..MAX_PCM_BYTES || size % 2 != 0) throw IOException("A chunk of sound that breaks its cap")
                    DecodeOutput.Pcm(epoch, ptsUs, ByteArray(size).also { data.readFully(it) })
                }
                DRAINED -> DecodeOutput.Drained(data.readInt())
                FAILED -> DecodeOutput.Failed(DecodeFailure.entries.getOrNull(data.readInt()) ?: DecodeFailure.PROTOCOL)
                else -> throw IOException("An output tag the parent does not know")
            }
        } catch (e: EOFException) {
            throw IOException("The child ended in the middle of an output", e)
        }
    }

    private class AccessUnit(val epoch: Int, val ptsUs: Long, val bytes: ByteArray)

    private fun DataOutputStream.writeUnit(tag: Int, epoch: Int, ptsUs: Long, bytes: ByteArray) {
        writeByte(tag)
        writeInt(epoch)
        writeLong(ptsUs)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readUnit(maxBytes: Int): AccessUnit {
        val epoch = readInt()
        val ptsUs = readLong()
        val size = readInt()
        if (size !in 1..maxBytes) throw IOException("An access unit that breaks its cap")
        return AccessUnit(epoch, ptsUs, ByteArray(size).also { readFully(it) })
    }

    private fun DataOutputStream.writeSets(sets: List<ByteArray>) {
        writeInt(sets.size)
        sets.forEach {
            writeInt(it.size)
            write(it)
        }
    }

    private fun DataInputStream.readSets(): List<ByteArray> {
        val count = readInt()
        if (count !in 1..MAX_PARAMETER_SETS) throw IOException("Parameter sets that break their cap")
        return List(count) {
            val size = readInt()
            if (size !in 1..MAX_PARAMETER_SET_BYTES) throw IOException("A parameter set that breaks its cap")
            ByteArray(size).also { readFully(it) }
        }
    }

    private fun readConfig(data: DataInputStream): DecodeConfig {
        val nalLengthSize = data.readInt()
        val width = data.readInt()
        val height = data.readInt()
        val maxEdge = data.readInt()
        if (nalLengthSize !in setOf(1, 2, 4) || width !in 1..Mp4VideoReader.MAX_SIDE || height !in 1..Mp4VideoReader.MAX_SIDE || maxEdge !in MIN_EDGE..Mp4VideoReader.MAX_SIDE) {
            throw IOException("A decoder configuration that breaks its caps")
        }
        val sps = data.readSets()
        val pps = data.readSets()
        val audio = if (data.readBoolean()) {
            val sampleRate = data.readInt()
            val channels = data.readInt()
            val size = data.readInt()
            if (sampleRate !in 8_000..96_000 || channels !in 1..2 || size !in 2..MAX_AUDIO_CONFIG_BYTES) throw IOException("A sound configuration that breaks its caps")
            AudioConfig(ByteArray(size).also { data.readFully(it) }, sampleRate, channels)
        } else {
            null
        }
        return DecodeConfig(sps, pps, nalLengthSize, width, height, maxEdge, audio)
    }
}
