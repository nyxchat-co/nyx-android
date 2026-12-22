package com.nyx.nyxchat.data.attachments.media

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.io.ByteArrayOutputStream

/**
 * H.264 parameter sets and samples written bit by bit, Annex B with start codes as an encoder hands
 * them to the muxer, and the track formats the transcoder's encoders give it. Only what the muxer
 * reads has to be real: the SPS it parses for the avcC box. The samples are a NAL header and filler.
 */
internal object TestH264 {

    val START_CODE = byteArrayOf(0, 0, 0, 1)

    /** A Baseline SPS of [width] x [height], a multiple of 16 each: no VUI, no cropping. */
    fun sps(width: Int, height: Int): ByteArray {
        require(width % 16 == 0 && height % 16 == 0) { "macroblock aligned only" }
        val bits = BitWriter()
        bits.bits(66, 8) // profile_idc: Baseline
        bits.bits(0xC0, 8) // constraint_set0 and 1
        bits.bits(31, 8) // level_idc 3.1
        bits.ue(0) // seq_parameter_set_id
        bits.ue(0) // log2_max_frame_num_minus4
        bits.ue(2) // pic_order_cnt_type
        bits.ue(1) // max_num_ref_frames
        bits.bit(0) // gaps_in_frame_num_value_allowed_flag
        bits.ue(width / 16 - 1)
        bits.ue(height / 16 - 1)
        bits.bit(1) // frame_mbs_only_flag
        bits.bit(1) // direct_8x8_inference_flag
        bits.bit(0) // frame_cropping_flag
        bits.bit(0) // vui_parameters_present_flag
        bits.trailing()
        return START_CODE + byteArrayOf(0x67) + bits.bytes()
    }

    /** A PPS for [sps]: ids 0, CAVLC, one slice group. */
    fun pps(): ByteArray = START_CODE + byteArrayOf(0x68, 0xCE.toByte(), 0x38, 0x80.toByte())

    /** One access unit of [size] bytes: an IDR slice when [keyFrame], else a non-IDR one. */
    fun sample(size: Int, keyFrame: Boolean): ByteArray = START_CODE + byteArrayOf(if (keyFrame) 0x65 else 0x41) + ByteArray(size) { 0x5A }

    /** The video track's format as the H.264 encoder hands it to the muxer. */
    fun videoFormat(width: Int = 1_280, height: Int = 720, rotationDegrees: Int = 0): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(width)
        .setHeight(height)
        .setRotationDegrees(rotationDegrees)
        .setInitializationData(listOf(sps(width, height), pps()))
        .build()

    /** The audio track's format as the AAC-LC encoder hands it to the muxer: 48 kHz stereo. */
    fun audioFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setSampleRate(48_000)
        .setChannelCount(2)
        // AudioSpecificConfig: AAC-LC, 48 kHz, two channels
        .setInitializationData(listOf(byteArrayOf(0x11, 0x90.toByte())))
        .build()

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var current = 0
        private var count = 0

        fun bit(value: Int) {
            current = (current shl 1) or (value and 1)
            if (++count == 8) {
                out.write(current)
                current = 0
                count = 0
            }
        }

        fun bits(value: Int, width: Int) {
            for (shift in width - 1 downTo 0) bit(value shr shift)
        }

        /** Unsigned Exp-Golomb. */
        fun ue(value: Int) {
            val coded = value + 1
            val length = 32 - Integer.numberOfLeadingZeros(coded)
            repeat(length - 1) { bit(0) }
            bits(coded, length)
        }

        /** The stop bit, then zeros to the byte. */
        fun trailing() {
            bit(1)
            while (count != 0) bit(0)
        }

        fun bytes(): ByteArray = out.toByteArray()
    }
}
