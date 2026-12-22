package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** A finalised voice note in `tmp/`: plaintext until it is encrypted into a draft ([VoiceDrafts.finalise]). */
class VoiceRecording(
    /** An `audio/mp4` file under `noBackupFilesDir/tmp`. */
    val file: File,
    /** What was recorded, from the samples: 1 to 1 800 000 ms. */
    val durationMs: Long,
    /** 1 to 100 bytes. */
    val waveform: ByteArray,
) {
    override fun toString(): String = "VoiceRecording(durationMs=$durationMs, waveform=${waveform.size})"
}

/** What [VoiceRecorder.start] came to. */
enum class RecordingStart {
    STARTED,

    /** A recording is running already. */
    BUSY,

    /** No `RECORD_AUDIO` grant, or the microphone did not open or start. */
    NO_MICROPHONE,

    /** The AAC encoder or the file did not start. */
    NO_ENCODER,
}

/** Where [VoiceRecorder] is. */
sealed interface VoiceRecorderState {
    /** Only a running recording holds the idle lock off: a paused or ended one lets it fire. */
    val holdsSession: Boolean get() = this is Recording

    data object Idle : VoiceRecorderState

    /** Recording, [elapsedMs] so far by the samples; [level] is the loudest sample of the last read, 0 to 1. */
    data class Recording(val elapsedMs: Long, val level: Float = 0f) : VoiceRecorderState

    /** Paused after [elapsedMs]: the microphone is off and no sample is kept until [VoiceRecorder.resume]. */
    data class Paused(val elapsedMs: Long) : VoiceRecorderState

    /**
     * Stopped by itself, at the 30-minute limit or because the microphone failed, after
     * [elapsedMs]; the file is finalised and [VoiceRecorder.stop] hands it over.
     */
    data class Ended(val elapsedMs: Long) : VoiceRecorderState
}

/**
 * Records a voice note (`docs/protocols/attachments.md`, "On the device", the voice row): the microphone's mono
 * 16-bit PCM ([VoiceAudioSource]) goes through AAC-LC at 32 kbit/s ([VoiceEncoder]) into Media3's
 * MP4 muxer, which writes a file under `noBackupFilesDir/tmp`. `MediaRecorder` is not used: its
 * MPEG4Writer stamps the mvhd, tkhd and mdhd times from the device clock and adds the device's
 * build and model.
 *
 * - **No time and no metadata in the file.** The muxer is given exactly one metadata entry,
 *   `Mp4TimestampData(0, 0)`: its `MetadataCollector` otherwise sets the creation and modification
 *   times of mvhd, tkhd and mdhd to `System.currentTimeMillis()`. Nothing else is added, so the
 *   muxer writes no `udta` (a location), no `meta` (key-value entries) and no `uuid` (XMP). The moov
 *   goes at the end, after the samples, so no space is reserved for it at the start.
 * - **The waveform** is the loudest sample of each 50 ms window, taken as the samples arrive and
 *   reduced to at most 100 bytes at the end ([VoiceWaveform]).
 * - **Pausing.** [pause] turns the microphone off and [resume] on again; the recording loop keeps one
 *   count of samples across them, so the encoder's timestamps run on without a gap and the file stays
 *   one valid MP4 whose length is the time recorded, not the time paused.
 * - **Stopping.** [stop] ends the recording, whatever the reason the caller has (the user let go,
 *   the app left the foreground), and finalises the file: the encoder takes the end of the stream
 *   and the muxer writes the moov. The app lock ends it through [discard], which deletes the file
 *   instead of handing it over. The recording also stops by itself after [maxDurationMs]
 *   (30 minutes) of samples, or when the microphone fails or keeps handing over nothing
 *   ([MAX_EMPTY_READS] reads in a row); it is finalised at once, the
 *   state turns [VoiceRecorderState.Ended], and [stop] hands it over. The microphone is released as
 *   soon as the recording ends.
 * - **Failures.** An encoder or muxer failure, or a recording with no sample, leaves nothing: the
 *   file is deleted and [stop] returns null. A caller that is cancelled while [stop] waits leaves
 *   nothing either: the finalised file is deleted, since nobody will take it.
 *
 * The recording loop runs on [dispatcher], in this recorder's own scope, so it does not end with
 * the caller of [start]. One recording at a time. No sample, file name or value reaches a log.
 */
