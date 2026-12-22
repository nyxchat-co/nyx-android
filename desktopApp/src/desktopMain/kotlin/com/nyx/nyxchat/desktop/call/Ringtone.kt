package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.utils.logging.Logger
import java.io.ByteArrayInputStream
import javax.inject.Inject
import javax.inject.Singleton
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineUnavailableException
import kotlin.math.PI
import kotlin.math.sin

/** The sound of an incoming call: it plays until [stop]. */
interface Ringtone {
    fun start()

    fun stop()
}

/** The classic two-tone ring, built in memory and looped on the system's default output. A machine with no output stays silent. */
@Singleton
class ClipRingtone @Inject constructor() : Ringtone {
    private var clip: Clip? = null

    @Synchronized
    override fun start() {
        if (clip != null) return
        clip = try {
            AudioSystem.getClip().apply {
                open(AudioInputStream(ByteArrayInputStream(PATTERN), FORMAT, PATTERN.size / FORMAT.frameSize.toLong()))
                loop(Clip.LOOP_CONTINUOUSLY)
            }
        } catch (e: LineUnavailableException) {
            Logger.w(TAG, "Ring not played: no audio output")
            null
        } catch (e: IllegalArgumentException) {
            Logger.w(TAG, "Ring not played: no audio output")
            null
        }
    }

    @Synchronized
    override fun stop() {
        clip?.run {
            stop()
            close()
        }
        clip = null
    }

    private companion object {
        const val TAG = "Ringtone"
        const val SAMPLE_RATE = 8_000f
        const val TONE_MS = 1_000
        const val CYCLE_MS = 3_000
        const val LOW_HZ = 440.0
        const val HIGH_HZ = 480.0
        const val AMPLITUDE = 0.25
        val FORMAT = AudioFormat(SAMPLE_RATE, 16, 1, true, false)

        /** One second of 440 Hz and 480 Hz together, then two of silence. */
        val PATTERN: ByteArray = ByteArray(CYCLE_MS * SAMPLE_RATE.toInt() / 1_000 * 2).also { pcm ->
            for (i in 0 until TONE_MS * SAMPLE_RATE.toInt() / 1_000) {
                val t = i / SAMPLE_RATE
                val sample = ((sin(2 * PI * LOW_HZ * t) + sin(2 * PI * HIGH_HZ * t)) / 2 * AMPLITUDE * Short.MAX_VALUE).toInt()
                pcm[2 * i] = sample.toByte()
                pcm[2 * i + 1] = (sample shr 8).toByte()
            }
        }
    }
}
