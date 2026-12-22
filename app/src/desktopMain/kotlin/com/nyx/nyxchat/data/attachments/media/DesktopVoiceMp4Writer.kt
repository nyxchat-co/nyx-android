package com.nyx.nyxchat.data.attachments.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Writes one AAC track as the `audio/mp4` of a voice note, the bytes the phones' Media3 muxer writes for one
 * (`VoiceMp4Writer`): `ftyp` (isom, compatible with isom, iso2 and mp41), an `mdat` with a 64-bit size, then the
 * `moov`, every container time zero, one chunk to a sample (`co64`), the track's timescale the sample rate.
 * A sample lasts 1 024 ticks, as every AAC-LC frame does. The samples wait in memory until [close], which writes
 * the whole file into [output] and closes it: nothing is written to disk by this class.
 */
class DesktopVoiceMp4Writer(private val output: OutputStream, private val sampleRate: Int) : VoiceNoteWriter {
    private var config: ByteArray? = null
    private val samples = ByteArrayOutputStream()
    private val sizes = mutableListOf<Int>()
    private var closed = false

    /** How many AAC frames were written. */
    override val frames: Int get() = sizes.size

    override fun onConfig(config: ByteArray) {
        check(this.config == null) { "Configured twice" }
        this.config = config.copyOf()
    }

    override fun onFrame(frame: ByteBuffer, presentationTimeUs: Long) {
        check(config != null) { "A frame before the configuration" }
        val bytes = ByteArray(frame.remaining()).also { frame.duplicate().get(it) }
        samples.write(bytes)
        sizes += bytes.size
    }

    /** Writes the file and closes [output]. */
    override fun close() {
        if (closed) return
        closed = true
        output.use { stream ->
            val config = checkNotNull(config) { "No configuration" }
            val ftyp = box("ftyp") {
                writeBytes("isom")
                writeInt(FTYP_MINOR_VERSION)
                writeBytes("isomiso2mp41")
            }
            val mdat = ByteBuffer.allocate(MDAT_HEADER).putInt(1).put("mdat".toByteArray(Charsets.US_ASCII)).putLong(MDAT_HEADER + samples.size().toLong())
            stream.write(ftyp)
            stream.write(mdat.array())
            samples.writeTo(stream)
            stream.write(moov(config, (ftyp.size + MDAT_HEADER).toLong()))
        }
    }

