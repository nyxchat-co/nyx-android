package com.nyx.nyxchat.data.call.webrtc

import livekit.org.webrtc.VideoCodecInfo
import livekit.org.webrtc.VideoDecoder
import livekit.org.webrtc.VideoDecoderFactory
import livekit.org.webrtc.VideoEncoder
import livekit.org.webrtc.VideoEncoderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.kotlin.mock

/**
 * The video factories register VP8 and no other codec (`docs/protocols/calls.md`, "Media"): H.264, VP9 and AV1 never
 * reach the description, and no encoder or decoder of theirs is created.
 */
class Vp8OnlyCodecFactoriesTest {

    private val all = arrayOf(codec("VP8"), codec("VP9"), codec("H264"), codec("AV1"))
    private val encoder: VideoEncoder = mock()
    private val decoder: VideoDecoder = mock()
    private val asked = mutableListOf<String>()

    private val encoders = object : VideoEncoderFactory {
        override fun createEncoder(info: VideoCodecInfo): VideoEncoder {
            asked += info.name
            return encoder
        }

        override fun getSupportedCodecs(): Array<VideoCodecInfo> = all
    }

    private val decoders = object : VideoDecoderFactory {
        override fun createDecoder(info: VideoCodecInfo): VideoDecoder {
            asked += info.name
            return decoder
        }

        override fun getSupportedCodecs(): Array<VideoCodecInfo> = all
    }

    @Test
    fun `should list VP8 only`() {
        assertEquals(listOf("VP8"), Vp8OnlyEncoderFactory(encoders).supportedCodecs.map { it.name })
        assertEquals(listOf("VP8"), Vp8OnlyEncoderFactory(encoders).implementations.map { it.name })
        assertEquals(listOf("VP8"), Vp8OnlyDecoderFactory(decoders).supportedCodecs.map { it.name })
    }

    @Test
    fun `should create a VP8 coder and nothing else`() {
        assertSame(encoder, Vp8OnlyEncoderFactory(encoders).createEncoder(codec("VP8")))
        assertSame(decoder, Vp8OnlyDecoderFactory(decoders).createDecoder(codec("vp8")))
        listOf("VP9", "H264", "AV1").forEach { name ->
            assertNull(name, Vp8OnlyEncoderFactory(encoders).createEncoder(codec(name)))
            assertNull(name, Vp8OnlyDecoderFactory(decoders).createDecoder(codec(name)))
        }

        assertEquals(listOf("VP8", "vp8"), asked)
    }

    private fun codec(name: String) = VideoCodecInfo(name, emptyMap(), emptyList())
}
