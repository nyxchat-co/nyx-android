package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.VoiceAudioSource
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
 * [read], which then hands back what is left and 0. A read waits [patienceMs] at most: the line itself would wait for ever
 * for a microphone that was unplugged.
 */
class DesktopVoiceAudioSource internal constructor(
    private val line: TargetDataLine,
    override val sampleRate: Int,
    private val patienceMs: Long = PATIENCE_MS,
) : VoiceAudioSource {
    private var bytes = ByteArray(0)

    @Volatile
    private var stopped = false

    /** The line turns active only with its first samples, so that is not asked here. */
    override fun start() {
        stopped = false
        line.start()
    }

    override fun read(buffer: ShortArray, count: Int): Int {
        if (bytes.size < count * Short.SIZE_BYTES) bytes = ByteArray(count * Short.SIZE_BYTES)
        val ready = minOf(arrived(), count)
        if (ready == 0) return 0
        val read = line.read(bytes, 0, ready * Short.SIZE_BYTES)
        if (read < 0) return read
        ByteBuffer.wrap(bytes, 0, read).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(buffer, 0, read / Short.SIZE_BYTES)
        return read / Short.SIZE_BYTES
    }

    /** How many samples the line holds, waiting for the first. */
    private fun arrived(): Int {
        val deadline = System.nanoTime() + patienceMs * 1_000_000
        while (line.available() < Short.SIZE_BYTES && !stopped && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return line.available() / Short.SIZE_BYTES
    }

    override fun stop() {
        stopped = true
        line.stop()
    }

    override fun release() {
        line.close()
    }

    companion object {
        /** Ten empty reads end a recording, which leaves a Bluetooth microphone five seconds to wake up. */
        private const val PATIENCE_MS = 500L
        private const val POLL_MS = 5L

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
