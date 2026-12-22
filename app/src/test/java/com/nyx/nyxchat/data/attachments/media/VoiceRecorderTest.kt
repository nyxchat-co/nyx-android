package com.nyx.nyxchat.data.attachments.media

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/**
 * [VoiceRecorder] (`docs/protocols/attachments.md`, "On the device", the voice row): Media3's MP4 muxer, run
 * here as it runs on a device, writes the voice note with every container time zero and no
 * `udta`, `meta` or `uuid` box, which [ContainerMetadataGuard] passes; the recording stops at 30
 * minutes, and whatever stops it, it is finalised. The microphone and the AAC encoder are fakes
 * that hand over fixed samples and fixed frames, and the file is read box by box ([TestMp4]).
 *
 * The recording loop runs on real threads, so these tests wait in real time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class VoiceRecorderTest {

    private companion object {
        const val RATE = 16_000
        const val WAIT_MS = 60_000L

        /** AAC-LC, 16 kHz, mono. */
        val CONFIG = byteArrayOf(0x14, 0x08)
        val FRAME = byteArrayOf(0x21, 0x10, 0x05, 0x00, 0x14, 0x50, 0x01, 0x46, 0xF0.toByte(), 0x4D, 0x00, 0x07)
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var noBackup: File
    private lateinit var files: AttachmentFileStore
    private val tmp get() = File(noBackup, "tmp")

    @Before
    fun setUp() {
        noBackup = folder.newFolder("no_backup")
        files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackup })
    }

    private fun recorder(source: FakeSource?, encoder: FakeEncoder = FakeEncoder(), maxDurationMs: Long = VoiceRecorder.MAX_DURATION_MS) = VoiceRecorder({ source }, { encoder }, files::newTmpFile, ::VoiceMp4Writer, Dispatchers.IO, maxDurationMs)

    /** [seconds] of a 440 Hz tone at half scale, in reads of 0.1 s. */
    private fun tone(seconds: Double): List<ShortArray> {
        val total = (RATE * seconds).toInt()
        return (0 until total step RATE / 10).map { start ->
            ShortArray(minOf(RATE / 10, total - start)) { (16_384 * sin(2 * PI * 440 * (start + it) / RATE)).toInt().toShort() }
        }
    }

    private fun waitFor(recorder: VoiceRecorder, condition: (VoiceRecorderState) -> Boolean) = runBlocking { withTimeout(WAIT_MS) { recorder.state.first(condition) } }

    private fun recordedFor(recorder: VoiceRecorder, ms: Long) = waitFor(recorder) { it is VoiceRecorderState.Recording && it.elapsedMs >= ms }

    // the file

    @Test
    fun `should write an MP4 with every container time zero and no udta, meta or uuid, which the guard passes`() = runBlocking {
        // Given - two seconds, then a microphone that waits for the stop
        val source = FakeSource(tone(2.0), FakeSource.Tail.WAIT_FOR_STOP)
        val recorder = recorder(source)
        assertEquals(RecordingStart.STARTED, recorder.start())
        recordedFor(recorder, 2_000)

        // When
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then - the times of the movie, the track and its media are all zero
        val bytes = recording.file.readBytes()
        assertEquals(listOf(0L to 0L), TestMp4.times(bytes, "mvhd"))
        assertEquals(listOf(0L to 0L), TestMp4.times(bytes, "tkhd"))
        assertEquals(listOf(0L to 0L), TestMp4.times(bytes, "mdhd"))
        val types = TestMp4.boxes(bytes).map { it.type }
        assertTrue("no metadata box in $types", types.none { it == "udta" || it == "meta" || it == "uuid" })
        assertTrue("the AAC track is there: $types", "mp4a" in types && "esds" in types)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(recording.file))

        // ...and the recording says what was recorded, in tmp/
        assertEquals(2_000L, recording.durationMs)
        assertEquals(40, recording.waveform.size)
        assertEquals(tmp, recording.file.parentFile)
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
        assertEquals(1, source.released.get())
    }

    @Test
    fun `should leave no free space reserved for the moov`() = runBlocking {
        // Given
        val recorder = recorder(FakeSource(tone(1.0), FakeSource.Tail.WAIT_FOR_STOP))
        recorder.start()
        recordedFor(recorder, 1_000)

        // When
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then - a second at 32 kbit/s is a few kilobytes, not the 400 kB a streamable layout reserves
        val bytes = recording.file.readBytes()
        assertTrue("${bytes.size} bytes", bytes.size < 16 * 1024)
        assertEquals(listOf("ftyp", "mdat", "moov"), TestMp4.boxes(bytes).filter { !it.path.contains('/') && it.type != "free" }.map { it.type })
    }

    @Test
    fun `should give the guard a file that it refuses once a time is set or a udta or meta box is added`() = runBlocking {
        // Given - a real recording
        val recorder = recorder(FakeSource(tone(0.5), FakeSource.Tail.WAIT_FOR_STOP))
        recorder.start()
        recordedFor(recorder, 500)
        val bytes = checkNotNull(recorder.stop()) { "no recording" }.file.readBytes()
        val udta = TestMp4.container("udta", TestMp4.box("©xyz", "+48.8577+002.2950/".toByteArray()))
        val meta = TestMp4.fullBox("meta", 0, TestMp4.fullBox("hdlr", 0, ByteArray(20)))

        // When / Then
        assertEquals(GuardResult.Rejected("mvhd time"), check(TestMp4.withCreationTime(bytes, "mvhd", 3_800_000_000)))
        assertEquals(GuardResult.Rejected("tkhd time"), check(TestMp4.withModificationTime(bytes, "tkhd", 1)))
        assertEquals(GuardResult.Rejected("mdhd time"), check(TestMp4.withCreationTime(bytes, "mdhd", 42)))
        assertEquals(GuardResult.Rejected("udta"), check(TestMp4.insertInto(bytes, "moov", udta)))
        assertEquals(GuardResult.Rejected("meta"), check(TestMp4.insertInto(bytes, "moov/trak", meta)))
        assertTrue(check(bytes.copyOf(bytes.size - 1)) is GuardResult.Rejected)
    }

    @Test
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun `should show why the timestamp entry is there - a muxer left to its defaults stamps the clock`() {
        // Given - the same muxer with no metadata entry of ours
        val file = folder.newFile("defaults.m4a")
        FileOutputStream(file).use { output ->
            val muxer = Mp4Muxer.Builder(output).setAttemptStreamableOutputEnabled(false).build()
            val track = muxer.addTrack(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setSampleRate(RATE).setChannelCount(1).setInitializationData(listOf(CONFIG)).build())
            repeat(4) { muxer.writeSampleData(track, ByteBuffer.wrap(FRAME), BufferInfo(it * 64_000L, FRAME.size, 1)) }
            muxer.close()
        }

        // When / Then - mvhd carries the time it was written, which the guard refuses
        val (creation, modification) = TestMp4.times(file.readBytes(), "mvhd").single()
        assertTrue(creation > 0 && modification > 0)
        assertEquals(GuardResult.Rejected("mvhd time"), ContainerMetadataGuard.checkMp4(file))
    }

    // stopping

    @Test
    fun `should stop by itself at 30 minutes and finalise the note`() = runBlocking {
        // Given - a microphone that never runs dry
        val source = FakeSource(emptyList(), FakeSource.Tail.ENDLESS)
        val encoder = FakeEncoder()
        val recorder = recorder(source, encoder)
        recorder.start()

        // When
        waitFor(recorder) { it is VoiceRecorderState.Ended }
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then - exactly 30 minutes of samples, and a file the guard passes
        assertEquals(RATE * 1_800L, encoder.received.get())
        assertEquals(1_800_000L, recording.durationMs)
        assertEquals(100, recording.waveform.size)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(recording.file))
        assertTrue(encoder.finished)
        assertEquals(1, source.released.get())
    }

    @Test
    fun `should report the end of a recording that stopped by itself before stop is called`() = runBlocking {
        // Given - a limit of one second, for a short test
        val recorder = recorder(FakeSource(emptyList(), FakeSource.Tail.ENDLESS), maxDurationMs = 1_000)
        recorder.start()

        // When
        val ended = waitFor(recorder) { it is VoiceRecorderState.Ended }

        // Then
        assertEquals(VoiceRecorderState.Ended(1_000), ended)
        assertEquals(1_000L, checkNotNull(recorder.stop()) { "no recording" }.durationMs)
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
    }

    @Test
    fun `should finalise what was recorded when the microphone fails`() = runBlocking {
        // Given - one second, then the microphone reports an error
        val source = FakeSource(tone(1.0), FakeSource.Tail.FAIL)
        val recorder = recorder(source)
        recorder.start()

        // When
        waitFor(recorder) { it is VoiceRecorderState.Ended }
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then
        assertEquals(1_000L, recording.durationMs)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(recording.file))
        assertEquals(1, source.released.get())
    }

    @Test
    fun `should finalise what was recorded when the microphone keeps reading nothing`() = runBlocking {
        // Given - half a second, then a microphone that hands over nothing, without a stop
        val source = FakeSource(tone(0.5), FakeSource.Tail.EMPTY)
        val recorder = recorder(source)
        recorder.start()

        // When - it ends by itself rather than spinning
        waitFor(recorder) { it is VoiceRecorderState.Ended }
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then
        assertEquals(500L, recording.durationMs)
        assertEquals(1, source.released.get())
    }

    @Test
    fun `should finalise a short recording the moment stop comes`() = runBlocking {
        // Given - a tenth of a second
        val recorder = recorder(FakeSource(tone(0.1), FakeSource.Tail.WAIT_FOR_STOP))
        recorder.start()
        recordedFor(recorder, 100)

        // When
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then - two windows of waveform, and less than one AAC frame of samples still makes a file
        assertEquals(100L, recording.durationMs)
        assertEquals(2, recording.waveform.size)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(recording.file))
    }

    @Test
    fun `should leave nothing when stop comes before any sample`() = runBlocking {
        // Given
        val source = FakeSource(emptyList(), FakeSource.Tail.WAIT_FOR_STOP)
        val recorder = recorder(source)
        recorder.start()

        // When
        val recording = recorder.stop()

        // Then
        assertNull(recording)
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(1, source.released.get())
    }

    @Test
    fun `should leave nothing when the encoder fails`() = runBlocking {
        // Given
        val source = FakeSource(tone(1.0), FakeSource.Tail.WAIT_FOR_STOP)
        val encoder = FakeEncoder(failAfterSamples = RATE / 2L)
        val recorder = recorder(source, encoder)
        recorder.start()

        // When
        waitFor(recorder) { it is VoiceRecorderState.Ended }
        val recording = recorder.stop()

        // Then - the microphone and the encoder are released, the file is gone
        assertNull(recording)
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(1, source.released.get())
        assertEquals(1, encoder.releases.get())
    }

    @Test
    fun `should delete the finalised file when the caller of stop is gone before it is handed over`() = runBlocking {
        // Given - an encoder whose end of stream takes a while
        val finishing = CountDownLatch(1)
        val encoder = FakeEncoder(finishGate = finishing)
        val recorder = recorder(FakeSource(tone(0.5), FakeSource.Tail.WAIT_FOR_STOP), encoder)
        recorder.start()
        recordedFor(recorder, 500)
        val stopping = async(Dispatchers.Default, start = CoroutineStart.DEFAULT) { recorder.stop() }

        // When - the caller is cancelled while the note is being finalised
        withTimeout(WAIT_MS) { while (!encoder.finishing) Thread.sleep(5) }
        stopping.cancel()
        finishing.countDown()

        // Then - nobody takes the plaintext, so it goes; the file and the state are let go on the
        // recorder's own thread, so wait for both
        withTimeout(WAIT_MS) { while (tmp.list().orEmpty().isNotEmpty() || recorder.state.value != VoiceRecorderState.Idle) Thread.sleep(5) }
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
    }

    // the app lock

    @Test
    fun `should end a recording and delete its file at the lock, the microphone stopped before the first suspension`() = runBlocking {
        // Given - a recording under way
        val source = FakeSource(tone(0.5), FakeSource.Tail.WAIT_FOR_STOP)
        val recorder = recorder(source)
        recorder.start()
        recordedFor(recorder, 500)
        assertEquals(1, tmp.list()!!.size)

        // When - the lock, which starts its cleanups undispatched
        val discarding = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { recorder.discard() }
        assertTrue("the microphone was told to stop at once", source.stops.get() > 0)
        withTimeout(WAIT_MS) { discarding.join() }

        // Then - nothing is left, and the microphone is released
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(1, source.released.get())
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
        assertNull("nothing to hand over afterwards", recorder.stop())
    }

    @Test
    fun `should delete a recording that ended by itself at the lock`() = runBlocking {
        // Given - the microphone failed, so the note is finalised and waits for stop
        val recorder = recorder(FakeSource(tone(0.5), FakeSource.Tail.FAIL))
        recorder.start()
        waitFor(recorder) { it is VoiceRecorderState.Ended }
        assertEquals(1, tmp.list()!!.size)

        // When
        recorder.discard()

        // Then
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
    }

    @Test
    fun `should do nothing at the lock with no recording`() = runBlocking {
        val recorder = recorder(FakeSource(emptyList(), FakeSource.Tail.WAIT_FOR_STOP))

        recorder.discard()

        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
    }

    // starting

    @Test
    fun `should refuse a second recording while one runs`() = runBlocking {
        val recorder = recorder(FakeSource(emptyList(), FakeSource.Tail.WAIT_FOR_STOP))
        recorder.start()

        assertEquals(RecordingStart.BUSY, recorder.start())
        assertNull("nothing was recorded", recorder.stop())
    }

    @Test
    fun `should start nothing without a microphone`() = runBlocking {
        val recorder = recorder(source = null)

        assertEquals(RecordingStart.NO_MICROPHONE, recorder.start())
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
        assertNull(recorder.stop())
    }

    @Test
    fun `should release the microphone when the caller of start is cancelled while it opens, on a dispatcher of its own`() = runBlocking {
        // Given - a caller on another dispatcher than the recorder's, cancelled while the microphone opens
        val source = FakeSource(emptyList(), FakeSource.Tail.WAIT_FOR_STOP)
        lateinit var starting: Job
        val recorder = VoiceRecorder(
            {
                starting.cancel()
                source
            },
            { FakeEncoder() },
            files::newTmpFile,
            ::VoiceMp4Writer,
            Dispatchers.IO,
        )

        // When
        starting = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { recorder.start() }
        starting.start()
        withTimeout(WAIT_MS) { starting.join() }

        // Then - the opened microphone, encoder and file are let go, and nothing is left to stop
        assertTrue(starting.isCancelled)
        assertTrue("the microphone was opened", source.started)
        assertEquals(1, source.released.get())
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
        assertNull("nothing to hand over", recorder.stop())
    }

    @Test
    fun `should release the microphone and keep no file when the encoder does not start`() = runBlocking {
        // Given
        val source = FakeSource(emptyList(), FakeSource.Tail.WAIT_FOR_STOP)
        val recorder = recorder(source, FakeEncoder(failToStart = true))

        // When / Then
        assertEquals(RecordingStart.NO_ENCODER, recorder.start())
        assertFalse(source.started)
        assertEquals(1, source.released.get())
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
    }

    @Test
    fun `should leave the paused time out of the note and keep one valid file across the pause`() = runBlocking {
        // Given - a microphone that never runs dry, with room for a long recording
        val source = FakeSource(emptyList(), FakeSource.Tail.ENDLESS)
        val encoder = FakeEncoder()
        val recorder = recorder(source, encoder, maxDurationMs = 360_000_000)
        recorder.start()
        recordedFor(recorder, 100)

        // When - paused, left for a while, resumed and recorded on
        recorder.pause()
        val paused = waitFor(recorder) { it is VoiceRecorderState.Paused } as VoiceRecorderState.Paused
        val heldAt = encoder.received.get()
        Thread.sleep(300)
        assertEquals(heldAt, encoder.received.get())
        assertEquals(1, source.stops.get())
        recorder.resume()
        recordedFor(recorder, paused.elapsedMs + 100)
        val recording = checkNotNull(recorder.stop()) { "no recording" }

        // Then - the note is the samples recorded, not the time passed, in one file the guard passes
        assertEquals(encoder.received.get() * 1_000 / RATE, recording.durationMs)
        assertTrue(recording.durationMs >= paused.elapsedMs + 100)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(recording.file))
        assertEquals(2, source.starts.get())
    }

    @Test
    fun `should stop a paused recording and keep what was recorded before the pause`() = runBlocking {
        val encoder = FakeEncoder()
        val recorder = recorder(FakeSource(emptyList(), FakeSource.Tail.ENDLESS), encoder, maxDurationMs = 360_000_000)
        recorder.start()
        recordedFor(recorder, 100)
        recorder.pause()
        val paused = waitFor(recorder) { it is VoiceRecorderState.Paused } as VoiceRecorderState.Paused

        val recording = checkNotNull(recorder.stop()) { "no recording" }

        assertEquals(paused.elapsedMs, recording.durationMs)
        assertEquals(VoiceRecorderState.Idle, recorder.state.value)
    }

    @Test
    fun `should record again after a stop`() = runBlocking {
        // Given - two microphones, one per recording
        val sources = ArrayDeque(listOf(FakeSource(tone(0.2), FakeSource.Tail.WAIT_FOR_STOP), FakeSource(tone(0.3), FakeSource.Tail.WAIT_FOR_STOP)))
        val recorder = VoiceRecorder({ sources.removeFirst() }, { FakeEncoder() }, files::newTmpFile, ::VoiceMp4Writer, Dispatchers.IO)

        // When
        recorder.start()
        recordedFor(recorder, 200)
        val first = checkNotNull(recorder.stop()) { "no recording" }
        recorder.start()
        recordedFor(recorder, 300)
        val second = checkNotNull(recorder.stop()) { "no recording" }

        // Then - two files
        assertEquals(200L, first.durationMs)
        assertEquals(300L, second.durationMs)
        assertTrue(first.file != second.file && first.file.isFile && second.file.isFile)
    }

    private fun check(bytes: ByteArray): GuardResult = ContainerMetadataGuard.checkMp4(folder.newFile().apply { writeBytes(bytes) })

    /** PCM from [chunks], each once, then [tail]. */
    private class FakeSource(chunks: List<ShortArray>, private val tail: Tail, override val sampleRate: Int = RATE) : VoiceAudioSource {
        enum class Tail {
            /** Blocks until [stop], then reads nothing. */
            WAIT_FOR_STOP,

            /** Reports an error. */
            FAIL,

            /** Reads nothing, at once, as a record the platform stopped does. */
            EMPTY,

            /** Never runs dry. */
            ENDLESS,
        }

        private val chunks = ArrayDeque(chunks)
        private val stopped = CountDownLatch(1)
        var started = false
        val starts = AtomicInteger()
        val released = AtomicInteger()

        override fun start() {
            started = true
            starts.incrementAndGet()
        }

        override fun read(buffer: ShortArray, count: Int): Int {
            val chunk = chunks.firstOrNull()
            if (chunk != null) {
                val taken = minOf(count, chunk.size)
                chunk.copyInto(buffer, 0, 0, taken)
                chunks.removeFirst()
                if (taken < chunk.size) chunks.addFirst(chunk.copyOfRange(taken, chunk.size))
                return taken
            }
            return when (tail) {
                Tail.WAIT_FOR_STOP -> {
                    stopped.await(WAIT_MS, TimeUnit.MILLISECONDS)
                    0
                }
                Tail.FAIL -> -3
                Tail.EMPTY -> 0
                Tail.ENDLESS -> {
                    buffer.fill(8_000, 0, count)
                    count
                }
            }
        }

        val stops = AtomicInteger()

        override fun stop() {
            stops.incrementAndGet()
            stopped.countDown()
        }

        override fun release() {
            released.incrementAndGet()
            stopped.countDown()
        }
    }

    /** One [CONFIG], then one [FRAME] for each 1 024 samples, the last one short. */
    private class FakeEncoder(
        private val failToStart: Boolean = false,
        private val failAfterSamples: Long = Long.MAX_VALUE,
        private val finishGate: CountDownLatch? = null,
    ) : VoiceEncoder {
        val received = AtomicLong()
        val releases = AtomicInteger()

        @Volatile
        var finishing = false

        @Volatile
        var finished = false
        private var sampleRate = 0
        private var pending = 0
        private var frames = 0L

        override fun start(sampleRate: Int) {
            if (failToStart) throw IllegalStateException("No AAC encoder")
            this.sampleRate = sampleRate
        }

        override fun encode(samples: ShortArray, count: Int, presentationTimeUs: Long, sink: EncodedAudioSink) {
            if (received.get() + count > failAfterSamples) throw IllegalStateException("Codec failed")
            if (received.get() == 0L) sink.onConfig(CONFIG)
            received.addAndGet(count.toLong())
            pending += count
            while (pending >= 1_024) {
                frame(sink)
                pending -= 1_024
            }
        }

        override fun finish(presentationTimeUs: Long, sink: EncodedAudioSink) {
            finishing = true
            finishGate?.await(WAIT_MS, TimeUnit.MILLISECONDS)
            if (pending > 0) frame(sink)
            finished = true
        }

        override fun release() {
            releases.incrementAndGet()
        }

        private fun frame(sink: EncodedAudioSink) {
            sink.onFrame(ByteBuffer.wrap(FRAME), frames * 1_024 * 1_000_000 / sampleRate)
            frames++
        }
    }
}
