package com.nyx.nyxchat.data.attachments.media

import java.io.Closeable
import java.nio.ByteBuffer

/** Where a [VoiceEncoder] hands what it produced. */
interface EncodedAudioSink {
    /** The AAC AudioSpecificConfig (`csd-0`), once, before the first frame. */
    fun onConfig(config: ByteArray)

    /**
     * One AAC access unit, from [frame]'s position to its limit, starting at [presentationTimeUs].
     * The buffer is the encoder's again once this returns.
     */
    fun onFrame(frame: ByteBuffer, presentationTimeUs: Long)
}

/**
 * The voice note's encoder (`docs/protocols/attachments.md`, "On the device"): AAC-LC at [BIT_RATE] over mono 16-bit
 * PCM. [MediaCodecVoiceEncoder] outside tests. One encoder encodes one recording, from one thread.
 */
interface VoiceEncoder {
    /** Starts encoding PCM recorded at [sampleRate]. */
    fun start(sampleRate: Int)

    /** Encodes the first [count] samples of [samples], the first of them at [presentationTimeUs], into [sink]. */
    fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink)

    /** Ends the stream at [presentationTimeUs] and hands [sink] everything still inside. */
    fun finish(presentationTimeUs: Long, sink: EncodedAudioSink)

    /** Frees the encoder, whether or not it finished; nothing else may be called after it. */
    fun release()

    companion object {
        /** 32 kbit/s. */
        const val BIT_RATE = 32_000
    }
}

/**
 * The microphone of a voice note (`docs/protocols/attachments.md`, "On the device"): mono 16-bit PCM at
 * [sampleRate], 16 or 44.1 kHz. [AudioRecordVoiceSource] outside tests.
 *
 * The recording loop calls [start], [read] and [release] from its own thread; [stop] comes from
 * the thread that stops the recording, while a [read] may be blocked.
 */
interface VoiceAudioSource {
    /** Samples per second. */
    val sampleRate: Int

    /** Starts recording; throws when the microphone does not start. */
    fun start()

    /**
     * Blocks until samples arrive, then puts up to [count] of them at the start of [buffer].
     *
     * @return how many it put there; 0 once [stop] was called with nothing left; below 0 when the
     *   microphone failed
     */
    fun read(buffer: ShortArray, count: Int): Int

    /** Stops recording, which lets a blocked [read] return. Safe at any time, also after [release]. */
    fun stop()

    /** Frees the microphone. Safe to call twice. */
    fun release()
}

/** A voice note's MP4 file being written: [close] writes what is left and closes it. */
interface VoiceNoteWriter :
    EncodedAudioSink,
    Closeable {
    /** How many AAC frames were written. */
    val frames: Int

    /** [close] for a recording that failed: whatever it throws is dropped with the file. */
    fun closeQuietly() {
        try {
            close()
        } catch (e: Exception) {
            // The file is deleted next
        }
    }
}
