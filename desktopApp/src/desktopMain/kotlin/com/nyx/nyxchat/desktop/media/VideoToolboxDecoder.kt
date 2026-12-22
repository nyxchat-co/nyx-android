package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.DecodeConfig
import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.IOException
import java.lang.ref.Reference

private interface CoreMedia : Library {
    fun CMVideoFormatDescriptionCreateFromH264ParameterSets(
        allocator: Pointer?,
        parameterSetCount: Long,
        parameterSetPointers: Pointer,
        parameterSetSizes: Pointer,
        nalUnitHeaderLength: Int,
        formatDescriptionOut: PointerByReference,
    ): Int

    fun CMBlockBufferCreateWithMemoryBlock(
        structureAllocator: Pointer?,
        memoryBlock: Pointer?,
        blockLength: Long,
        blockAllocator: Pointer?,
        customBlockSource: Pointer?,
        offsetToData: Long,
        dataLength: Long,
        flags: Int,
        blockBufferOut: PointerByReference,
    ): Int

    fun CMBlockBufferReplaceDataBytes(sourceBytes: Pointer, destinationBuffer: Pointer, offsetIntoDestination: Long, dataLength: Long): Int

    fun CMSampleBufferCreateReady(
        allocator: Pointer?,
        dataBuffer: Pointer,
        formatDescription: Pointer,
        numSamples: Long,
        numSampleTimingEntries: Long,
        sampleTimingArray: Pointer?,
        numSampleSizeEntries: Long,
        sampleSizeArray: Pointer,
        sampleBufferOut: PointerByReference,
    ): Int
}

private interface VideoToolbox : Library {
    fun VTDecompressionSessionCreate(
        allocator: Pointer?,
        formatDescription: Pointer,
        decoderSpecification: Pointer?,
        destinationImageBufferAttributes: Pointer?,
        outputCallback: Pointer,
        sessionOut: PointerByReference,
    ): Int

    fun VTDecompressionSessionDecodeFrame(session: Pointer, sampleBuffer: Pointer, decodeFlags: Int, sourceFrameRefCon: Pointer?, infoFlagsOut: IntByReference?): Int

    fun VTDecompressionSessionWaitForAsynchronousFrames(session: Pointer): Int

    fun VTDecompressionSessionInvalidate(session: Pointer)
}

private interface CoreFoundation : Library {
    fun CFRelease(cf: Pointer)

    fun CFNumberCreate(allocator: Pointer?, type: Int, value: Pointer): Pointer

    fun CFDictionaryCreate(allocator: Pointer?, keys: Pointer, values: Pointer, count: Long, keyCallbacks: Pointer?, valueCallbacks: Pointer?): Pointer
}

private interface CoreVideo : Library {
    fun CVPixelBufferLockBaseAddress(buffer: Pointer, flags: Long): Int

    fun CVPixelBufferUnlockBaseAddress(buffer: Pointer, flags: Long): Int

    fun CVPixelBufferGetBaseAddress(buffer: Pointer): Pointer?

    fun CVPixelBufferGetBytesPerRow(buffer: Pointer): Long

    fun CVPixelBufferGetWidth(buffer: Pointer): Long

    fun CVPixelBufferGetHeight(buffer: Pointer): Long
}

/** `VTDecompressionOutputCallback`, declared with its first five arguments: the two `CMTime`s after them are never read, so none is marshalled. */
private fun interface DecodedPicture : Callback {
    fun invoke(refCon: Pointer?, frameRefCon: Pointer?, status: Int, infoFlags: Int, imageBuffer: Pointer?)
}

/** A decoded picture, in B, G, R, A order, and the presentation time its access unit was given with. */
class DecodedBgra(val ptsUs: Long, val width: Int, val height: Int, val bgra: ByteArray)

/**
 * H.264 decoding through VideoToolbox's C API (`docs/protocols/attachments.md`): a decompression session over the video's parameter sets
 * that hands back 32-bit BGRA pictures, scaled to [DecodeConfig.maxEdge] when the video is larger. [decode] is synchronous and returns
 * the pictures of the access unit in the order VideoToolbox gives them, which is decode order. It runs in the decode child, in the sandbox.
 */
