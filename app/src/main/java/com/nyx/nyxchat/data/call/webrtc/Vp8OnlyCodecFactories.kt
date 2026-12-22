package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.CallCodecs
import livekit.org.webrtc.VideoCodecInfo
import livekit.org.webrtc.VideoDecoder
import livekit.org.webrtc.VideoDecoderFactory
import livekit.org.webrtc.VideoEncoder
import livekit.org.webrtc.VideoEncoderFactory

/**
 * A video encoder factory that registers VP8 and no other codec (`docs/protocols/calls.md`, "Media"), so H.264, VP9
 * and AV1 never reach the description and none of their encoders is created.
 */
internal class Vp8OnlyEncoderFactory(private val delegate: VideoEncoderFactory) : VideoEncoderFactory {
    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = if (CallCodecs.isAllowedVideoCodec(info.name)) delegate.createEncoder(info) else null

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = delegate.supportedCodecs.filter { CallCodecs.isAllowedVideoCodec(it.name) }.toTypedArray()
}

/** The decoding side of [Vp8OnlyEncoderFactory]: VP8 in software (libvpx), and no other decoder. */
internal class Vp8OnlyDecoderFactory(private val delegate: VideoDecoderFactory) : VideoDecoderFactory {
    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? = if (CallCodecs.isAllowedVideoCodec(info.name)) delegate.createDecoder(info) else null

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = delegate.supportedCodecs.filter { CallCodecs.isAllowedVideoCodec(it.name) }.toTypedArray()
}
