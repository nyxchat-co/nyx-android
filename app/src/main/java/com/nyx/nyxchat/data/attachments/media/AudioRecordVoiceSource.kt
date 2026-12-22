package com.nyx.nyxchat.data.attachments.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import androidx.core.content.ContextCompat
import java.io.IOException

/**
 * [VoiceAudioSource] over `AudioRecord`, from the default source, which is the microphone, at
 * 16 kHz where the device takes it and 44.1 kHz, which every device takes, otherwise. Its buffer
 * holds half a second, so a slow read loses nothing. [stop] and [release] are serialised, since
 * the platform's record must not be stopped from one thread while another releases it.
 */
internal class AudioRecordVoiceSource private constructor(private val record: AudioRecord, override val sampleRate: Int) : VoiceAudioSource {
    private val lock = Any()
    private var released = false

    override fun start() {
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Microphone did not start")
    }

    override fun read(buffer: ShortArray, count: Int): Int = record.read(buffer, 0, count)

    override fun stop() {
        synchronized(lock) {
            if (released) return
            try {
                record.stop()
            } catch (e: IllegalStateException) {
                // Never started: there is nothing to stop
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            record.release()
        }
    }

    companion object {
        private val SAMPLE_RATES = intArrayOf(16_000, 44_100)

        /** Half a second of mono 16-bit PCM, in bytes. */
        private fun bufferBytes(sampleRate: Int) = sampleRate

        /** The microphone, or null without the `RECORD_AUDIO` grant or when no rate opens. */
        fun open(context: Context): AudioRecordVoiceSource? {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
            for (rate in SAMPLE_RATES) {
                val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minimum <= 0) continue
                val record = try {
                    AudioRecord.Builder()
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build(),
                        )
                        .setBufferSizeInBytes(maxOf(minimum, bufferBytes(rate)))
                        .build()
                } catch (e: UnsupportedOperationException) {
                    continue
                } catch (e: SecurityException) {
                    // The grant went between the check and the build
                    return null
                }
                if (record.state == AudioRecord.STATE_INITIALIZED) return AudioRecordVoiceSource(record, rate)
                record.release()
            }
            return null
        }
    }
}
