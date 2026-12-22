package com.nyx.nyxchat.desktop.media

import com.sun.jna.Pointer
import java.io.InputStream
import kotlin.system.exitProcess

/**
 * The entry point of the child that reads and sends a video on macOS, in a sandbox that may touch only its work folder and the
 * source it was given: AVFoundation reads the picked file, which may be any container and codec the system plays, and writes an H.264
 * and AAC MP4 to the work folder. Standard output carries the answer of `probe`, `width height rotation durationMs`; `transcode` takes
 * the source, the output name in the work folder, the coded width and height of the output and its video bit rate, and answers by its
 * exit code. HDR is tone-mapped to SDR by asking the reader for BT.709 pictures. The parent holds this child's standard input for as long as it
 * wants it to run: macOS has no way to end a child with its parent, so the child ends itself when that input closes.
 */
fun main(arguments: Array<String>) {
    haltWhenClosed(System.`in`)
    val answer = System.out
    System.setOut(System.err)
    val result = try {
        val av = AvFoundation()
        av.pooled {
            when (arguments.firstOrNull()) {
                "probe" -> AvSource(av, arguments[1]).probe()
                "transcode" -> AvSource(av, arguments[1]).transcode(arguments[2], arguments[3].toInt(), arguments[4].toInt(), arguments[5].toInt())
                else -> null
            }
        }
    } catch (e: RuntimeException) {
        null
    } catch (e: LinkageError) {
        null
    }
    if (result == null) exitProcess(FAILED)
    if (result.isNotEmpty()) answer.println(result)
    answer.flush()
    exitProcess(0)
}

private const val FAILED = 2

/** Ends this process with [FAILED] through [halt] once [input], which the parent holds open, reaches its end. */
internal fun haltWhenClosed(input: InputStream, halt: (Int) -> Unit = { Runtime.getRuntime().halt(it) }) {
    Thread({
        input.use { while (it.read() >= 0) Unit }
        halt(FAILED)
    }, "parent-watch").apply { isDaemon = true }.start()
}

private class AvSource(private val av: AvFoundation, path: String) {
    private val asset = checkNotNull(av.call(av.cls("AVURLAsset"), "URLAssetWithURL:options:", av.fileUrl(path), null))

    private fun tracks(type: String): Pointer? = av.call(asset, "tracksWithMediaType:", av.text(type))

    private fun firstTrack(type: String): Pointer? = tracks(type)?.takeIf { av.count(it, "count") > 0 }?.let { av.callIndex(it, "objectAtIndex:", 0) }

    private fun durationMs(): Long {
        val time = av.unbox(av.value(asset, "duration"), CMTIME_BYTES)
        val scale = time.getInt(8)
        return if (scale <= 0) 0 else time.getLong(0) * MILLIS / scale
    }

    /** The coded size, the quarter turns the track header asks for, and the length, as one line; null for a source with no picture or a transform that is not a turn. */
    fun probe(): String? {
        val track = firstTrack(VIDEO) ?: return null
        val size = av.unbox(av.value(track, "naturalSize"), 16)
        val width = size.getDouble(0).toInt()
        val height = size.getDouble(8).toInt()
        val matrix = av.unbox(av.value(track, "preferredTransform"), 48)
        val rotation = rotationOf(matrix.getDouble(0), matrix.getDouble(8), matrix.getDouble(16), matrix.getDouble(24)) ?: return null
        if (width < 1 || height < 1) return null
        return "$width $height $rotation ${durationMs()}"
    }

    private fun rotationOf(a: Double, b: Double, c: Double, d: Double): Int? = when {
        a == 1.0 && b == 0.0 && c == 0.0 && d == 1.0 -> 0
        a == 0.0 && b == 1.0 && c == -1.0 && d == 0.0 -> 90
        a == -1.0 && b == 0.0 && c == 0.0 && d == -1.0 -> 180
        a == 0.0 && b == -1.0 && c == 1.0 && d == 0.0 -> 270
        else -> null
    }

