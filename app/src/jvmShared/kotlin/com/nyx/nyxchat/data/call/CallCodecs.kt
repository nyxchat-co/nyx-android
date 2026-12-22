package com.nyx.nyxchat.data.call

/**
 * The constant codec set of calls (`docs/protocols/calls.md`, "Media"): Opus for audio, VP8 for video. A constant
 * set also keeps the description from being a device fingerprint. The adapter sets the codec
 * preferences and registers the video factories from it, and [OutboundSdpCheck] holds our own
 * description to it.
 */
internal object CallCodecs {
    /** Encoding names, in lower case, allowed in the audio section: Opus only, no telephone-event, RED or comfort noise. */
    val AUDIO: Set<String> = setOf("opus")

    /** Encoding names, in lower case, allowed in the video section: VP8 and its retransmission format; no H.264, VP9, AV1, RED or FEC. */
    val VIDEO: Set<String> = setOf("vp8", "rtx")

    fun isAllowedAudioPayload(name: String): Boolean = name.lowercase() in AUDIO

    fun isAllowedVideoPayload(name: String): Boolean = name.lowercase() in VIDEO

    /** The one video codec the encoder and decoder factories register. */
    fun isAllowedVideoCodec(name: String): Boolean = name.equals("VP8", ignoreCase = true)
}