    private fun moov(config: ByteArray, firstSample: Long): ByteArray {
        val ticks = sizes.size * SAMPLE_TICKS
        val movieDuration = ((ticks * MOVIE_TIMESCALE + sampleRate / 2) / sampleRate).toInt()
        val offsets = sizes.runningFold(firstSample) { at, size -> at + size }.dropLast(1)
        return box("moov") {
            writeBox("mvhd") {
                writeInt(0)
                writeInt(0)
                writeInt(0)
                writeInt(MOVIE_TIMESCALE.toInt())
                writeInt(movieDuration)
                writeInt(UNIT_RATE)
                writeShort(UNIT_VOLUME)
                writeZeros(10)
                writeMatrix()
                writeZeros(24)
                writeInt(2)
            }
            writeBox("trak") {
                writeBox("tkhd") {
                    writeInt(TRACK_ENABLED_IN_MOVIE_AND_PREVIEW)
                    writeInt(0)
                    writeInt(0)
                    writeInt(1)
                    writeInt(0)
                    writeInt(movieDuration)
                    writeZeros(8)
                    writeShort(0)
                    writeShort(0)
                    writeShort(UNIT_VOLUME)
                    writeShort(0)
                    writeMatrix()
                    writeInt(0)
                    writeInt(0)
                }
                writeBox("mdia") {
                    writeBox("mdhd") {
                        writeInt(0)
                        writeInt(0)
                        writeInt(0)
                        writeInt(sampleRate)
                        writeInt(ticks.toInt())
                        writeShort(0)
                        writeShort(0)
                    }
                    writeBox("hdlr") {
                        writeInt(0)
                        writeInt(0)
                        writeBytes("soun")
                        writeZeros(12)
                        writeBytes("SoundHandle")
                        writeByte(0)
                    }
                    writeBox("minf") {
                        writeBox("smhd") {
                            writeInt(0)
                            writeShort(0)
                            writeShort(0)
                        }
                        writeBox("dinf") {
                            writeBox("dref") {
                                writeInt(0)
                                writeInt(1)
                                writeBox("url ") { writeInt(1) }
                            }
                        }
                        writeBox("stbl") {
                            writeBox("stsd") {
                                writeInt(0)
                                writeInt(1)
                                writeBox("mp4a") { writeAudioEntry(config) }
                            }
                            writeBox("stts") {
                                writeInt(0)
                                writeInt(1)
                                writeInt(sizes.size)
                                writeInt(SAMPLE_TICKS.toInt())
                            }
                            writeBox("stsz") {
                                writeInt(0)
                                writeInt(0)
                                writeInt(sizes.size)
                                sizes.forEach { writeInt(it) }
                            }
                            writeBox("stsc") {
                                writeInt(0)
                                writeInt(1)
                                writeInt(1)
                                writeInt(1)
                                writeInt(1)
                            }
                            writeBox("co64") {
                                writeInt(0)
                                writeInt(offsets.size)
                                offsets.forEach { writeLong(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun DataOutputStream.writeAudioEntry(config: ByteArray) {
        writeZeros(6)
        writeShort(1)
        writeZeros(8)
        writeShort(1)
        writeShort(16)
        writeShort(0)
        writeShort(0)
        writeInt(sampleRate shl 16)
        writeBox("esds") {
            writeInt(0)
            writeByte(ES_DESCRIPTOR)
            writeByte(ES_FIELDS + DESCRIPTOR_HEADER + DECODER_CONFIG_FIELDS + DESCRIPTOR_HEADER + config.size + SL_CONFIG_BYTES)
            writeShort(0)
            writeByte(0)
            writeByte(DECODER_CONFIG)
            writeByte(DECODER_CONFIG_FIELDS + DESCRIPTOR_HEADER + config.size)
            writeByte(OBJECT_TYPE_AAC)
            writeByte(STREAM_TYPE_AUDIO)
            writeByte(0)
            writeShort(MAX_FRAME_BYTES)
            writeInt(0)
            writeInt(VoiceEncoder.BIT_RATE)
            writeByte(DECODER_SPECIFIC_INFO)
            writeByte(config.size)
            write(config)
            writeByte(SL_CONFIG)
            writeByte(1)
            writeByte(2)
        }
    }

    private fun DataOutputStream.writeBox(type: String, body: DataOutputStream.() -> Unit) = write(box(type, body))

    private fun DataOutputStream.writeMatrix() {
        for (value in intArrayOf(UNIT_RATE, 0, 0, 0, UNIT_RATE, 0, 0, 0, MATRIX_W)) writeInt(value)
    }

    private fun DataOutputStream.writeZeros(count: Int) = write(ByteArray(count))

    private fun box(type: String, body: DataOutputStream.() -> Unit): ByteArray {
        val content = ByteArrayOutputStream().also { DataOutputStream(it).body() }.toByteArray()
        return ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeInt(content.size + BOX_HEADER)
                writeBytes(type)
                write(content)
            }
        }.toByteArray()
    }

    private companion object {
        const val BOX_HEADER = 8
        const val MDAT_HEADER = 16
        const val FTYP_MINOR_VERSION = 0x20000
        const val MOVIE_TIMESCALE = 10_000L
        const val SAMPLE_TICKS = 1_024L
        const val TRACK_ENABLED_IN_MOVIE_AND_PREVIEW = 7
        const val UNIT_RATE = 0x10000
        const val UNIT_VOLUME = 0x100
        const val MATRIX_W = 0x40000000
        const val ES_DESCRIPTOR = 0x03
        const val DECODER_CONFIG = 0x04
        const val DECODER_SPECIFIC_INFO = 0x05
        const val SL_CONFIG = 0x06
        const val ES_FIELDS = 3
        const val DESCRIPTOR_HEADER = 2
        const val DECODER_CONFIG_FIELDS = 13
        const val SL_CONFIG_BYTES = 3
        const val OBJECT_TYPE_AAC = 0x40
        const val STREAM_TYPE_AUDIO = 0x15
        const val MAX_FRAME_BYTES = 768
    }
}