    fun transcode(outputName: String, width: Int, height: Int, bitRate: Int): String? {
        val videoTrack = firstTrack(VIDEO) ?: return null
        val audioTrack = firstTrack(AUDIO)
        val reader = checkNotNull(av.call(av.cls("AVAssetReader"), "assetReaderWithAsset:error:", asset, null))
        val videoOut = av.call(av.cls("AVAssetReaderTrackOutput"), "assetReaderTrackOutputWithTrack:outputSettings:", videoTrack, readerVideoSettings())
        val audioOut = audioTrack?.let { av.call(av.cls("AVAssetReaderTrackOutput"), "assetReaderTrackOutputWithTrack:outputSettings:", it, readerAudioSettings()) }
        av.run(reader, "addOutput:", videoOut)
        audioOut?.let { av.run(reader, "addOutput:", it) }

        val writer = checkNotNull(av.call(av.cls("AVAssetWriter"), "assetWriterWithURL:fileType:error:", av.fileUrl(outputName), av.constant("AVFileTypeMPEG4"), null))
        av.call(writer, "setShouldOptimizeForNetworkUse:", true)
        val videoIn = av.call(av.cls("AVAssetWriterInput"), "assetWriterInputWithMediaType:outputSettings:", av.text(VIDEO), writerVideoSettings(width, height, bitRate))
        av.set(videoIn, "transform", av.value(videoTrack, "preferredTransform"))
        val audioIn = audioOut?.let { av.call(av.cls("AVAssetWriterInput"), "assetWriterInputWithMediaType:outputSettings:", av.text(AUDIO), writerAudioSettings()) }
        for (input in listOfNotNull(videoIn, audioIn)) {
            if (!av.yes(writer, "canAddInput:", input)) return null
            av.run(writer, "addInput:", input)
        }
        if (!av.yes(reader, "startReading") || !av.yes(writer, "startWriting")) return null
        av.startSession(writer, CMTimeValue())

        val pending = mutableListOf(videoOut to videoIn).apply { if (audioOut != null) add(audioOut to audioIn) }
        while (pending.isNotEmpty()) {
            var moved = false
            val each = pending.iterator()
            while (each.hasNext()) {
                val (output, input) = each.next()
                while (av.yes(input, "isReadyForMoreMediaData")) {
                    val finished = av.pooled {
                        val sample = av.call(output, "copyNextSampleBuffer")
                        if (sample == null) {
                            av.call(input, "markAsFinished")
                            true
                        } else {
                            val appended = av.yes(input, "appendSampleBuffer:", sample)
                            coreFoundation.CFRelease(sample)
                            if (!appended) error("The writer refused a sample")
                            moved = true
                            false
                        }
                    }
                    if (finished) {
                        each.remove()
                        break
                    }
                }
            }
            if (!moved && pending.isNotEmpty()) Thread.sleep(IDLE_MS)
        }
        if (av.count(reader, "status") == READER_FAILED) return null
        if (!av.finishWriting(writer, FINISH_MS) || av.count(writer, "status") != WRITER_COMPLETED) return null
        return ""
    }

    private fun readerVideoSettings(): Pointer = av.dictionary(
        av.constant("kCVPixelBufferPixelFormatTypeKey") to av.number(PIXEL_FORMAT_420V),
        av.constant("AVVideoColorPropertiesKey") to av.dictionary(
            av.constant("AVVideoColorPrimariesKey") to av.constant("AVVideoColorPrimaries_ITU_R_709_2"),
            av.constant("AVVideoTransferFunctionKey") to av.constant("AVVideoTransferFunction_ITU_R_709_2"),
            av.constant("AVVideoYCbCrMatrixKey") to av.constant("AVVideoYCbCrMatrix_ITU_R_709_2"),
        ),
    )

    private fun readerAudioSettings(): Pointer = av.dictionary(
        av.constant("AVFormatIDKey") to av.number(FORMAT_LPCM),
        av.constant("AVLinearPCMBitDepthKey") to av.number(16),
        av.constant("AVLinearPCMIsBigEndianKey") to av.flag(false),
        av.constant("AVLinearPCMIsFloatKey") to av.flag(false),
        av.constant("AVLinearPCMIsNonInterleaved") to av.flag(false),
        av.constant("AVNumberOfChannelsKey") to av.number(CHANNELS),
        av.constant("AVSampleRateKey") to av.number(SAMPLE_RATE),
    )

    private fun writerVideoSettings(width: Int, height: Int, bitRate: Int): Pointer = av.dictionary(
        av.constant("AVVideoCodecKey") to av.constant("AVVideoCodecTypeH264"),
        av.constant("AVVideoWidthKey") to av.number(width),
        av.constant("AVVideoHeightKey") to av.number(height),
        av.constant("AVVideoCompressionPropertiesKey") to av.dictionary(
            av.constant("AVVideoAverageBitRateKey") to av.number(bitRate),
            av.constant("AVVideoProfileLevelKey") to av.constant("AVVideoProfileLevelH264HighAutoLevel"),
            av.constant("AVVideoAllowFrameReorderingKey") to av.flag(false),
            av.constant("AVVideoMaxKeyFrameIntervalDurationKey") to av.number(KEY_FRAME_SECONDS),
        ),
    )

    private fun writerAudioSettings(): Pointer = av.dictionary(
        av.constant("AVFormatIDKey") to av.number(FORMAT_AAC),
        av.constant("AVNumberOfChannelsKey") to av.number(CHANNELS),
        av.constant("AVSampleRateKey") to av.number(SAMPLE_RATE),
        av.constant("AVEncoderBitRateKey") to av.number(AUDIO_BIT_RATE),
    )

    private val coreFoundation = com.sun.jna.Native.load("CoreFoundation", CoreFoundationRelease::class.java)

    private interface CoreFoundationRelease : com.sun.jna.Library {
        fun CFRelease(cf: Pointer)
    }

    private companion object {
        const val VIDEO = "vide"
        const val AUDIO = "soun"
        const val CMTIME_BYTES = 24
        const val MILLIS = 1_000L
        const val IDLE_MS = 5L
        const val FINISH_MS = 60_000L
        const val READER_FAILED = 3L
        const val WRITER_COMPLETED = 2L
        const val PIXEL_FORMAT_420V = 0x34323076
        const val FORMAT_LPCM = 0x6C70636D
        const val FORMAT_AAC = 0x61616320
        const val CHANNELS = 2
        const val SAMPLE_RATE = 44_100
        const val AUDIO_BIT_RATE = 128_000
        const val KEY_FRAME_SECONDS = 2
    }
}
