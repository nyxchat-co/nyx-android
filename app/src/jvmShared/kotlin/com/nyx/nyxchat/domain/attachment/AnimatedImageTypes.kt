package com.nyx.nyxchat.domain.attachment

/**
 * The media types an animated image travels under (`docs/protocols/attachments.md`, "Descriptor"):
 * an `image` item whose `media_type` is one of these is shown as an animated image, one that is
 * `image/jpeg` or `image/png` as a still. A still GIF or WebP is re-encoded before it is sent, so
 * these three only ever name an animation.
 */
object AnimatedImageTypes {
    const val GIF = "image/gif"
    const val WEBP = "image/webp"
    const val APNG = "image/apng"

    /** The most an animated image may come to; above it the pick is sent as a file. */
    const val MAX_BYTES = 10 * 1024 * 1024

    private val SNIFFED = mapOf(GIF to "image/gif", WEBP to "image/webp", APNG to "image/png")

    fun isAnimated(mediaType: String): Boolean = mediaType in SNIFFED

    /** The type the bytes of an item claiming [mediaType] must sniff as, or null when it names no animation. */
    fun sniffedTypeOf(mediaType: String): String? = SNIFFED[mediaType]
}