class VoiceRecorder(
    private val openSource: () -> VoiceAudioSource?,
    private val newEncoder: () -> VoiceEncoder,
    private val newTmpFile: () -> File,
    private val newWriter: (file: File, sampleRate: Int) -> VoiceNoteWriter,
    private val dispatcher: CoroutineDispatcher,
    private val maxDurationMs: Long = MAX_DURATION_MS,
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()
    private var session: Session? = null
    private val _state = MutableStateFlow<VoiceRecorderState>(VoiceRecorderState.Idle)

    /** Idle, recording, or ended by itself and waiting for [stop]. */
    val state: StateFlow<VoiceRecorderState> = _state.asStateFlow()

    private class Session(
        val source: VoiceAudioSource,
        val stopRequested: AtomicBoolean,
        val paused: AtomicBoolean,
        val result: Deferred<VoiceRecording?>,
    )

    /**
     * Opens the microphone, the encoder and a new file under `tmp/`, and starts recording into them.
     * The opening is not cancellable, and a caller cancelled meanwhile gets nothing started: the
     * microphone is released again before the cancellation goes on. The opening is kept outside the
     * switch to [dispatcher], since the way back to a cancelled caller throws and drops the result.
     */
    suspend fun start(): RecordingStart = mutex.withLock {
        if (session != null) return@withLock RecordingStart.BUSY
        var opening: Opening? = null
        try {
            withContext(NonCancellable + dispatcher) { opening = open() }
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            (opening as? Opening.Opened)?.let { opened -> withContext(NonCancellable + dispatcher) { opened.close() } }
            throw e
        }
        val opened = when (val result = checkNotNull(opening)) {
            is Opening.Failed -> return@withLock result.result
            is Opening.Opened -> result
        }
        val stopRequested = AtomicBoolean(false)
        val paused = AtomicBoolean(false)
        _state.value = VoiceRecorderState.Recording(0)
        session = Session(opened.source, stopRequested, paused, scope.async { record(opened.source, opened.parts, stopRequested, paused) })
        RecordingStart.STARTED
    }

    /** Turns the microphone off and keeps what was recorded; the state turns [VoiceRecorderState.Paused] as the loop sees it. */
    suspend fun pause() = mutex.withLock { session?.paused?.set(true) }

    /** Turns the microphone on again, to record on into the same file. */
    suspend fun resume() = mutex.withLock { session?.paused?.set(false) }

    /**
     * Stops the recording, or takes the one that ended by itself, and hands over its finalised file.
     *
     * @return the recording, or null when none was running, nothing was recorded, or finalising failed
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun stop(): VoiceRecording? = mutex.withLock {
        val current = session ?: return@withLock null
        session = null
        current.stopRequested.set(true)
        current.source.stop()
        try {
            current.result.await()
        } catch (e: CancellationException) {
            // Nobody will take the file: it goes once it is finalised
            current.result.invokeOnCompletion { failure -> if (failure == null) current.result.getCompleted()?.file?.delete() }
            throw e
        } finally {
            _state.value = VoiceRecorderState.Idle
        }
    }

    /**
     * [stop] for the app lock: the recording ends, or the one that ended by itself is taken,
     * and its file is deleted instead of handed over. With no [start] or [stop] under way, the
     * microphone is told to stop before the first suspension; otherwise right after them. A [stop]
     * under way hands its file over as usual, and [VoiceDrafts.finalise] refuses it while the
     * session is locked.
     */
    suspend fun discard() {
        val recording = stop() ?: return
        withContext(NonCancellable + dispatcher) { recording.file.delete() }
    }

    private sealed interface Opening {
        class Opened(val source: VoiceAudioSource, val parts: RecordingParts) : Opening {
            /** Undoes an opening that will not record. */
            fun close() {
                source.release()
                parts.discard()
            }
        }

        class Failed(val result: RecordingStart) : Opening
    }

    /** The microphone, started, and the encoder and the file behind the muxer; or, holding nothing, why one did not open. */
    private fun open(): Opening {
        val source = try {
            openSource()
        } catch (e: Exception) {
            // The type only
            Logger.w(TAG, "Microphone did not open: ${e.javaClass.simpleName}")
            null
        } ?: return Opening.Failed(RecordingStart.NO_MICROPHONE)

        val encoder = try {
            newEncoder()
        } catch (e: Exception) {
            source.release()
            Logger.w(TAG, "Voice encoder did not open: ${e.javaClass.simpleName}")
            return Opening.Failed(RecordingStart.NO_ENCODER)
        }
        var file: File? = null
        val parts = try {
            encoder.start(source.sampleRate)
            file = newTmpFile()
            RecordingParts(encoder, file, newWriter(file, source.sampleRate))
        } catch (e: Exception) {
            Logger.w(TAG, "Voice encoder did not start: ${e.javaClass.simpleName}")
            encoder.release()
            file?.delete()
            source.release()
            return Opening.Failed(RecordingStart.NO_ENCODER)
        }

        try {
            source.start()
        } catch (e: Exception) {
            Logger.w(TAG, "Microphone did not start: ${e.javaClass.simpleName}")
            source.release()
            parts.discard()
            return Opening.Failed(RecordingStart.NO_MICROPHONE)
        }
        return Opening.Opened(source, parts)
    }

    /** The recording loop: reads until [stopRequested], the limit or a failing microphone, then finalises. It waits while [paused]. */
    private fun record(source: VoiceAudioSource, parts: RecordingParts, stopRequested: AtomicBoolean, paused: AtomicBoolean): VoiceRecording? {
        val sampleRate = source.sampleRate
        val maxSamples = sampleRate * maxDurationMs / MILLIS_PER_SECOND
        val buffer = ShortArray(maxOf(1, sampleRate / VoiceWaveform.WINDOWS_PER_SECOND))
        val waveform = VoiceWaveform(sampleRate)
        var recorded = 0L
        var emptyReads = 0
        var finalised = false
        try {
            try {
                while (!stopRequested.get() && recorded < maxSamples) {
                    if (paused.get()) {
                        _state.value = VoiceRecorderState.Paused(millisOf(recorded, sampleRate))
                        source.stop()
                        while (paused.get() && !stopRequested.get()) Thread.sleep(PAUSE_POLL_MS)
                        if (stopRequested.get()) break
                        try {
                            source.start()
                        } catch (e: Exception) {
                            Logger.w(TAG, "Microphone did not restart: ${e.javaClass.simpleName}")
                            break
                        }
                        continue
                    }
                    val read = source.read(buffer, minOf(buffer.size.toLong(), maxSamples - recorded).toInt())
                    // The microphone failed, or the platform stopped it: what was recorded so far is kept
                    if (read < 0) break
                    if (read == 0) {
                        if (++emptyReads >= MAX_EMPTY_READS) break
                        continue
                    }
                    emptyReads = 0
                    waveform.add(buffer, read)
                    parts.encoder.encode(buffer, read, microsOf(recorded, sampleRate), parts.writer)
                    recorded += read
                    if (!stopRequested.get() && !paused.get()) {
                        _state.value = VoiceRecorderState.Recording(millisOf(recorded, sampleRate), peakOf(buffer, read))
                    }
                }
            } finally {
                // The microphone goes as soon as the recording ends
                source.release()
                buffer.fill(0)
            }
            parts.encoder.finish(microsOf(recorded, sampleRate), parts.writer)
            parts.writer.close()
            finalised = parts.writer.frames > 0 && millisOf(recorded, sampleRate) >= 1
        } catch (e: Exception) {
            // An encoder or muxer failure; the type only
            Logger.w(TAG, "Voice note not finalised: ${e.javaClass.simpleName}")
        } finally {
            parts.encoder.release()
            parts.writer.closeQuietly()
            if (!finalised) parts.file.delete()
        }
        if (!stopRequested.get()) _state.value = VoiceRecorderState.Ended(millisOf(recorded, sampleRate))
        if (!finalised) return null
        return VoiceRecording(parts.file, millisOf(recorded, sampleRate), waveform.bytes())
    }

    /** What a recording writes through, opened before the microphone starts. */
    private class RecordingParts(val encoder: VoiceEncoder, val file: File, val writer: VoiceNoteWriter) {
        /** Undoes the start of a recording that never recorded. */
        fun discard() {
            encoder.release()
            writer.closeQuietly()
            file.delete()
        }
    }

    companion object {
        private const val TAG = "VoiceRecorder"

        /** 30 minutes. */
        const val MAX_DURATION_MS = 1_800_000L

        /** A blocking read that hands over nothing this often in a row means the platform stopped the microphone. */
        private const val MAX_EMPTY_READS = 10

        private const val PAUSE_POLL_MS = 20L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val MICROS_PER_SECOND = 1_000_000L

        private fun peakOf(samples: ShortArray, count: Int): Float {
            var peak = 0
            for (i in 0 until count) peak = maxOf(peak, abs(samples[i].toInt()))
            return peak / Short.MAX_VALUE.toFloat()
        }

        private fun millisOf(samples: Long, sampleRate: Int): Long = samples * MILLIS_PER_SECOND / sampleRate

        private fun microsOf(samples: Long, sampleRate: Int): Long = samples * MICROS_PER_SECOND / sampleRate
    }
}