internal class VideoToolboxDecoder(private val config: DecodeConfig) : AutoCloseable {
    private val coreMedia = Native.load("CoreMedia", CoreMedia::class.java)
    private val videoToolbox = Native.load("VideoToolbox", VideoToolbox::class.java)
    private val coreFoundation = Native.load("CoreFoundation", CoreFoundation::class.java)
    private val coreVideo = Native.load("CoreVideo", CoreVideo::class.java)
    private val format: Pointer = createFormat()
    private val callback = DecodedPicture { _, frameRefCon, status, _, imageBuffer -> collect(frameRefCon, status, imageBuffer) }
    private val record = Memory(RECORD_BYTES).apply {
        clear()
        setPointer(0, CallbackReference.getFunctionPointer(callback))
    }
    private var session: Pointer = createSession()
    private val times = HashMap<Long, Long>()
    private val pictures = ArrayList<DecodedBgra>()
    private var sequence = 0L
    private var failure: String? = null

    /** The pictures [avcc], one access unit with its NAL lengths in front, decodes to, which may be none yet. */
    fun decode(avcc: ByteArray, ptsUs: Long): List<DecodedBgra> {
        val data = Memory(avcc.size.toLong()).also { it.write(0, avcc, 0, avcc.size) }
        val block = PointerByReference()
        check(coreMedia.CMBlockBufferCreateWithMemoryBlock(null, null, avcc.size.toLong(), null, null, 0, avcc.size.toLong(), ASSURE_MEMORY_NOW, block), "block buffer")
        try {
            check(coreMedia.CMBlockBufferReplaceDataBytes(data, block.value, 0, avcc.size.toLong()), "block buffer data")
            val sizes = Memory(SIZE_T_BYTES).apply { setLong(0, avcc.size.toLong()) }
            val sample = PointerByReference()
            check(coreMedia.CMSampleBufferCreateReady(null, block.value, format, 1, 0, null, 1, sizes, sample), "sample buffer")
            try {
                val id = ++sequence
                times[id] = ptsUs
                check(videoToolbox.VTDecompressionSessionDecodeFrame(session, sample.value, 0, Pointer.createConstant(id), null), "decode")
                check(videoToolbox.VTDecompressionSessionWaitForAsynchronousFrames(session), "wait")
            } finally {
                coreFoundation.CFRelease(sample.value)
            }
        } finally {
            coreFoundation.CFRelease(block.value)
        }
        failure?.let { throw IOException("VideoToolbox failed to decode: $it") }
        return pictures.toList().also { pictures.clear() }
    }

    /** Forgets everything the session holds, by making a new one: what follows must start at an IDR picture. */
    fun reset() {
        videoToolbox.VTDecompressionSessionInvalidate(session)
        coreFoundation.CFRelease(session)
        times.clear()
        pictures.clear()
        failure = null
        session = createSession()
    }

    override fun close() {
        videoToolbox.VTDecompressionSessionInvalidate(session)
        coreFoundation.CFRelease(session)
        coreFoundation.CFRelease(format)
    }

    private fun collect(frameRefCon: Pointer?, status: Int, imageBuffer: Pointer?) {
        if (status != 0 || imageBuffer == null) {
            failure = "status $status"
            return
        }
        val ptsUs = times.remove(Pointer.nativeValue(frameRefCon)) ?: 0L
        if (coreVideo.CVPixelBufferLockBaseAddress(imageBuffer, READ_ONLY) != 0) {
            failure = "lock"
            return
        }
        try {
            val base = coreVideo.CVPixelBufferGetBaseAddress(imageBuffer)
            val width = coreVideo.CVPixelBufferGetWidth(imageBuffer).toInt()
            val height = coreVideo.CVPixelBufferGetHeight(imageBuffer).toInt()
            val stride = coreVideo.CVPixelBufferGetBytesPerRow(imageBuffer)
            if (base == null || width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || stride < width * 4L) {
                failure = "picture"
                return
            }
            val bgra = ByteArray(width * height * 4)
            for (row in 0 until height) base.read(row * stride, bgra, row * width * 4, width * 4)
            pictures += DecodedBgra(ptsUs, width, height, bgra)
        } finally {
            coreVideo.CVPixelBufferUnlockBaseAddress(imageBuffer, READ_ONLY)
        }
    }

