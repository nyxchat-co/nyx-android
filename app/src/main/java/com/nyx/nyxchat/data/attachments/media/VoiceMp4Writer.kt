package com.nyx.nyxchat.data.attachments.media

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Media3's MP4 muxer writing one AAC track into [file], with the moov at the end and every
 * container time zero: exactly one metadata entry, `Mp4TimestampData(0, 0)`, so the muxer's own
 * default of the current time never reaches mvhd, tkhd or mdhd. The track is added when the encoder
 * hands over its configuration. Samples are copied as they are written, so the encoder's buffer is
 * free again at once.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class VoiceMp4Writer(file: File, private val sampleRate: Int) : VoiceNoteWriter {
    private val output = FileOutputStream(file)
    private val muxer: Mp4Muxer = try {
        Mp4Muxer.Builder(output)
            .setAttemptStreamableOutputEnabled(false)
            .setSampleCopyingEnabled(true)
            .build()
            .also { it.addMetadataEntry(Mp4TimestampData(0, 0)) }
    } catch (e: Throwable) {
        output.close()
        throw e
    }
    private var track = NO_TRACK
    private var closed = false

    /** How many AAC frames were written. */
    override var frames = 0
        private set

    override fun onConfig(config: ByteArray) {
        check(track == NO_TRACK) { "Configured twice" }
        track = muxer.addTrack(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setSampleRate(sampleRate)
                .setChannelCount(1)
                .setAverageBitrate(VoiceEncoder.BIT_RATE)
                .setInitializationData(listOf(config))
                .build(),
        )
    }

    override fun onFrame(frame: ByteBuffer, presentationTimeUs: Long) {
        check(track != NO_TRACK) { "A frame before the configuration" }
        muxer.writeSampleData(track, frame, BufferInfo(presentationTimeUs, frame.remaining(), C.BUFFER_FLAG_KEY_FRAME))
        frames++
    }

    /** Writes the moov and closes the file. */
    override fun close() {
        if (closed) return
        closed = true
        try {
            muxer.close()
        } finally {
            output.close()
        }
    }

    private companion object {
        const val NO_TRACK = -1
    }
}
