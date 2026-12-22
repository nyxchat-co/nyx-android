package com.nyx.nyxchat.data.attachments.media.video

import java.io.Closeable

/** The sound track of a [DecodeConfig]: AAC-LC, mono or stereo. */
class AudioConfig(val config: ByteArray, val sampleRate: Int, val channels: Int)

/**
 * What a decoder needs to start: the H.264 parameter sets and the size of each NAL length, the coded size, the longest edge it
 * should hand frames back at, and the sound track when the player plays it.
 */
class DecodeConfig(
    val sps: List<ByteArray>,
    val pps: List<ByteArray>,
    val nalLengthSize: Int,
    val codedWidth: Int,
    val codedHeight: Int,
    val maxEdge: Int,
    val audio: AudioConfig?,
)

/** Why a decode session ended in failure; only the name is ever logged. */
enum class DecodeFailure { UNSUPPORTED, DECODER, CHILD_EXITED, TIMEOUT, PROTOCOL }

/** What a [MediaDecodeSession] hands back. Everything but [Ready] and [Failed] carries the epoch of the run it belongs to. */
sealed interface DecodeOutput {
    /** The decoder is open. */
    data object Ready : DecodeOutput

    /** A picture of [width] by [height], as the coded frame and not turned, 4 bytes a pixel in B, G, R, A order. */
    class Frame(val epoch: Int, val ptsUs: Long, val width: Int, val height: Int, val bgra: ByteArray) : DecodeOutput

    /** Interleaved 16-bit little-endian samples at the rate and channel count of the [AudioConfig]. */
    class Pcm(val epoch: Int, val ptsUs: Long, val samples: ByteArray) : DecodeOutput

    /** Everything submitted before the drain of [epoch] has come out. */
    class Drained(val epoch: Int) : DecodeOutput

    class Failed(val reason: DecodeFailure) : DecodeOutput
}

/**
 * An H.264 and AAC decoder that works outside this process: access units go in, frames and sound come out, and the
 * caller is the clock. Everything carries the epoch of the run it belongs to, which [reset] moves on, and what comes back for an earlier epoch is
 * the caller's to drop. [submitVideo] and [submitAudio] block while the decoder cannot take more.
 */
interface MediaDecodeSession : Closeable {
    /** Starts the decoder; throws [java.io.IOException] when it does not start. */
    fun open(config: DecodeConfig)

    /** One access unit in the length-prefixed layout of the MP4, in decode order. */
    fun submitVideo(epoch: Int, ptsUs: Long, avcc: ByteArray)

    fun submitAudio(epoch: Int, ptsUs: Long, aac: ByteArray)

    /** Drops what the decoder holds and what it has not handed back; the next access unit must start at an IDR picture. */
    fun reset(epoch: Int)

    /** Asks for what the decoder still holds, then a [DecodeOutput.Drained] of [epoch]. */
    fun drain(epoch: Int)

    /** The next output within [timeoutMs], or null. */
    fun poll(timeoutMs: Long): DecodeOutput?
}
