package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.VoiceAudioSource
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine

/**
 * [VoiceAudioSource] over the default input line of Java Sound: mono 16-bit little-endian PCM at the first of the
 * offered rates the line opens at, with a buffer of half a second so a slow read loses nothing. [stop] ends a blocked
 * [read], which then hands back what is left and 0.
 */
class DesktopVoiceAudioSource private constructor(private val line: TargetDataLine, override val sampleRate: Int) : VoiceAudioSource {
    private var bytes = ByteArray(0)

    override fun start() {
        line.start()
        if (!line.isActive) throw IOException("Microphone did not start")
    }

    override fun read(buffer: ShortArray, count: Int): Int {
        if (bytes.size < count * Short.SIZE_BYTES) bytes = ByteArray(count * Short.SIZE_BYTES)
        val read = line.read(bytes, 0, count * Short.SIZE_BYTES)
        if (read < 0) return read
        ByteBuffer.wrap(bytes, 0, read).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(buffer, 0, read / Short.SIZE_BYTES)
        return read / Short.SIZE_BYTES
    }

    override fun stop() {
        line.stop()
    }

    override fun release() {
        line.close()
    }

    companion object {
        /** The microphone at the first of [rates] that opens, or null when none does. */
        fun open(rates: IntArray): DesktopVoiceAudioSource? {
            for (rate in rates) {
                val format = AudioFormat(rate.toFloat(), Short.SIZE_BITS, 1, true, false)
                val info = DataLine.Info(TargetDataLine::class.java, format)
                try {
                    if (!AudioSystem.isLineSupported(info)) continue
                    val line = AudioSystem.getLine(info) as TargetDataLine
                    line.open(format, rate)
                    return DesktopVoiceAudioSource(line, rate)
                } catch (e: LineUnavailableException) {
                    continue
                } catch (e: IllegalArgumentException) {
                    continue
                } catch (e: SecurityException) {
                    return null
                }
            }
            return null
        }
    }
}
