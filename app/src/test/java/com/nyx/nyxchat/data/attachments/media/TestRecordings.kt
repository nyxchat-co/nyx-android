package com.nyx.nyxchat.data.attachments.media

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.Muxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Recordings fed to a real Media3 muxer as the transcoder's encoders feed it: an H.264 track of
 * numbered access units at a camera's uneven timestamps and an AAC track of numbered frames,
 * interleaved. Each sample's bytes are its own, so a sample read from the wrong place shows.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object TestRecordings {

    /** AAC-LC's 1 024 samples a frame at 48 kHz, in microseconds. */
    private fun aacFrameTimeUs(frame: Int): Long = frame * 1_024L * 1_000_000L / 48_000

    /** How many AAC frames [mux] writes alongside [seconds] of [fps] video. */
    fun audioFrames(seconds: Int, fps: Int): Int {
        val lastVideoUs = videoTimesUs(seconds, fps).last()
        var frames = 0
        while (aacFrameTimeUs(frames) <= lastVideoUs) frames++
        return frames
    }

    /**
     * Writes [seconds] of [fps] video and its audio through [muxer] and closes it: one key frame a
     * second, each frame at its period plus up to 2 ms, as a camera's timestamps come, and
     * [frameBytes] of filler after each frame's number.
     */
    fun mux(muxer: Muxer, seconds: Int, fps: Int, frameBytes: Int = 0) {
        val video = muxer.addTrack(TestH264.videoFormat())
        val audio = muxer.addTrack(TestH264.audioFormat())
        var audioFrame = 0
        for ((frame, timeUs) in videoTimesUs(seconds, fps).withIndex()) {
            val keyFrame = frame % fps == 0
            val sample = TestH264.START_CODE + byteArrayOf(if (keyFrame) 0x65 else 0x41) + numbered(frame) + ByteArray(frameBytes) { 0x5A }
            muxer.writeSampleData(video, ByteBuffer.wrap(sample), BufferInfo(timeUs, sample.size, if (keyFrame) C.BUFFER_FLAG_KEY_FRAME else 0))
            while (aacFrameTimeUs(audioFrame) <= timeUs) {
                val aac = byteArrayOf(0x21) + numbered(audioFrame)
                muxer.writeSampleData(audio, ByteBuffer.wrap(aac), BufferInfo(aacFrameTimeUs(audioFrame), aac.size, C.BUFFER_FLAG_KEY_FRAME))
                audioFrame++
            }
        }
        muxer.close()
    }

    /** [seconds] of [fps] video through the transcoder's own muxer ([TransformerVideoTranscoder.muxerFactory]) into [file]. */
    fun muxStreamable(file: File, seconds: Int, fps: Int): File = file.also { mux(TransformerVideoTranscoder.muxerFactory().create(it.path), seconds, fps) }

    /**
     * [seconds] of [fps] video through Media3's plain `Mp4Muxer` into [file], with every time zero,
     * the moov after the samples (no streamable layout) and, given [freeAfterFtyp], a zeroed `free`
     * box of that many bytes between the ftyp and the mdat.
     */
    fun muxMoovLast(file: File, seconds: Int, fps: Int, freeAfterFtyp: Int = 0, frameBytes: Int = 0): File = file.also {
        FileOutputStream(it).use { output ->
            val muxer = Mp4Muxer.Builder(output)
                .setAttemptStreamableOutputEnabled(false)
                .experimentalSetFreeSpaceAfterFileTypeBox(freeAfterFtyp)
                .build()
            muxer.addMetadataEntry(Mp4TimestampData(0, 0))
            mux(muxer, seconds, fps, frameBytes)
        }
    }

    /** Each frame's presentation time: its period, plus a jitter of up to 2 ms that never reorders two frames. */
    private fun videoTimesUs(seconds: Int, fps: Int): List<Long> {
        val random = Random(seed = 7)
        return List(seconds * fps) { frame -> frame * 1_000_000L / fps + random.nextLong(0, 2_000) }
    }

    /** [index] in three bytes with the top bit set: no zero byte, so no start code inside an access unit. */
    private fun numbered(index: Int): ByteArray = byteArrayOf((0x80 or (index shr 14 and 0x7F)).toByte(), (0x80 or (index shr 7 and 0x7F)).toByte(), (0x80 or (index and 0x7F)).toByte())
}