    private fun createFormat(): Pointer {
        val sets = config.sps + config.pps
        val pointers = Memory(sets.size * POINTER_BYTES)
        val sizes = Memory(sets.size * SIZE_T_BYTES)
        val kept = sets.mapIndexed { index, set ->
            Memory(set.size.toLong()).also {
                it.write(0, set, 0, set.size)
                pointers.setPointer(index * POINTER_BYTES, it)
                sizes.setLong(index * SIZE_T_BYTES, set.size.toLong())
            }
        }
        val out = PointerByReference()
        check(coreMedia.CMVideoFormatDescriptionCreateFromH264ParameterSets(null, sets.size.toLong(), pointers, sizes, config.nalLengthSize, out), "format description")
        Reference.reachabilityFence(kept)
        return out.value
    }

    private fun createSession(): Pointer {
        val attributes = destinationAttributes()
        try {
            val out = PointerByReference()
            check(videoToolbox.VTDecompressionSessionCreate(null, format, null, attributes, record, out), "session")
            return out.value
        } finally {
            coreFoundation.CFRelease(attributes)
        }
    }

    /** The pixel format, and the size the pictures are scaled to: the coded size, or what [DecodeConfig.maxEdge] brings its long edge to. */
    private fun destinationAttributes(): Pointer {
        val longEdge = maxOf(config.codedWidth, config.codedHeight)
        val scale = if (longEdge > config.maxEdge) config.maxEdge.toDouble() / longEdge else 1.0
        val width = maxOf(2, (config.codedWidth * scale).toInt() and 1.inv())
        val height = maxOf(2, (config.codedHeight * scale).toInt() and 1.inv())
        val keys = listOf("kCVPixelBufferPixelFormatTypeKey", "kCVPixelBufferWidthKey", "kCVPixelBufferHeightKey")
        val numbers = listOf(PIXEL_FORMAT_BGRA, width, height).map { number(it) }
        val keyArray = Memory(keys.size * POINTER_BYTES)
        val valueArray = Memory(keys.size * POINTER_BYTES)
        keys.forEachIndexed { index, name ->
            keyArray.setPointer(index * POINTER_BYTES, NativeLibrary.getInstance("CoreVideo").getGlobalVariableAddress(name).getPointer(0))
            valueArray.setPointer(index * POINTER_BYTES, numbers[index])
        }
        val core = NativeLibrary.getInstance("CoreFoundation")
        val dictionary = coreFoundation.CFDictionaryCreate(
            null,
            keyArray,
            valueArray,
            keys.size.toLong(),
            core.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
            core.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks"),
        )
        numbers.forEach { coreFoundation.CFRelease(it) }
        return dictionary
    }

    private fun number(value: Int): Pointer = coreFoundation.CFNumberCreate(null, CF_NUMBER_SINT32, Memory(Int.SIZE_BYTES.toLong()).apply { setInt(0, value) })

    private fun check(status: Int, what: String) {
        if (status != 0) throw IOException("VideoToolbox: $what failed with $status")
    }

    private companion object {
        const val RECORD_BYTES = 16L
        const val POINTER_BYTES = 8L
        const val SIZE_T_BYTES = 8L
        const val ASSURE_MEMORY_NOW = 1
        const val READ_ONLY = 1L
        const val CF_NUMBER_SINT32 = 3
        const val PIXEL_FORMAT_BGRA = 0x42475241
        const val MAX_SIDE = 2_048
    }
}
